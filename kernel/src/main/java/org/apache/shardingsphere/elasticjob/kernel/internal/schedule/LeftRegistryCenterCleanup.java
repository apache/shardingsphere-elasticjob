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

import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Collection;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Cleanup of a registry center object which a scheduler has used and the job does not use any more.
 *
 * <p>If the job keeps its data apart from that registry center now, nothing else of this JVM removes what has been written there, so this removes it.
 * It runs on a thread of its own, as the registry center may be unreachable, and no caller and no holder of the job lock is to wait for that. It decides what to do
 * only once no scheduler of the job is starting, and it is idempotent: it is tried again until it has either removed everything or found that the job still
 * uses the data.</p>
 */
@Slf4j
final class LeftRegistryCenterCleanup implements Runnable {
    
    private static final long FIRST_RETRY_MILLISECONDS = 500L;
    
    private static final long MAX_RETRY_MILLISECONDS = 30000L;
    
    // Far beyond any session timeout, after which the ephemeral nodes are removed by the registry center itself.
    private static final long GIVE_UP_NANOSECONDS = TimeUnit.HOURS.toNanos(1L);
    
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
                left.evictCacheData("/" + jobName);
                return true;
            }
        }
        // A registry center which cannot be reached does not even have its root.
        if (!left.isExisted("/")) {
            return false;
        }
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobName)) {
            // A scheduler which has registered meanwhile may use the data again.
            if (registered != JobRegistry.getInstance().getJobScheduleController(jobName) || !release(used)) {
                return false;
            }
        }
        left.evictCacheData("/" + jobName);
        return true;
    }
    
    // Remove what has been left, and tell whether it is gone. The executions for the left data are shut down first, so that the other instances can take over what
    // they were executing. The caller holds the job lock.
    private boolean release(final CoordinatorRegistryCenter used) {
        Predicate<Object> isLeft = each -> null == used || each == left
                || each != used && each instanceof CoordinatorRegistryCenter && Store.APART == compare(used, (CoordinatorRegistryCenter) each);
        processingItems.addAll(executor.takeProcessingItemsOfLeftRegistryCenters(isLeft));
        executor.shutdownExecutionsOfLeftRegistryCenters(isLeft);
        // Do not create the job again if it has been removed.
        if (!left.isExisted("/" + jobName)) {
            return left.isExisted("/");
        }
        String jobInstanceId = new JobInstance().getJobInstanceId();
        finishedFlagWriter.accept(jobInstanceId);
        InstanceService instanceService = new InstanceService(left, jobName);
        if (!processingItems.isEmpty()) {
            instanceService.persistGracefulShutdown(jobInstanceId, processingItems);
        }
        LeaderService leaderService = new LeaderService(left, jobName);
        leaderService.removeLeaderOfInstance(jobInstanceId);
        instanceService.removeInstance(jobInstanceId);
        // The calls of an unreachable registry center may do nothing without failing.
        return !leaderService.isLeaderInstance(jobInstanceId) && !instanceService.isInstanceExisted(jobInstanceId) && left.isExisted("/");
    }
    
    // Two registry center objects may read and write the same data, and then what is written through one of them belongs to the scheduler which uses the other. A node
    // which is written through one can be created through the other only if their data is apart, and creating it is one atomic step of the registry center, so a
    // stale read does not take shared data as apart. Nothing is decided while a registry center does not answer.
    private Store compare(final CoordinatorRegistryCenter used, final CoordinatorRegistryCenter other) {
        // The job has written its data through the other one, so it is not shared if that is missing. Writing there would create it again.
        if (!other.isExisted("/" + jobName)) {
            return other.isExisted("/") ? Store.APART : Store.UNKNOWN;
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
            other.remove(probe);
            used.remove(probe);
        }
    }
    
    private enum Store {
        
        SHARED, APART, UNKNOWN
    }
}
