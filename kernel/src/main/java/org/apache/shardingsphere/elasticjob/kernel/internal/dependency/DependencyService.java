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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Dependency service.
 *
 * <p>
 * A round of a job is one successful execution of a sharding item. The round of a job for a sharding item is the number of its rounds completed, and it is read as the
 * readiness of its downstream jobs. A sharding item is ready to run for the rounds of its upstream jobs which it has not consumed yet. Each upstream round is consumed
 * once, when the sharding item completes successfully with it, so a failed sharding item is ready again for the next round of its upstream jobs. A run whose consumed round
 * cannot be recorded, for example as the registry center is disconnected, is ready again as well.
 * </p>
 */
public final class DependencyService {
    
    // Attempts made to write a node before the write is given up, so that a transient failure of the registry center does not lose a round.
    private static final int WRITE_ATTEMPTS = 3;
    
    private final CoordinatorRegistryCenter regCenter;
    
    private final String jobName;
    
    private final ConfigurationService configService;
    
    private final JobNodeStorage jobNodeStorage;
    
    // The rounds which the sharding items being executed are ready for, with the generation of the consumed rounds they were ready under. They are consumed once the
    // sharding items complete successfully.
    private final Map<Integer, ReadyRound> readyRounds = new ConcurrentHashMap<>();
    
    // The completed rounds of the sharding items which could not be written, so that the next completion of a sharding item counts them too.
    private final Map<Integer, Long> unwrittenCompletedRounds = new ConcurrentHashMap<>();
    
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
     * Only the jobs which have been stored are checked, so a dependency on a job which has not started yet is checked when that job starts. The downstream jobs
     * which are registered with the job are checked too, as a downstream job in item mode needs the same sharding total count as the job.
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
                if (jobConfig.getJobName().equals(each)) {
                    throw new JobConfigurationException("Circular dependency found while checking job '%s', which is depended on by job '%s'.",
                            jobConfig.getJobName(), current.getJobName());
                }
                Optional<JobConfiguration> upstream = findJobConfiguration(regCenter, each);
                if (!upstream.isPresent()) {
                    continue;
                }
                if (JobDependencyMode.ITEM == current.getDependencyMode() && current.getShardingTotalCount() != upstream.get().getShardingTotalCount()) {
                    throw new JobConfigurationException("Job '%s' depends on job '%s' in item mode, so they must have the same sharding total count, but they are %s and %s.",
                            current.getJobName(), each, current.getShardingTotalCount(), upstream.get().getShardingTotalCount());
                }
                if (visited.add(each)) {
                    pending.push(upstream.get());
                }
            }
        }
    }
    
    private static void validateDownstreamJobs(final CoordinatorRegistryCenter regCenter, final JobConfiguration jobConfig) {
        JobNodeStorage jobNodeStorage = new JobNodeStorage(regCenter, jobConfig.getJobName());
        String downstreamsNode = DependencyNode.getDownstreamsNode();
        if (!jobNodeStorage.isJobNodeExisted(downstreamsNode)) {
            return;
        }
        for (String each : jobNodeStorage.getJobNodeChildrenKeys(downstreamsNode)) {
            Optional<JobConfiguration> downstream = findJobConfiguration(regCenter, each);
            if (!downstream.isPresent() || !downstream.get().getDependsOn().contains(jobConfig.getJobName())) {
                continue;
            }
            if (JobDependencyMode.ITEM == downstream.get().getDependencyMode() && downstream.get().getShardingTotalCount() != jobConfig.getShardingTotalCount()) {
                throw new JobConfigurationException("Job '%s' is depended on by job '%s' in item mode, so they must have the same sharding total count, but they are %s and %s.",
                        jobConfig.getJobName(), each, jobConfig.getShardingTotalCount(), downstream.get().getShardingTotalCount());
            }
        }
    }
    
    private static Optional<JobConfiguration> findJobConfiguration(final CoordinatorRegistryCenter regCenter, final String jobName) {
        return new JobNodeStorage(regCenter, jobName).isJobNodeExisted(ConfigurationNode.ROOT)
                ? Optional.of(new ConfigurationService(regCenter, jobName).load(false))
                : Optional.empty();
    }
    
    /**
     * Retain the sharding items which are ready to run, and remember the round each of them is ready for.
     *
     * @param shardingItems sharding items to be checked
     * @return ready sharding items, empty if the job does not depend on other jobs
     */
    public Collection<Integer> retainReadyShardingItems(final Collection<Integer> shardingItems) {
        Map<Integer, ReadyRound> result = computeReadyRounds(shardingItems);
        readyRounds.clear();
        readyRounds.putAll(result);
        return result.keySet();
    }
    
    /**
     * Judge whether the job has been set up, that is, its configuration is stored in the registry center.
     *
     * @return whether the job has been set up
     */
    public boolean isSetUp() {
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
        return configService.findDirectly().map(JobConfiguration::getDependsOn);
    }
    
    /**
     * Judge whether any sharding item of the job is ready to run.
     *
     * @return whether any sharding item is ready to run
     */
    public boolean hasReadyShardingItem() {
        List<Integer> shardingItems = IntStream.range(0, configService.load(true).getShardingTotalCount()).boxed().collect(Collectors.toList());
        return !computeReadyRounds(shardingItems).isEmpty();
    }
    
    private Map<Integer, ReadyRound> computeReadyRounds(final Collection<Integer> shardingItems) {
        JobConfiguration jobConfig = configService.load(true);
        Map<Integer, ReadyRound> result = new LinkedHashMap<>(shardingItems.size(), 1);
        if (!jobConfig.isDependent()) {
            return result;
        }
        boolean itemMode = JobDependencyMode.ITEM == jobConfig.getDependencyMode();
        // The generation is read before the rounds, so that a round which is read after the generation is renewed is stored under the earlier generation, which
        // is ignored, rather than being skipped.
        String generation = getGeneration();
        long jobRound = itemMode ? 0L : findJobRound(jobConfig.getDependsOn());
        for (int each : shardingItems) {
            long round = itemMode ? findItemRound(jobConfig.getDependsOn(), each) : jobRound;
            long consumedRound = getConsumedRound(each, generation);
            // The completed rounds of the upstream jobs only go back when an upstream job is removed and set up again, as they start from zero then. The rounds
            // are all new to the sharding item, so the consumed round is treated as zero.
            if (round < consumedRound) {
                consumedRound = 0L;
            }
            if (round > consumedRound) {
                result.put(each, new ReadyRound(round, generation));
            }
        }
        return result;
    }
    
    // The round of the job is the one all sharding items of all upstream jobs have completed, so each sharding item runs once for it.
    private long findJobRound(final Collection<String> upstreamJobNames) {
        long result = Long.MAX_VALUE;
        for (String each : upstreamJobNames) {
            Optional<JobConfiguration> upstream = findJobConfiguration(regCenter, each);
            if (!upstream.isPresent()) {
                return 0L;
            }
            for (int item = 0; item < upstream.get().getShardingTotalCount(); item++) {
                result = Math.min(result, getCompletedRound(each, item));
            }
        }
        return result;
    }
    
    private long findItemRound(final Collection<String> upstreamJobNames, final int item) {
        long result = Long.MAX_VALUE;
        for (String each : upstreamJobNames) {
            result = Math.min(result, getCompletedRound(each, item));
        }
        return result;
    }
    
    /**
     * Register that a sharding item has completed successfully.
     *
     * <p>
     * The round which the sharding item was ready for is consumed. If the job has downstream jobs, the completed round of the sharding item is increased, and the
     * downstream jobs are notified of it by a write to their trigger nodes, which makes them check their ready sharding items. A downstream job which has been removed,
     * or no longer depends on the job, is removed from the downstream jobs instead of being notified.
     * </p>
     *
     * @param item sharding item which has completed successfully
     */
    public void registerItemSucceeded(final int item) {
        ReadyRound readyRound = readyRounds.remove(item);
        RuntimeException failure = null;
        if (null != readyRound) {
            try {
                // A removed job is not written to again, as writing its consumed round would create its root node again. The check is made within the try, so that
                // a failure of the registry center does not stop the downstream jobs from being notified.
                // The round is stored with the generation it was ready under. Once the generation is renewed, readers ignore the round, so a sharding item which
                // was still running cannot count its round as consumed in the new generation.
                if (isSetUp()) {
                    replaceJobNodeWithRetry(jobNodeStorage, DependencyNode.getConsumedNode(item), readyRound.generation + ":" + readyRound.round);
                }
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                failure = ex;
            }
        }
        // The downstream jobs are notified even if the consumed round is not written, so that the completed round is not lost. A failure to notify them is thrown
        // with the one of the consumed round, rather than hiding it.
        if (JobRegistry.getInstance().hasDownstreamJobs(jobName)) {
            try {
                notifyDownstreamJobs(item);
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                if (null == failure) {
                    failure = ex;
                } else {
                    failure.addSuppressed(ex);
                }
            }
        }
        if (null != failure) {
            throw failure;
        }
    }
    
    private void notifyDownstreamJobs(final int item) {
        String downstreamsNode = DependencyNode.getDownstreamsNode();
        if (!jobNodeStorage.isJobNodeExisted(downstreamsNode)) {
            return;
        }
        List<String> downstreamJobNames = jobNodeStorage.getJobNodeChildrenKeys(downstreamsNode);
        if (downstreamJobNames.isEmpty()) {
            return;
        }
        // A completed round which could not be written is counted again by the next completion of the sharding item, so the count does not lag behind it.
        long completedRound = Math.max(getCompletedRound(jobName, item), unwrittenCompletedRounds.getOrDefault(item, 0L)) + 1L;
        try {
            replaceJobNodeWithRetry(jobNodeStorage, DependencyNode.getCompletedNode(item), completedRound);
            unwrittenCompletedRounds.remove(item);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            unwrittenCompletedRounds.put(item, completedRound);
            throw ex;
        }
        // A downstream job which cannot be notified does not stop the others from being notified, and the failure is thrown once all of them are tried.
        RuntimeException failure = null;
        for (String each : downstreamJobNames) {
            try {
                notifyDownstreamJob(each, completedRound);
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                if (null == failure) {
                    failure = ex;
                } else {
                    failure.addSuppressed(ex);
                }
            }
        }
        if (null != failure) {
            throw failure;
        }
    }
    
    private void notifyDownstreamJob(final String downstreamJobName, final long completedRound) {
        Optional<JobConfiguration> downstream = findJobConfiguration(regCenter, downstreamJobName);
        if (!downstream.isPresent() || !downstream.get().getDependsOn().contains(jobName)) {
            // Only the marker is removed, so that the root node of a removed job is not created again by writing its trigger node.
            jobNodeStorage.removeJobNodeIfExisted(DependencyNode.getDownstreamNode(downstreamJobName));
            return;
        }
        replaceJobNodeWithRetry(new JobNodeStorage(regCenter, downstreamJobName), DependencyNode.getTriggerNode(), completedRound);
    }
    
    /**
     * Register the job as a downstream job of an upstream job, so that the upstream job notifies it when its sharding items complete.
     *
     * <p>
     * An upstream job which has not been set up is not registered with, as writing the marker would create its root node. The registration is made again by
     * {@link DependencyListenerManager}, when the upstream job is set up, or when the upstream jobs are synchronized periodically.
     * </p>
     *
     * @param upstreamJobNames names of the upstream jobs
     */
    public void registerAsDownstream(final Collection<String> upstreamJobNames) {
        // A job which is not set up, for example a removed one, is not registered, as writing its nodes would create its root node again.
        if (upstreamJobNames.isEmpty() || !isSetUp()) {
            return;
        }
        for (String each : upstreamJobNames) {
            JobNodeStorage upstreamJobNodeStorage = new JobNodeStorage(regCenter, each);
            String downstreamNode = DependencyNode.getDownstreamNode(jobName);
            if (upstreamJobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT) && !upstreamJobNodeStorage.isJobNodeExisted(downstreamNode)) {
                // A missing marker means the upstream job has been set up again, or has been added to the upstream jobs. The generation of the consumed rounds is renewed
                // before the marker is written, so that the upstream job does not notify this job of a round before the consumed rounds are renewed.
                renewGeneration();
                upstreamJobNodeStorage.replaceJobNode(downstreamNode, jobName);
            }
        }
    }
    
    // A new generation makes the consumed rounds stored with the former generation count as zero, so the rounds of an upstream job which is set up again are new.
    // A sharding item which is still running writes its round with the former generation, which is ignored in the same way.
    private void renewGeneration() {
        replaceJobNodeWithRetry(jobNodeStorage, DependencyNode.getGenerationNode(), UUID.randomUUID().toString());
    }
    
    private String getGeneration() {
        String result = jobNodeStorage.getJobNodeDataDirectly(DependencyNode.getGenerationNode());
        return null == result ? "" : result;
    }
    
    /**
     * Remove the job from the downstream jobs of its upstream jobs.
     *
     * @param upstreamJobNames names of the upstream jobs
     */
    public void unregisterFromUpstreamJobs(final Collection<String> upstreamJobNames) {
        for (String each : upstreamJobNames) {
            new JobNodeStorage(regCenter, each).removeJobNodeIfExisted(DependencyNode.getDownstreamNode(jobName));
        }
    }
    
    /**
     * Refresh whether the job has downstream jobs, which its sharding items check when they complete.
     */
    public void refreshHasDownstreamJobs() {
        String downstreamsNode = DependencyNode.getDownstreamsNode();
        boolean result = jobNodeStorage.isJobNodeExisted(downstreamsNode) && !jobNodeStorage.getJobNodeChildrenKeys(downstreamsNode).isEmpty();
        JobRegistry.getInstance().setHasDownstreamJobs(jobName, result);
    }
    
    private static void replaceJobNodeWithRetry(final JobNodeStorage storage, final String node, final Object value) {
        RuntimeException failure = null;
        for (int attempt = 0; attempt < WRITE_ATTEMPTS; attempt++) {
            try {
                storage.replaceJobNode(node, value);
                return;
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                failure = ex;
            }
        }
        throw failure;
    }
    
    private long getCompletedRound(final String upstreamJobName, final int item) {
        return parseRound(new JobNodeStorage(regCenter, upstreamJobName).getJobNodeDataDirectly(DependencyNode.getCompletedNode(item)));
    }
    
    // The consumed round is stored with the generation it was consumed under, so it counts only under the same generation.
    private long getConsumedRound(final int item, final String generation) {
        String value = jobNodeStorage.getJobNodeDataDirectly(DependencyNode.getConsumedNode(item));
        if (null == value) {
            return 0L;
        }
        int separator = value.indexOf(':');
        return -1 != separator && generation.equals(value.substring(0, separator)) ? Long.parseLong(value.substring(separator + 1)) : 0L;
    }
    
    private static long parseRound(final String value) {
        return null == value ? 0L : Long.parseLong(value);
    }
    
    // The round which a sharding item is ready for, and the generation of the consumed rounds it was ready under.
    private static final class ReadyRound {
        
        private final long round;
        
        private final String generation;
        
        ReadyRound(final long round, final String generation) {
            this.round = round;
            this.generation = generation;
        }
    }
}
