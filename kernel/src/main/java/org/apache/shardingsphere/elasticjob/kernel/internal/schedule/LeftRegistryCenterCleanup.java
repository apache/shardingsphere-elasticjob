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

package org.apache.shardingsphere.elasticjob.kernel.internal.schedule;

import com.google.common.base.Strings;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.GracefulShutdownNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Cleanup of a registry center object which a scheduler has used and the job does not use any more.
 *
 * <p>If the job keeps its data apart from that registry center now, nothing else of this JVM removes what has been written there, so this removes it.
 * It runs on a thread of its own, as the registry center may be unreachable, and no caller is to wait for that. It decides what to do only once no scheduler of the
 * job is starting, and it is idempotent: it is tried again until it has either removed everything or found that the job still uses the data.</p>
 *
 * <p>The job lock is never held while a registry center is called, apart from releasing the cache of the left one, as such a call can block for as long as the
 * registry center is unreachable, and nothing of the job could be shut down then. So a scheduler which uses the same data may register at any time. It is not to
 * lose what it writes, so only what is known to be left is removed, and only conditionally: a node is read first, it is checked then that no scheduler has
 * registered, and it is removed only if it still holds what has been read. Every scheduler writes an instance node with a value of its own, and the graceful
 * shutdown node which is written here differs from the ones which schedulers write.</p>
 */
@Slf4j
public final class LeftRegistryCenterCleanup implements Runnable {
    
    private static final long FIRST_RETRY_MILLISECONDS = 500L;
    
    private static final long MAX_RETRY_MILLISECONDS = 30000L;
    
    // Far beyond any session timeout, after which the ephemeral nodes are removed by the registry center itself.
    private static final long GIVE_UP_NANOSECONDS = TimeUnit.HOURS.toNanos(1L);
    
    private static final int MAX_PLACEHOLDER_LENGTH = 1000;
    
    private static final AtomicInteger PLACEHOLDERS = new AtomicInteger();
    
    private final String jobName;
    
    private final CoordinatorRegistryCenter left;
    
    private final ElasticJobExecutor executor;
    
    private final Consumer<String> finishedFlagWriter;
    
    private final Collection<Integer> processingItems;
    
    LeftRegistryCenterCleanup(final String jobName, final CoordinatorRegistryCenter left, final ElasticJobExecutor executor, final Consumer<String> finishedFlagWriter,
                              final Collection<Integer> processingItems) {
        this.jobName = jobName;
        this.left = left;
        this.executor = executor;
        this.finishedFlagWriter = finishedFlagWriter;
        this.processingItems = new HashSet<>(processingItems);
    }
    
    void start() {
        Thread result = new Thread(this, "elasticjob-left-registry-center-" + jobName);
        result.setDaemon(true);
        result.start();
    }
    
    @Override
    public void run() {
        long startedAt = System.nanoTime();
        long delay = FIRST_RETRY_MILLISECONDS;
        while (!tryCleanUp()) {
            if (System.nanoTime() - startedAt > GIVE_UP_NANOSECONDS) {
                log.warn("Give up removing what has been left of job '{}' in a registry center which it does not use any more.", jobName);
                return;
            }
            try {
                Thread.sleep(delay);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            delay = Math.min(delay * 2L, MAX_RETRY_MILLISECONDS);
        }
    }
    
    private boolean tryCleanUp() {
        try {
            return cleanUp();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to remove what has been left of job '{}' in a registry center which it does not use any more, try again.", jobName, ex);
            return false;
        }
    }
    
    // Whether nothing is left to do.
    private boolean cleanUp() {
        JobScheduleController registered;
        CoordinatorRegistryCenter used;
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobName)) {
            registered = JobRegistry.getInstance().getJobScheduleController(jobName);
            if (null != registered && registered.isStarting()) {
                return false;
            }
            used = null == registered ? null : JobRegistry.getInstance().getRegCenter(jobName);
        }
        if (used == left || null != registered && null == used) {
            return true;
        }
        if (null != used) {
            Store store = compare(used, left);
            if (Store.UNKNOWN == store) {
                return false;
            }
            if (Store.SHARED == store) {
                // An earlier round may have written it, before it was known that the data is shared.
                removeGracefulShutdownNode();
                evictLeftCacheData();
                return true;
            }
        }
        if (!isAnswering(left) || !release(registered, used)) {
            return false;
        }
        evictLeftCacheData();
        return true;
    }
    
    // A later scheduler may use the left registry center object again, and then its cache and listeners are the ones of that scheduler. The job lock keeps such a
    // scheduler from registering between the check and the eviction, which is local to the client.
    private void evictLeftCacheData() {
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobName)) {
            if (left != JobRegistry.getInstance().getRegCenter(jobName)) {
                left.evictCacheData("/" + jobName);
            }
        }
    }
    
    // Remove what has been left, and tell whether it is gone. The executions for the left data are shut down first, so that the other instances can take over what
    // they were executing.
    private boolean release(final JobScheduleController registered, final CoordinatorRegistryCenter used) {
        Set<Object> apart = findApartRegistryCenters(used);
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobName)) {
            // A scheduler which has registered meanwhile may use the data again. Nothing of the registry center is called here.
            if (registered != JobRegistry.getInstance().getJobScheduleController(jobName)) {
                return false;
            }
            processingItems.addAll(executor.takeProcessingItemsOfLeftRegistryCenters(apart::contains));
            executor.shutdownExecutionsOfLeftRegistryCenters(apart::contains);
        }
        String jobInstanceId = new JobInstance().getJobInstanceId();
        // Nothing is written to a job whose configuration has been removed, so that the job is not created again.
        if (left.isExisted(new JobNodePath(jobName).getConfigNodePath())) {
            finishedFlagWriter.accept(jobInstanceId);
            if (!processingItems.isEmpty() && !writeGracefulShutdownNode(registered, jobInstanceId)) {
                return false;
            }
        }
        // The leader is removed only while no scheduler writes to the left data: its instance node is gone.
        return removeNode(registered, new JobNodePath(jobName).getFullPath(new InstanceNode(jobName).getInstancePath(jobInstanceId)), null)
                && removeNode(registered, new JobNodePath(jobName).getFullPath(LeaderNode.INSTANCE), jobInstanceId) && isAnswering(left);
    }
    
    // A scheduler which registers writes its instance node first, so it is seen here if the value read is one of its values. Returns whether the node is gone, or
    // holds another value than the expected one.
    private boolean removeNode(final JobScheduleController registered, final String path, final String expected) {
        String value = left.getDirectly(path);
        if (null == value || null != expected && !expected.equals(value)) {
            return true;
        }
        if (registered != JobRegistry.getInstance().getJobScheduleController(jobName)) {
            return false;
        }
        return left.removeIfEquals(path, value);
    }
    
    // The write of a registry center can fail and still be applied at any later time, also after a scheduler which uses the same data has registered, and the items
    // listed would then not be failed over if that scheduler crashed. So a placeholder which lists no item is written first, and only it is replaced by the list. A
    // scheduler removes the node when it registers, and no placeholder is written twice, so a late replacement finds nothing to replace, and a late placeholder
    // lists nothing. It never replaces a node which a scheduler has written. Returns whether the items are listed, or a scheduler lists its own.
    private boolean writeGracefulShutdownNode(final JobScheduleController registered, final String jobInstanceId) {
        String path = getGracefulShutdownPath(jobInstanceId);
        String value = left.getDirectly(path);
        String list = getGracefulShutdownValue();
        if (null != value && !isWrittenByCleanup(value) || list.equals(value)) {
            return true;
        }
        // A list of an earlier round, which more items have been found since, is replaced directly, so that its items stay listed.
        if (null == value || isPlaceholder(value)) {
            String placeholder = createPlaceholder();
            if (!left.compareAndSet(path, value, placeholder, true)) {
                return false;
            }
            value = placeholder;
        }
        // Checked after the placeholder, so the list is only written if the scheduler has not registered before the placeholder was.
        if (registered != JobRegistry.getInstance().getJobScheduleController(jobName)) {
            removeGracefulShutdownNode();
            return false;
        }
        return left.compareAndSet(path, value, list, true);
    }
    
    private void removeGracefulShutdownNode() {
        String path = getGracefulShutdownPath(new JobInstance().getJobInstanceId());
        String value = left.getDirectly(path);
        if (null != value && isWrittenByCleanup(value)) {
            left.removeIfEquals(path, value);
        }
    }
    
    private String getGracefulShutdownPath(final String jobInstanceId) {
        return new JobNodePath(jobName).getFullPath(new GracefulShutdownNode().getNodePath(jobInstanceId));
    }
    
    private boolean isWrittenByCleanup(final String gracefulShutdownValue) {
        return gracefulShutdownValue.endsWith(",");
    }
    
    // Delimiters only, which readers of every version read as no item. Each one of this JVM differs, up to a number which no pending write outlasts.
    private String createPlaceholder() {
        return Strings.repeat(",", PLACEHOLDERS.getAndIncrement() % MAX_PLACEHOLDER_LENGTH + 1);
    }
    
    private boolean isPlaceholder(final String gracefulShutdownValue) {
        return gracefulShutdownValue.chars().allMatch(each -> ',' == each);
    }
    
    // The trailing delimiter, which readers ignore, tells it apart from the nodes which schedulers write.
    private String getGracefulShutdownValue() {
        return processingItems.stream().sorted().map(String::valueOf).collect(Collectors.joining(",", "", ","));
    }
    
    // The registry center objects of the executions of the job whose data is apart from the one which the job uses, including the left one.
    private Set<Object> findApartRegistryCenters(final CoordinatorRegistryCenter used) {
        Set<Object> result = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Object each : executor.findRegistryCentersOfExecutions()) {
            if (null == used || each != used && each instanceof CoordinatorRegistryCenter && Store.APART == compare(used, (CoordinatorRegistryCenter) each)) {
                result.add(each);
            }
        }
        result.add(left);
        return result;
    }
    
    private boolean isAnswering(final CoordinatorRegistryCenter registryCenter) {
        return !findJobNames(registryCenter).isEmpty();
    }
    
    // A registry center lists no job while it is unreachable or closed, but also when the only one it had has been removed. A write, which an unavailable registry
    // center does not make, tells them apart: the node written is listed with the jobs, so the list is not empty when the registry center answers. The node has one
    // name, as Nacos keeps a config of every name which has been written. So one of another writer may be listed, which tells nothing, and nothing is decided until
    // the node can be created: it is ephemeral, so the one of a process which has died goes with its session.
    private Collection<String> findJobNames(final CoordinatorRegistryCenter registryCenter) {
        Collection<String> result = registryCenter.getChildrenKeys("/").stream().filter(each -> !JobNodePath.PROBE_NAME.equals(each)).collect(Collectors.toList());
        String probe = "/" + JobNodePath.PROBE_NAME;
        if (!result.isEmpty() || !registryCenter.compareAndSet(probe, null, UUID.randomUUID().toString(), true)) {
            return result;
        }
        try {
            return registryCenter.getChildrenKeys("/");
        } finally {
            registryCenter.remove(probe);
        }
    }
    
    // Two registry center objects may read and write the same data, and then what is written through one of them belongs to the scheduler which uses the other. A node
    // which is written through one can be created through the other only if their data is apart, and creating it is one atomic step of the registry center, so a
    // stale read does not take shared data as apart. Nothing is decided while a registry center does not answer.
    private Store compare(final CoordinatorRegistryCenter used, final CoordinatorRegistryCenter other) {
        // Nothing is decided while the other one does not answer. If it answers without listing the job, the job has been removed from it.
        Collection<String> jobNames = findJobNames(other);
        if (!jobNames.contains(jobName)) {
            return jobNames.isEmpty() ? Store.UNKNOWN : Store.APART;
        }
        // A job without configuration has been removed, and writing to it would bring it back.
        if (!other.isExisted(new JobNodePath(jobName).getConfigNodePath())) {
            return Store.APART;
        }
        String probe = "/" + jobName + "/systemTime/" + UUID.randomUUID();
        try {
            used.persist(probe, probe);
            if (!probe.equals(used.getDirectly(probe))) {
                return Store.UNKNOWN;
            }
            if (other.compareAndSet(probe, null, probe)) {
                return Store.APART;
            }
            return probe.equals(other.getDirectly(probe)) ? Store.SHARED : Store.UNKNOWN;
        } finally {
            // The one in use is cleared first, and in any case.
            try {
                used.remove(probe);
            } finally {
                other.remove(probe);
            }
        }
    }
    
    private enum Store {
        
        SHARED, APART, UNKNOWN
    }
}
