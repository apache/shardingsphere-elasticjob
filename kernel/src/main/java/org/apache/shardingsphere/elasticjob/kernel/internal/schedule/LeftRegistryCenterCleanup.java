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
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Cleanup of a registry center object which a scheduler has used and the job does not use any more.
 *
 * <p>If the job keeps its data apart from that registry center now, nothing else of this JVM removes what has been written there, so this removes it.
 * It runs on a thread of its own, as the registry center may be unreachable, and no caller is to wait for that. It decides what to do only once no scheduler of the
 * job is starting, and it is idempotent: it is tried again until it has either removed everything or found that the job still uses the data.</p>
 *
 * <p>The job lock is never held while a registry center is called, apart from releasing the cache of the left one, as such a call can block for as long as the
 * registry center is unreachable, and nothing of the job could be shut down then. So a scheduler may register while the nodes are removed, and use the same data,
 * which cannot be excluded beforehand. If it does, and its instance node may have been removed, it writes the node again, mutually exclusive with its shutdown.
 * A scheduler whose data is apart from the left one is not written to. Until it is known to be apart, a removal of its instance node is not yet taken as a request
 * to shut down, see {@link #isRemovingNodesOfOtherThan(String, JobScheduleController)}, but checked again later.</p>
 */
@Slf4j
public final class LeftRegistryCenterCleanup implements Runnable {
    
    // The cleanups which are removing nodes, each with the scheduler which was registered when it started to.
    private static final Set<LeftRegistryCenterCleanup> REMOVING = ConcurrentHashMap.newKeySet();
    
    private static final long FIRST_RETRY_MILLISECONDS = 500L;
    
    private static final long MAX_RETRY_MILLISECONDS = 30000L;
    
    // Far beyond any session timeout, after which the ephemeral nodes are removed by the registry center itself.
    private static final long GIVE_UP_NANOSECONDS = TimeUnit.HOURS.toNanos(1L);
    
    private final String jobName;
    
    private final CoordinatorRegistryCenter left;
    
    private final ElasticJobExecutor executor;
    
    private final Consumer<String> finishedFlagWriter;
    
    private final Collection<Integer> processingItems;
    
    // Whether nodes may have been removed, and the scheduler which was registered before the first one was, null if none. Only the thread of the cleanup writes them.
    private volatile boolean removalStarted;
    
    private volatile JobScheduleController registeredBeforeRemoval;
    
    // The latest scheduler which has been found to use data apart from the left one.
    private volatile JobScheduleController apartScheduler;
    
    // Whether an instance node has been removed while a scheduler which had registered since the removal started might have written it.
    private boolean instanceNodeOfNewerSchedulerRemoved;
    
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
                REMOVING.remove(this);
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
    
    /**
     * Judge whether the nodes of the job are being removed by a cleanup which started before a scheduler registered, and which has not found that scheduler to use
     * data apart from the one it removes. The removal of the instance node of that scheduler may not be a request to shut it down then.
     *
     * @param jobName job name
     * @param scheduler scheduler
     * @return whether the nodes of the job are being removed by such a cleanup
     */
    public static boolean isRemovingNodesOfOtherThan(final String jobName, final JobScheduleController scheduler) {
        return REMOVING.stream().anyMatch(each -> each.jobName.equals(jobName) && each.registeredBeforeRemoval != scheduler && each.apartScheduler != scheduler);
    }
    
    // Whether nothing is left to do. A scheduler which has registered while nodes were removed is repaired in any case, also when the removal has failed.
    private boolean tryCleanUp() {
        boolean result = false;
        try {
            result = cleanUp();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to remove what has been left of job '{}' in a registry center which it does not use any more, try again.", jobName, ex);
        }
        try {
            if (!repairSchedulerRegisteredSinceRemoval()) {
                return false;
            }
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to write the nodes of job '{}' again, try again.", jobName, ex);
            return false;
        }
        REMOVING.remove(this);
        return result;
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
                evictLeftCacheData();
                return true;
            }
            apartScheduler = registered;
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
        if (!removalStarted) {
            registeredBeforeRemoval = registered;
            removalStarted = true;
        }
        REMOVING.add(this);
        String jobInstanceId = new JobInstance().getJobInstanceId();
        InstanceService instanceService = new InstanceService(left, jobName);
        // Nothing is written to a job whose configuration has been removed, so that the job is not created again.
        if (left.isExisted(new JobNodePath(jobName).getConfigNodePath())) {
            finishedFlagWriter.accept(jobInstanceId);
            if (!processingItems.isEmpty()) {
                instanceService.persistGracefulShutdown(jobInstanceId, processingItems);
            }
        }
        LeaderService leaderService = new LeaderService(left, jobName);
        leaderService.removeLeaderOfInstance(jobInstanceId);
        removeInstanceNode(instanceService, jobInstanceId);
        // The calls of an unreachable registry center may do nothing without failing, and then its job is not found either.
        return !leaderService.isLeaderInstance(jobInstanceId) && !instanceService.isInstanceExisted(jobInstanceId) && isAnswering(left);
    }
    
    // Only a node which is there is removed, so that a scheduler is not written a node again which someone else has removed to shut it down.
    private void removeInstanceNode(final InstanceService instanceService, final String jobInstanceId) {
        if (!instanceService.isInstanceExisted(jobInstanceId)) {
            return;
        }
        try {
            instanceService.removeInstance(jobInstanceId);
        } finally {
            // A scheduler which registers after this writes its node after the removal.
            JobScheduleController registered = JobRegistry.getInstance().getJobScheduleController(jobName);
            if (null != registered && registered != registeredBeforeRemoval) {
                instanceNodeOfNewerSchedulerRemoved = true;
            }
        }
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
    
    // A scheduler which registered after the removal started may use the same data, and then what it has written may have been removed. Returns whether no scheduler
    // is left to repair.
    private boolean repairSchedulerRegisteredSinceRemoval() {
        if (!removalStarted) {
            return true;
        }
        JobScheduleController registered;
        CoordinatorRegistryCenter used;
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobName)) {
            registered = JobRegistry.getInstance().getJobScheduleController(jobName);
            if (null == registered || registered == registeredBeforeRemoval) {
                return true;
            }
            if (registered.isStarting()) {
                return false;
            }
            used = JobRegistry.getInstance().getRegCenter(jobName);
        }
        if (null == used) {
            return true;
        }
        if (used != left) {
            Store store = compare(used, left);
            if (Store.UNKNOWN == store) {
                return false;
            }
            if (Store.APART == store) {
                apartScheduler = registered;
                return true;
            }
        }
        registered.reassertRegistration(instanceNodeOfNewerSchedulerRemoved, !processingItems.isEmpty());
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobName)) {
            if (registered != JobRegistry.getInstance().getJobScheduleController(jobName)) {
                return false;
            }
        }
        instanceNodeOfNewerSchedulerRemoved = false;
        return true;
    }
    
    // A registry center which holds a job lists none while it is unreachable or closed. Some answer then that any root exists, and fail no read.
    private boolean isAnswering(final CoordinatorRegistryCenter registryCenter) {
        return !registryCenter.getChildrenKeys("/").isEmpty();
    }
    
    // Two registry center objects may read and write the same data, and then what is written through one of them belongs to the scheduler which uses the other. A node
    // which is written through one can be created through the other only if their data is apart, and creating it is one atomic step of the registry center, so a
    // stale read does not take shared data as apart. Nothing is decided while a registry center does not answer.
    private Store compare(final CoordinatorRegistryCenter used, final CoordinatorRegistryCenter other) {
        // Nothing is decided while the other one lists no job, as it may be unreachable or closed. If it lists other jobs only, this one has been removed from it.
        Collection<String> jobNames = other.getChildrenKeys("/");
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
