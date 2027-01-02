/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.shardingsphere.elasticjob.kernel.internal.dependency;

import com.google.common.base.Throwables;
import com.google.common.util.concurrent.Uninterruptibles;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.apache.shardingsphere.elasticjob.infra.exception.ElasticJobPreconditions;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Dependency service.
 *
 * <p>
 * Every successful execution of a sharding item is a round, which is counted in the registry center as the completed round of the sharding item, whether or not
 * the job has dependent jobs. A sharding item of a dependent job is ready for the rounds of each upstream job which it has not consumed. The rounds are consumed
 * per upstream job, when the sharding item completes successfully, so a failed sharding item is ready again. A round of an upstream job is only consumed while the
 * dependent job is registered with it, and the registration is renewed when the upstream job is set up again or added, so the rounds of an upstream job which is set up
 * again are new to the dependent job.
 * </p>
 *
 * <p>
 * The counters are changed with a conditional write, whose result tells whether it is applied, so a refused write is retried, and a round which still cannot be counted
 * is added to the next completion. The notifications of the downstream jobs are written and read back, so a write which is dropped is retried, and a write which still
 * fails is reported. The reads fail while the registry center connection of the job is unavailable, so a round is not counted from a count which is read as missing.
 * </p>
 *
 * <p>
 * The registry center does not complete a call from an interrupted thread: it reads a node which is missing, refuses a write, or throws an exception, and a write may have taken effect all the
 * same. The shutdown of a job interrupts the threads of its sharding items, which complete after it, and an interruption may arrive while they do. So the instance methods which call the registry
 * center run on a thread of their own, which is never interrupted, while the thread which calls them waits for it without being interrupted, and keeps its interrupt flag. The interruption takes
 * effect when the call returns, so a call which does not return keeps the calling thread until the registry center gives up. The static method {@code validate} calls the registry center on the
 * calling thread.
 * </p>
 */
@Slf4j
public final class DependencyService {
    
    // Attempts made to write a node before the write is given up, so that a transient failure of the registry center does not lose a round.
    private static final int WRITE_ATTEMPTS = 3;
    
    private final CoordinatorRegistryCenter regCenter;
    
    private final String jobName;
    
    private final ConfigurationService configService;
    
    private final JobNodeStorage jobNodeStorage;
    
    // The rounds which the sharding items being executed are ready for, per upstream job. They are consumed once the sharding items complete successfully.
    private final Map<Integer, Map<String, UpstreamRound>> readyRounds = new ConcurrentHashMap<>();
    
    // The completed rounds of the sharding items which could not be counted, so that the next completion of a sharding item counts them too.
    private final Map<Integer, Long> uncountedRounds = new ConcurrentHashMap<>();
    
    public DependencyService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.regCenter = regCenter;
        this.jobName = jobName;
        configService = new ConfigurationService(regCenter, jobName);
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
    }
    
    /**
     * Validate the dependencies of a job before its configuration is stored in the registry center.
     *
     * <p>
     * Only the jobs which have been stored are checked, so a dependency on a job which has not started yet is checked when that job starts. The jobs which depend on
     * the job are checked too, whether they are registered with it or not, as a downstream job in item mode needs the same sharding total count as the job.
     * </p>
     *
     * @param regCenter registry center
     * @param jobConfig job configuration
     * @throws JobConfigurationException if the dependencies form a cycle, or a job in item mode has an upstream or downstream job of another sharding total count
     */
    public static void validate(final CoordinatorRegistryCenter regCenter, final JobConfiguration jobConfig) {
        validateUpstreamJobs(regCenter, jobConfig);
        validateDownstreamJobs(regCenter, jobConfig);
    }
    
    private static void validateUpstreamJobs(final CoordinatorRegistryCenter regCenter, final JobConfiguration jobConfig) {
        Deque<JobConfiguration> pending = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        pending.push(jobConfig);
        while (!pending.isEmpty()) {
            JobConfiguration current = pending.pop();
            for (String each : current.getDependsOn()) {
                ElasticJobPreconditions.checkState(!jobConfig.getJobName().equals(each),
                        () -> new JobConfigurationException("Circular dependency found while checking job '%s', which is depended on by job '%s'.",
                                jobConfig.getJobName(), current.getJobName()));
                Optional<JobConfiguration> upstream = findJobConfiguration(regCenter, each);
                if (!upstream.isPresent()) {
                    continue;
                }
                ElasticJobPreconditions.checkState(JobDependencyMode.ITEM != current.getDependencyMode() || current.getShardingTotalCount() == upstream.get().getShardingTotalCount(),
                        () -> new JobConfigurationException("Job '%s' depends on job '%s' in item mode, so they must have the same sharding total count, but they are %s and %s.",
                                current.getJobName(), each, current.getShardingTotalCount(), upstream.get().getShardingTotalCount()));
                if (visited.add(each)) {
                    pending.push(upstream.get());
                }
            }
        }
    }
    
    // The jobs which depend on the job are found among all the jobs of the registry center, as a job which is set up after them is not registered with it yet.
    private static void validateDownstreamJobs(final CoordinatorRegistryCenter regCenter, final JobConfiguration jobConfig) {
        for (String each : regCenter.getChildrenKeys("/")) {
            if (jobConfig.getJobName().equals(each)) {
                continue;
            }
            Optional<JobConfiguration> downstream = findJobConfiguration(regCenter, each);
            if (!downstream.isPresent() || !downstream.get().getDependsOn().contains(jobConfig.getJobName())) {
                continue;
            }
            ElasticJobPreconditions.checkState(JobDependencyMode.ITEM != downstream.get().getDependencyMode() || downstream.get().getShardingTotalCount() == jobConfig.getShardingTotalCount(),
                    () -> new JobConfigurationException("Job '%s' is depended on by job '%s' in item mode, so they must have the same sharding total count, but they are %s and %s.",
                            jobConfig.getJobName(), each, jobConfig.getShardingTotalCount(), downstream.get().getShardingTotalCount()));
        }
    }
    
    // A job whose stored configuration cannot be read is skipped, so that it does not stop the other jobs from being validated.
    private static Optional<JobConfiguration> findJobConfiguration(final CoordinatorRegistryCenter regCenter, final String jobName) {
        try {
            return new ConfigurationService(regCenter, jobName).findDirectly();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Elastic job: the stored configuration of job {} cannot be read, so it is not checked for dependencies.", jobName, ex);
            return Optional.empty();
        }
    }
    
    /**
     * Retain the sharding items which are ready to run, and remember the rounds each of them is ready for.
     *
     * @param shardingItems sharding items to be checked
     * @return ready sharding items, empty if the job does not depend on other jobs
     */
    public Collection<Integer> retainReadyShardingItems(final Collection<Integer> shardingItems) {
        return runUninterrupted(() -> retainReadyShardingItemsInRegistryCenter(shardingItems));
    }
    
    private Collection<Integer> retainReadyShardingItemsInRegistryCenter(final Collection<Integer> shardingItems) {
        Map<Integer, Map<String, UpstreamRound>> ready = computeReadyRounds(shardingItems);
        // The sharding items which are not checked keep the rounds they are ready for, as they may be executing.
        for (int each : shardingItems) {
            if (ready.containsKey(each)) {
                readyRounds.put(each, ready.get(each));
            } else {
                readyRounds.remove(each);
            }
        }
        return ready.keySet();
    }
    
    // Judges whether the job has been set up, that is, its configuration is stored in the registry center.
    private boolean isSetUp() {
        return jobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT);
    }
    
    /**
     * Load the names of the upstream jobs of the job from the registry center.
     *
     * <p>
     * The names are unknown while the configuration cannot be read, as a registry center which is disconnected reads a missing node, so they are absent rather than
     * empty. An empty list means the job has no upstream jobs.
     * </p>
     *
     * @return names of the upstream jobs, absent if the registry center has no configuration for the job, which a disconnected one reports too
     */
    public Optional<Collection<String>> loadUpstreamJobNames() {
        return runUninterrupted(() -> configService.findDirectly().map(JobConfiguration::getDependsOn));
    }
    
    /**
     * Judge whether any sharding item of the job is ready to run.
     *
     * @return whether any sharding item is ready to run
     */
    public boolean hasReadyShardingItem() {
        return runUninterrupted(() -> {
            List<Integer> shardingItems = IntStream.range(0, configService.load(true).getShardingTotalCount()).boxed().collect(Collectors.toList());
            return !computeReadyRounds(shardingItems).isEmpty();
        });
    }
    
    private Map<Integer, Map<String, UpstreamRound>> computeReadyRounds(final Collection<Integer> shardingItems) {
        Map<Integer, Map<String, UpstreamRound>> result = new LinkedHashMap<>(shardingItems.size(), 1);
        JobConfiguration jobConfig = configService.load(true);
        if (!jobConfig.isDependent() || shardingItems.isEmpty()) {
            return result;
        }
        // An upstream job is only consumed while the job is registered with it. A job which is not registered yet has no ready rounds, and is registered with it again
        // when the upstream job is set up, which makes the consumed rounds of the upstream job new.
        Map<String, String> generations = new LinkedHashMap<>(jobConfig.getDependsOn().size(), 1);
        for (String each : jobConfig.getDependsOn()) {
            String generation = readRegistryCenter(() -> new JobNodeStorage(regCenter, each).getJobNodeDataDirectly(DependencyNode.getDownstreamNode(jobName)));
            if (null == generation || generation.isEmpty()) {
                return result;
            }
            generations.put(each, generation);
        }
        boolean itemMode = JobDependencyMode.ITEM == jobConfig.getDependencyMode();
        Map<String, Long> jobRounds = new LinkedHashMap<>(generations.size(), 1);
        if (!itemMode) {
            // The round of an upstream job is the one all its sharding items have completed, so each sharding item runs once for it.
            for (String each : generations.keySet()) {
                Optional<JobConfiguration> upstream = readRegistryCenter(() -> findJobConfiguration(regCenter, each));
                if (!upstream.isPresent()) {
                    return result;
                }
                long round = Long.MAX_VALUE;
                for (int item = 0; item < upstream.get().getShardingTotalCount(); item++) {
                    round = Math.min(round, getCompletedRound(each, item));
                }
                jobRounds.put(each, round);
            }
        }
        for (int each : shardingItems) {
            Map<String, UpstreamRound> rounds = new LinkedHashMap<>(generations.size(), 1);
            boolean ready = true;
            for (Entry<String, String> upstream : generations.entrySet()) {
                long round = itemMode ? getCompletedRound(upstream.getKey(), each) : jobRounds.get(upstream.getKey());
                if (round <= getConsumedRound(each, upstream.getKey(), upstream.getValue())) {
                    ready = false;
                    break;
                }
                rounds.put(upstream.getKey(), new UpstreamRound(upstream.getValue(), round));
            }
            if (ready) {
                result.put(each, rounds);
            }
        }
        return result;
    }
    
    /**
     * Register that a sharding item has completed successfully.
     *
     * <p>
     * The rounds which the sharding item was ready for are consumed, and its completed round is counted. The downstream jobs are notified of the counted round by a
     * write to their trigger nodes, which makes them check their ready sharding items. A downstream job which has been removed, or no longer depends on the job, is
     * removed from the downstream jobs instead of being notified. A failure is thrown once all of these are tried, so that the round is counted or consumed by the next
     * completion.
     * </p>
     *
     * @param item sharding item which has completed successfully
     */
    public void registerItemSucceeded(final int item) {
        runUninterrupted(() -> {
            registerItemSucceededInRegistryCenter(item);
            return null;
        });
    }
    
    private void registerItemSucceededInRegistryCenter(final int item) {
        Map<String, UpstreamRound> consumedRounds = readyRounds.remove(item);
        RuntimeException failure = null;
        if (null != consumedRounds) {
            try {
                consumeRounds(item, consumedRounds);
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                failure = ex;
            }
        }
        try {
            notifyDownstreamJobs(countCompletedRound(item));
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            failure = combine(failure, ex);
        }
        if (null != failure) {
            throw failure;
        }
    }
    
    private void consumeRounds(final int item, final Map<String, UpstreamRound> consumedRounds) {
        // A job which is not set up is not written to, as writing its node would create its root node again.
        if (!readRegistryCenter(this::isSetUp)) {
            return;
        }
        RuntimeException failure = null;
        for (Entry<String, UpstreamRound> each : consumedRounds.entrySet()) {
            try {
                writeConsumedRound(item, each.getKey(), each.getValue());
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                failure = combine(failure, ex);
            }
        }
        if (null != failure) {
            throw failure;
        }
    }
    
    // The consumed round only moves forward under the same generation, so a write which is made late does not take it back.
    private void writeConsumedRound(final int item, final String upstreamJobName, final UpstreamRound round) {
        String node = DependencyNode.getConsumedNode(item, upstreamJobName);
        String value = round.generation + ":" + round.round;
        for (int attempt = 0; attempt < WRITE_ATTEMPTS; attempt++) {
            String current = readRegistryCenter(() -> jobNodeStorage.getJobNodeDataDirectly(node));
            if (null != current && parseConsumedRound(current, round.generation) >= round.round) {
                return;
            }
            if (writeIntoJob(jobName, () -> jobNodeStorage.compareAndSetJobNode(node, current, value))) {
                return;
            }
        }
        throw new JobSystemException("Cannot record the consumed round of sharding item %s of job '%s' from upstream job '%s'.", item, jobName, upstreamJobName);
    }
    
    // The completed round is counted with a conditional write, so that a completion which runs concurrently with another one is not lost. The rounds which could not
    // be counted are added to the next completion of the sharding item.
    private long countCompletedRound(final int item) {
        long increment = uncountedRounds.getOrDefault(item, 0L) + 1L;
        Long counted = null;
        try {
            counted = incrementCompletedRound(item, increment);
        } finally {
            // A round which is not counted, whatever the cause, is added to the next completion of the sharding item.
            if (null == counted) {
                uncountedRounds.put(item, increment);
            } else {
                uncountedRounds.remove(item);
            }
        }
        return counted;
    }
    
    private long incrementCompletedRound(final int item, final long increment) {
        String node = DependencyNode.getCompletedNode(item);
        for (int attempt = 0; attempt < WRITE_ATTEMPTS; attempt++) {
            String current = readRegistryCenter(() -> jobNodeStorage.getJobNodeDataDirectly(node));
            long next = parseRound(current) + increment;
            if (writeIntoJob(jobName, () -> jobNodeStorage.compareAndSetJobNode(node, current, String.valueOf(next)))) {
                return next;
            }
        }
        throw new JobSystemException("Cannot count the completed round of sharding item %s of job '%s'.", item, jobName);
    }
    
    private void notifyDownstreamJobs(final long completedRound) {
        List<String> downstreamJobNames = readRegistryCenter(() -> jobNodeStorage.getJobNodeChildrenKeys(DependencyNode.getDownstreamsNode()));
        // A downstream job which cannot be notified does not stop the others from being notified, and the failure is thrown once all of them are tried.
        RuntimeException failure = null;
        for (String each : downstreamJobNames) {
            try {
                notifyDownstreamJob(each, completedRound);
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                failure = combine(failure, ex);
            }
        }
        if (null != failure) {
            throw failure;
        }
    }
    
    private void notifyDownstreamJob(final String downstreamJobName, final long completedRound) {
        // The configuration is read without ignoring a failure. A failed read does not show that the downstream job no longer depends on the job, so its marker is kept.
        Optional<JobConfiguration> downstream = readRegistryCenter(() -> new ConfigurationService(regCenter, downstreamJobName).findDirectly());
        if (!downstream.isPresent() || !downstream.get().getDependsOn().contains(jobName)) {
            // Only the marker is removed, so that the root node of a removed job is not created again by writing its trigger node.
            String marker = DependencyNode.getDownstreamNode(downstreamJobName);
            if (readRegistryCenter(() -> jobNodeStorage.isJobNodeExisted(marker))) {
                jobNodeStorage.removeJobNode(marker);
            }
            return;
        }
        replaceJobNodeVerified(downstreamJobName, DependencyNode.getTriggerNode(), String.valueOf(completedRound));
    }
    
    /**
     * Register the job as a downstream job of its upstream jobs, so that they notify it when their sharding items complete.
     *
     * <p>
     * An upstream job which is not set up is not written to, as writing the marker would create its root node. The registration of an upstream job which is set up
     * later is made by {@link DependencyListenerManager}, which watches it, and periodically for the upstream jobs which cannot be watched.
     * </p>
     *
     * @param upstreamJobNames names of the upstream jobs
     * @return whether the job has been newly registered with any of the upstream jobs
     */
    public boolean registerAsDownstream(final Collection<String> upstreamJobNames) {
        return runUninterrupted(() -> registerAsDownstreamInRegistryCenter(upstreamJobNames));
    }
    
    private boolean registerAsDownstreamInRegistryCenter(final Collection<String> upstreamJobNames) {
        if (upstreamJobNames.isEmpty() || !readRegistryCenter(this::isSetUp)) {
            return false;
        }
        boolean result = false;
        String marker = DependencyNode.getDownstreamNode(jobName);
        for (String each : upstreamJobNames) {
            JobNodeStorage upstreamJobNodeStorage = new JobNodeStorage(regCenter, each);
            if (!readRegistryCenter(() -> upstreamJobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT))) {
                continue;
            }
            // The marker is created only if it is absent. Its data is a new generation, so the rounds consumed under a former marker are not counted for it, which is
            // the case when the upstream job has been set up again, or has been added to the upstream jobs of the job.
            if (writeIntoJob(each, () -> upstreamJobNodeStorage.compareAndSetJobNode(marker, null, UUID.randomUUID().toString()))) {
                result = true;
            }
        }
        return result;
    }
    
    /**
     * Remove the job from the downstream jobs of its upstream jobs.
     *
     * @param upstreamJobNames names of the upstream jobs
     */
    public void unregisterFromUpstreamJobs(final Collection<String> upstreamJobNames) {
        runUninterrupted(() -> {
            for (String each : upstreamJobNames) {
                new JobNodeStorage(regCenter, each).removeJobNodeIfExisted(DependencyNode.getDownstreamNode(jobName));
            }
            return null;
        });
    }
    
    // Writes into the nodes of a job, and then removes the root node which the write has created, which is the case when the job is not set up. The job is checked before
    // the write too, so that the root node is removed even when the check after the write cannot be made. The cleanup runs whatever the write returns or throws.
    private <T> T writeIntoJob(final String targetJobName, final Supplier<T> write) {
        JobNodeStorage targetJobNodeStorage = new JobNodeStorage(regCenter, targetJobName);
        boolean setUpBefore = readRegistryCenter(() -> targetJobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT));
        try {
            return write.get();
        } finally {
            removeRootIfNotSetUp(targetJobName, setUpBefore);
        }
    }
    
    // The root node is removed unless the job is set up. The check after the write decides it. When that check cannot be made, the state before the write decides it, so a
    // job which was set up before the write is kept, and the root node which the write created is removed. A failure to remove the root node is logged, not thrown.
    private void removeRootIfNotSetUp(final String targetJobName, final boolean setUpBefore) {
        JobNodeStorage targetJobNodeStorage = new JobNodeStorage(regCenter, targetJobName);
        boolean setUp;
        try {
            setUp = readRegistryCenter(() -> targetJobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT));
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Elastic job: cannot check whether job {} is set up after a write to it, so its state before the write is used.", targetJobName, ex);
            setUp = setUpBefore;
        }
        if (setUp) {
            return;
        }
        try {
            targetJobNodeStorage.removeJobRootNode();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Elastic job: cannot remove the root node of job {}, which is not set up.", targetJobName, ex);
        }
    }
    
    private void replaceJobNodeVerified(final String targetJobName, final String node, final String value) {
        JobNodeStorage targetJobNodeStorage = new JobNodeStorage(regCenter, targetJobName);
        for (int attempt = 0; attempt < WRITE_ATTEMPTS; attempt++) {
            String stored = writeIntoJob(targetJobName, () -> {
                targetJobNodeStorage.replaceJobNode(node, value);
                return readRegistryCenter(() -> targetJobNodeStorage.getJobNodeDataDirectly(node));
            });
            if (value.equals(stored)) {
                return;
            }
        }
        throw new JobSystemException("Cannot write node '%s' of job '%s'.", node, targetJobName);
    }
    
    private long getCompletedRound(final String upstreamJobName, final int item) {
        return parseRound(readRegistryCenter(() -> new JobNodeStorage(regCenter, upstreamJobName).getJobNodeDataDirectly(DependencyNode.getCompletedNode(item))));
    }
    
    private long getConsumedRound(final int item, final String upstreamJobName, final String generation) {
        String value = readRegistryCenter(() -> jobNodeStorage.getJobNodeDataDirectly(DependencyNode.getConsumedNode(item, upstreamJobName)));
        return null == value ? 0L : parseConsumedRound(value, generation);
    }
    
    // The consumed round is stored with the generation it was consumed under, so it counts only under the same generation.
    private static long parseConsumedRound(final String value, final String generation) {
        int separator = value.indexOf(':');
        return -1 != separator && generation.equals(value.substring(0, separator)) ? Long.parseLong(value.substring(separator + 1)) : 0L;
    }
    
    private static long parseRound(final String value) {
        return null == value ? 0L : Long.parseLong(value);
    }
    
    // A read fails while the registry center connection of the job is unavailable, or becomes unavailable while the read is made, as the registry center reads a node
    // which is missing then, which must not be taken as a round which is not completed.
    private <T> T readRegistryCenter(final Supplier<T> reader) {
        JobRegistry jobRegistry = JobRegistry.getInstance();
        OptionalLong connectionVersion = jobRegistry.findAvailableRegistryCenterConnectionVersion(jobName);
        ElasticJobPreconditions.checkState(connectionVersion.isPresent(),
                () -> new JobSystemException("Cannot read the dependencies of job '%s', its registry center connection is unavailable.", jobName));
        T result = reader.get();
        ElasticJobPreconditions.checkState(connectionVersion.equals(jobRegistry.findAvailableRegistryCenterConnectionVersion(jobName)),
                () -> new JobSystemException("Cannot read the dependencies of job '%s', its registry center connection was lost while reading.", jobName));
        return result;
    }
    
    // Runs the task on a thread of its own, which is never interrupted, as the registry center does not complete a call from an interrupted thread, and an interruption may arrive while a call
    // is made as well. The calling thread waits for it without being interrupted, and keeps its interrupt flag. The thread has the daemon status of the calling one, so that the JVM exits as it would
    // have done.
    private <T> T runUninterrupted(final Supplier<T> task) {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                result.set(task.get());
                // CHECKSTYLE:OFF
            } catch (final Throwable ex) {
                // CHECKSTYLE:ON
                failure.set(ex);
            }
        }, "elasticjob-" + jobName + "-dependency");
        worker.setDaemon(Thread.currentThread().isDaemon());
        worker.start();
        Uninterruptibles.joinUninterruptibly(worker);
        Throwable thrown = failure.get();
        if (null == thrown) {
            return result.get();
        }
        if (thrown instanceof RuntimeException || thrown instanceof Error) {
            // The stack trace of the failure ends at the thread which ran the task, so the stack trace of the calling thread is added to it.
            thrown.addSuppressed(new Throwable("The failure is thrown to the calling thread"));
        }
        Throwables.throwIfUnchecked(thrown);
        // A checked exception which a registry center throws although it does not declare it, which is wrapped by the calling thread.
        throw new JobSystemException(thrown);
    }
    
    private static RuntimeException combine(final RuntimeException failure, final RuntimeException ex) {
        if (null == failure) {
            return ex;
        }
        failure.addSuppressed(ex);
        return failure;
    }
    
    // The round of an upstream job which a sharding item is ready for, with the generation of the registration of this job with the upstream job.
    private static final class UpstreamRound {
        
        private final String generation;
        
        private final long round;
        
        UpstreamRound(final String generation, final long round) {
            this.generation = generation;
            this.round = round;
        }
    }
}
