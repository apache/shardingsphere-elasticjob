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

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ListenerNotifierManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ReconnectionRestorations;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Job registry.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JobRegistry {
    
    private static volatile JobRegistry instance;
    
    private final Map<String, JobScheduleController> schedulerMap = new ConcurrentHashMap<>();
    
    private final Map<String, CoordinatorRegistryCenter> regCenterMap = new ConcurrentHashMap<>();
    
    private final Map<String, JobInstance> jobInstanceMap = new ConcurrentHashMap<>();
    
    private final Map<String, Boolean> jobRunningMap = new ConcurrentHashMap<>();
    
    private final Map<String, Integer> currentShardingTotalCountMap = new ConcurrentHashMap<>();
    
    private final Map<String, String> currentLabelMap = new ConcurrentHashMap<>();
    
    private final Map<String, RegistryCenterConnectionState> regCenterConnectionStateMap = new ConcurrentHashMap<>();
    
    // The registry center which the connection state listener of each job is registered in.
    private final Map<String, CoordinatorRegistryCenter> connectionStateListenerRegistryCenters = new ConcurrentHashMap<>();
    
    // Held weakly, as the connection state listeners which use the state of a job hold it, so none is left of a scheduler which fails before it is registered.
    private final LoadingCache<String, ReconnectionRestorations> reconnectionRestorationsMap = CacheBuilder.newBuilder().weakValues().build(CacheLoader.from(key -> new ReconnectionRestorations()));
    
    private final Map<String, JobLock> jobLocks = new ConcurrentHashMap<>();
    
    // A schedule controller which is shut down and a newer one of the same job have to use the same lock. A thread keeps the lock referenced while it holds or waits
    // for it, so the locks are held weakly, and a job name which nothing locks takes no memory.
    private final LoadingCache<String, Object> registrationLocks = CacheBuilder.newBuilder().weakValues().build(CacheLoader.from(key -> new Object()));
    
    /**
     * Get instance of job registry.
     * 
     * @return instance of job registry
     */
    public static JobRegistry getInstance() {
        if (null == instance) {
            synchronized (JobRegistry.class) {
                if (null == instance) {
                    instance = new JobRegistry();
                }
            }
        }
        return instance;
    }
    
    /**
     * Acquire the lock which serializes the lifecycle operations of a job.
     *
     * <p>A scheduler registers itself and starts its listeners while it holds the lock, and an older scheduler of the same job shuts down while it holds the lock.
     * So a new scheduler of the job cannot be registered in the middle of the shutdown of the older one, and the older one cannot remove the registrations of the new one.</p>
     *
     * @param jobName job name
     * @return lock of the job, which is released by {@link JobLock#close()}
     */
    public JobLock acquireJobLock(final String jobName) {
        JobLock result = jobLocks.compute(jobName, (key, existing) -> {
            JobLock lock = null == existing ? new JobLock(key) : existing;
            lock.references++;
            return lock;
        });
        result.lock.lock();
        return result;
    }
    
    private void releaseJobLock(final String jobName, final JobLock jobLock) {
        jobLock.lock.unlock();
        // The lock which is held is the one in the map, as the entry is only removed when the last holder has released it.
        jobLocks.computeIfPresent(jobName, (key, existing) -> {
            existing.references--;
            return 0 == existing.references ? null : existing;
        });
        // The deliveries which were deferred while the lock was held run now, outside the lock, and a failing one does not keep the others from running.
        for (Runnable each : jobLock.takeDeferredDeliveries()) {
            try {
                each.run();
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                log.warn("Failed to deliver an effect on job '{}' which was deferred by the job lock.", jobName, ex);
            }
        }
    }
    
    /**
     * Deliver an effect on the job, such as a registry center connection state or the trigger of the job, outside the job lock.
     *
     * <p>A delivery made while the job lock is held, by another thread or by the thread which holds it, is deferred until the lock is released, so that the
     * callback does not wait for the lifecycle of the job, and the thread which holds the job lock does not take the lock of the schedule controller, which is
     * taken before the job lock. A delivery made while the lock is free runs at once.</p>
     *
     * @param jobName job name
     * @param delivery delivery of the effect
     */
    public void deliverWhenJobLockReleased(final String jobName, final Runnable delivery) {
        JobLock jobLock = jobLocks.get(jobName);
        if (null == jobLock || !jobLock.deferDelivery(delivery)) {
            delivery.run();
        }
    }
    
    /**
     * Register registry center.
     *
     * @param jobName job name
     * @param regCenter registry center
     */
    public void registerRegistryCenter(final String jobName, final CoordinatorRegistryCenter regCenter) {
        regCenterMap.put(jobName, regCenter);
        regCenter.addCacheData("/" + jobName);
    }
    
    /**
     * Register job.
     * 
     * @param jobName job name
     * @param jobScheduleController job schedule controller
     */
    public void registerJob(final String jobName, final JobScheduleController jobScheduleController) {
        synchronized (getRegistrationLock(jobName)) {
            JobScheduleController replaced = schedulerMap.put(jobName, jobScheduleController);
            // The replaced scheduler is no longer the current one of the job, so it must not run the job or release the resources which the job shares.
            if (null != replaced && replaced != jobScheduleController) {
                replaced.markSuperseded();
            }
        }
    }
    
    /**
     * Run the action, unless another schedule controller of the job has been registered since. A registration of the job waits for the action, so what the action
     * removes is not the data of a newer scheduler.
     *
     * @param jobName job name
     * @param jobScheduleController job schedule controller which the action is run for
     * @param action action
     */
    public void runUnlessRegisteredAgain(final String jobName, final JobScheduleController jobScheduleController, final Runnable action) {
        synchronized (getRegistrationLock(jobName)) {
            JobScheduleController registered = schedulerMap.get(jobName);
            if (null == registered || jobScheduleController == registered) {
                action.run();
            }
        }
    }
    
    private Object getRegistrationLock(final String jobName) {
        return registrationLocks.getUnchecked(jobName);
    }
    
    /**
     * Snapshot the registry state which a scheduler of the job writes when it registers its start up info.
     *
     * <p>It is taken while the job lock is held, before the scheduler writes its state, so that a failed scheduler can restore it.</p>
     *
     * @param jobName job name
     * @return snapshot of the registry state of the job
     */
    StartUpState snapshotStartUpState(final String jobName) {
        try (JobLock ignored = acquireJobLock(jobName)) {
            return new StartUpState(regCenterMap.get(jobName), jobInstanceMap.get(jobName), currentShardingTotalCountMap.get(jobName), currentLabelMap.get(jobName));
        }
    }
    
    /**
     * Restore the job schedule controller which was registered before a scheduler of the job failed to start.
     *
     * <p>The failed scheduler is not returned, so it is marked as superseded and must not stay registered, otherwise the scheduler it replaces would no longer be
     * the current one of the job. If the job had no scheduler before, it has none again. The registry state written by the failed scheduler is restored as well,
     * so the scheduler it replaces keeps the sharding total count, the label and the instance of the job, or the registry state is released as a shutdown releases it when
     * there is no such scheduler. Nothing is restored when a newer scheduler of the job has registered meanwhile, as it keeps the registry state of the job. When
     * the job has been shut down meanwhile, nothing is registered, and the registry state written by the failed scheduler is released.</p>
     *
     * @param jobName job name
     * @param failedJobScheduleController job schedule controller of the scheduler which failed to start
     * @param previousJobScheduleController job schedule controller registered before the failed one, null if none
     * @param previousStartUpState registry state of the job before the failed scheduler wrote its state
     */
    void restoreJobScheduleController(final String jobName, final JobScheduleController failedJobScheduleController,
                                      final JobScheduleController previousJobScheduleController, final StartUpState previousStartUpState) {
        try (JobLock ignored = acquireJobLock(jobName)) {
            failedJobScheduleController.markSuperseded();
            JobScheduleController registered = schedulerMap.get(jobName);
            if (null != registered && registered != failedJobScheduleController) {
                // A newer scheduler of the job has registered meanwhile, so the registry state of the job belongs to it, and nothing is restored.
                return;
            }
            if (failedJobScheduleController == registered) {
                synchronized (getRegistrationLock(jobName)) {
                    if (null == previousJobScheduleController) {
                        schedulerMap.remove(jobName);
                    } else {
                        previousJobScheduleController.clearSuperseded();
                        schedulerMap.put(jobName, previousJobScheduleController);
                    }
                }
            }
            restoreStartUpState(jobName, previousStartUpState);
        }
    }
    
    private void restoreStartUpState(final String jobName, final StartUpState previousStartUpState) {
        CoordinatorRegistryCenter releasedRegCenter = null;
        if (null == previousStartUpState.regCenter) {
            // The registry center of the failed scheduler is released as shutdown does, and so is the connection state, so that a connection event which a failed
            // scheduler has recorded does not stay. A live replaced scheduler keeps its own connection state.
            releasedRegCenter = regCenterMap.remove(jobName);
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor(jobName);
            regCenterConnectionStateMap.remove(jobName);
            reconnectionRestorationsMap.invalidate(jobName);
        } else {
            regCenterMap.put(jobName, previousStartUpState.regCenter);
        }
        restoreValue(jobInstanceMap, jobName, previousStartUpState.jobInstance);
        restoreValue(currentShardingTotalCountMap, jobName, previousStartUpState.currentShardingTotalCount);
        restoreValue(currentLabelMap, jobName, previousStartUpState.currentLabel);
        // Evicting the cache can notify listeners, and a listener can create a new scheduler of the job, so the eviction is the last step.
        if (null != releasedRegCenter) {
            releasedRegCenter.evictCacheData("/" + jobName);
        }
    }
    
    private <T> void restoreValue(final Map<String, T> map, final String jobName, final T previousValue) {
        if (null == previousValue) {
            map.remove(jobName);
        } else {
            map.put(jobName, previousValue);
        }
    }
    
    /**
     * Get job schedule controller.
     * 
     * @param jobName job name
     * @return job schedule controller
     */
    public JobScheduleController getJobScheduleController(final String jobName) {
        return schedulerMap.get(jobName);
    }
    
    /**
     * Get registry center.
     *
     * @param jobName job name
     * @return registry center
     */
    public CoordinatorRegistryCenter getRegCenter(final String jobName) {
        return regCenterMap.get(jobName);
    }
    
    /**
     * Add job instance.
     *
     * @param jobName job name
     * @param jobInstance job instance
     */
    public void addJobInstance(final String jobName, final JobInstance jobInstance) {
        jobInstanceMap.put(jobName, jobInstance);
    }
    
    /**
     * Get job instance.
     *
     * @param jobName job name
     * @return job instance
     */
    public JobInstance getJobInstance(final String jobName) {
        return jobInstanceMap.get(jobName);
    }
    
    /**
     * Judge job is running or not.
     * 
     * @param jobName job name
     * @return job is running or not
     */
    public boolean isJobRunning(final String jobName) {
        return jobRunningMap.getOrDefault(jobName, false);
    }
    
    /**
     * Set job running status.
     * 
     * @param jobName job name
     * @param isRunning job running status
     */
    public void setJobRunning(final String jobName, final boolean isRunning) {
        jobRunningMap.put(jobName, isRunning);
    }
    
    /**
     * Get sharding total count which running on current job server.
     *
     * @param jobName job name
     * @return sharding total count which running on current job server
     */
    public int getCurrentShardingTotalCount(final String jobName) {
        return currentShardingTotalCountMap.getOrDefault(jobName, 0);
    }
    
    /**
     * Set sharding total count which running on current job server.
     *
     * @param jobName job name
     * @param currentShardingTotalCount sharding total count which running on current job server
     */
    public void setCurrentShardingTotalCount(final String jobName, final int currentShardingTotalCount) {
        currentShardingTotalCountMap.put(jobName, currentShardingTotalCount);
    }
    
    /**
     * Get label of the job which running on current job server.
     *
     * @param jobName job name
     * @return label of the job, which is empty if the job has no label
     */
    public String getCurrentLabel(final String jobName) {
        return currentLabelMap.getOrDefault(jobName, "");
    }
    
    /**
     * Set label of the job which running on current job server.
     *
     * @param jobName job name
     * @param currentLabel label of the job, which is empty or null if the job has no label
     */
    public void setCurrentLabel(final String jobName, final String currentLabel) {
        currentLabelMap.put(jobName, null == currentLabel ? "" : currentLabel);
    }
    
    /**
     * Mark registry center connection of the job as unavailable.
     *
     * @param jobName job name
     */
    public void markRegistryCenterUnavailable(final String jobName) {
        regCenterConnectionStateMap.computeIfAbsent(jobName, key -> new RegistryCenterConnectionState()).change(false);
    }
    
    /**
     * Mark registry center session of the job as lost, which also marks its connection as unavailable.
     *
     * @param jobName job name
     */
    public void markRegistryCenterSessionLost(final String jobName) {
        regCenterConnectionStateMap.computeIfAbsent(jobName, key -> new RegistryCenterConnectionState()).loseSession();
    }
    
    /**
     * Mark registry center connection of the job as reconnected, and begin restoring the job.
     *
     * <p>The connection is available from now on, while a run which waits for the reconnection goes on only once every restoration which has begun is ended.</p>
     *
     * @param jobName job name
     * @return ends the restoration, which running it again does not do twice
     */
    public Runnable beginRegistryCenterRestoration(final String jobName) {
        return regCenterConnectionStateMap.computeIfAbsent(jobName, key -> new RegistryCenterConnectionState()).beginRestoration();
    }
    
    /**
     * Get the registry center which the connection state listener of the job is registered in.
     *
     * @param jobName job name
     * @return registry center, or null if the connection state listener of the job is not registered
     */
    public CoordinatorRegistryCenter getConnectionStateListenerRegistryCenter(final String jobName) {
        return connectionStateListenerRegistryCenters.get(jobName);
    }
    
    /**
     * Mark the connection state listener of the job as registered in the registry center.
     *
     * @param jobName job name
     * @param regCenter registry center
     */
    public void markConnectionStateListenerRegistered(final String jobName, final CoordinatorRegistryCenter regCenter) {
        connectionStateListenerRegistryCenters.put(jobName, regCenter);
    }
    
    /**
     * Mark the connection state listener of the job as removed from the registry center.
     *
     * @param jobName job name
     */
    public void unmarkConnectionStateListenerRegistered(final String jobName) {
        connectionStateListenerRegistryCenters.remove(jobName);
    }
    
    /**
     * Forget the registry center connection state of the job, when the job moves to another registry center.
     *
     * @param jobName job name
     * @return puts the cleared state back
     */
    public Runnable clearRegistryCenterConnectionState(final String jobName) {
        RegistryCenterConnectionState cleared = regCenterConnectionStateMap.remove(jobName);
        return () -> {
            if (null != cleared) {
                regCenterConnectionStateMap.put(jobName, cleared);
            }
        };
    }
    
    /**
     * Get the state of the restorations of the job after reconnections, which is kept while the job is registered.
     *
     * @param jobName job name
     * @return state of the restorations
     */
    public ReconnectionRestorations getReconnectionRestorations(final String jobName) {
        return reconnectionRestorationsMap.getUnchecked(jobName);
    }
    
    /**
     * Find version of the available registry center connection of the job.
     *
     * <p>The version changes every time the registry center connection of the job becomes unavailable or is re-established,
     * so finding the same version twice means the connection stayed available in between.</p>
     *
     * @param jobName job name
     * @return version of the available registry center connection, or empty if the registry center connection is unavailable
     */
    public OptionalLong findAvailableRegistryCenterConnectionVersion(final String jobName) {
        RegistryCenterConnectionState state = regCenterConnectionStateMap.get(jobName);
        return null == state ? OptionalLong.of(0L) : state.findAvailableVersion();
    }
    
    /**
     * Find version of the registry center session of the job, while its connection is available.
     *
     * <p>The version changes only when the session of the registry center is lost, so finding the same version twice means the ephemeral nodes of the job
     * instance have been there in between, even if the connection has been interrupted.</p>
     *
     * @param jobName job name
     * @return version of the registry center session, or empty if the registry center connection is unavailable
     */
    public OptionalLong findAvailableRegistryCenterSessionVersion(final String jobName) {
        RegistryCenterConnectionState state = regCenterConnectionStateMap.get(jobName);
        return null == state ? OptionalLong.of(0L) : state.findAvailableSessionVersion();
    }
    
    /**
     * Judge whether a run of the job is to wait for a reconnection: the registry center connection is interrupted, or the job is still being restored after a
     * reconnection, while the session of the version is not lost.
     *
     * @param jobName job name
     * @param sessionVersion version of the registry center session
     * @return whether a run is to wait, and the session may still be kept
     */
    public boolean isAwaitingRegistryCenterReconnection(final String jobName, final long sessionVersion) {
        RegistryCenterConnectionState state = regCenterConnectionStateMap.get(jobName);
        return null != state && state.isAwaitingReconnection(sessionVersion);
    }
    
    /**
     * Judge whether a restoration of the job which has begun is not ended yet.
     *
     * @param jobName job name
     * @return whether the job is being restored
     */
    public boolean isRegistryCenterRestoring(final String jobName) {
        RegistryCenterConnectionState state = regCenterConnectionStateMap.get(jobName);
        return null != state && state.isRestoring();
    }
    
    /**
     * Shutdown job schedule.
     * 
     * @param jobName job name
     */
    public void shutdown(final String jobName) {
        shutdown(jobName, null);
    }
    
    /**
     * Shutdown job schedule if the job schedule controller is still the current one of the job.
     * 
     * @param jobName job name
     * @param expectedJobScheduleController job schedule controller expected to be the current one, null to shut down the job regardless
     */
    public void shutdown(final String jobName, final JobScheduleController expectedJobScheduleController) {
        shutdown(jobName, expectedJobScheduleController, null);
    }
    
    /**
     * Shutdown job schedule if the job schedule controller is still the current one of the job.
     * 
     * <p>A new scheduler of the same job may be created while the old one is shutting down.
     * Its registration must be kept, so the old scheduler does not shut down the new scheduler or remove its data.</p>
     * 
     * @param jobName job name
     * @param expectedJobScheduleController job schedule controller expected to be the current one, null to shut down the job regardless
     * @param beforeShutdown task to run before unregistering the job schedule controller, null if none
     */
    public void shutdown(final String jobName, final JobScheduleController expectedJobScheduleController, final Runnable beforeShutdown) {
        shutdown(jobName, expectedJobScheduleController, beforeShutdown, true);
    }
    
    /**
     * Shutdown job schedule, see {@link #shutdown(String, JobScheduleController, Runnable)}.
     *
     * @param jobName job name
     * @param expectedJobScheduleController job schedule controller expected to be the current one, null to shut down the job regardless
     * @param beforeShutdown task to run before unregistering the job schedule controller, null if none
     * @param shutdownController whether to shut the job schedule controller down here, false if the caller has shut it down already, outside the job lock,
     *     as the controller lock must not be taken while the job lock is held
     */
    void shutdown(final String jobName, final JobScheduleController expectedJobScheduleController, final Runnable beforeShutdown, final boolean shutdownController) {
        JobScheduleController jobScheduleController;
        CoordinatorRegistryCenter regCenter;
        // The task before the shutdown removes the nodes of the scheduler, which must not be written again after that.
        JobScheduleController stopped = null == expectedJobScheduleController ? schedulerMap.get(jobName) : expectedJobScheduleController;
        if (null != stopped && schedulerMap.get(jobName) == stopped) {
            stopped.stopReassertingRegistration();
        }
        try (JobLock ignored = acquireJobLock(jobName)) {
            if (null != expectedJobScheduleController && schedulerMap.get(jobName) != expectedJobScheduleController) {
                return;
            }
            if (null != beforeShutdown) {
                beforeShutdown.run();
            }
            // The task can create a new scheduler of the job, which must keep its controller and its registry center.
            if (null != expectedJobScheduleController && schedulerMap.get(jobName) != expectedJobScheduleController) {
                return;
            }
            jobScheduleController = schedulerMap.remove(jobName);
            regCenter = regCenterMap.remove(jobName);
        }
        // The controller is shut down without the job lock. Its shutdown waits for the Quartz shutdown plugins, which take the job lock, and the
        // controller lock is always taken before the job lock, so holding the job lock here could deadlock with them.
        if (shutdownController && null != jobScheduleController) {
            jobScheduleController.shutdown();
        }
        try (JobLock ignored = acquireJobLock(jobName)) {
            // A new scheduler of the job registered meanwhile keeps the cache data and the registrations, which it uses.
            if (schedulerMap.containsKey(jobName)) {
                return;
            }
            if (null != regCenter) {
                regCenter.evictCacheData("/" + jobName);
            }
            // Evicting the cache can notify listeners and create a new scheduler of the job.
            if (schedulerMap.containsKey(jobName)) {
                return;
            }
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor(jobName);
            jobInstanceMap.remove(jobName);
            jobRunningMap.remove(jobName);
            currentShardingTotalCountMap.remove(jobName);
            currentLabelMap.remove(jobName);
            regCenterConnectionStateMap.remove(jobName);
            connectionStateListenerRegistryCenters.remove(jobName);
            reconnectionRestorationsMap.invalidate(jobName);
        }
    }
    
    /**
     * Judge job is shutdown or not.
     *
     * @param jobName job name
     * @return job is shutdown or not
     */
    public boolean isShutdown(final String jobName) {
        return !schedulerMap.containsKey(jobName) || !jobInstanceMap.containsKey(jobName);
    }
    
    /**
     * Registry state of a job which a scheduler of the job writes when it registers its start up info.
     */
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    static final class StartUpState {
        
        private final CoordinatorRegistryCenter regCenter;
        
        private final JobInstance jobInstance;
        
        private final Integer currentShardingTotalCount;
        
        private final String currentLabel;
        
        static StartUpState empty() {
            return new StartUpState(null, null, null, null);
        }
    }
    
    /**
     * Lock which serializes the lifecycle operations of a job.
     */
    public static final class JobLock implements AutoCloseable {
        
        private final String jobName;
        
        private final ReentrantLock lock = new ReentrantLock();
        
        private final Deque<Runnable> deferredDeliveries = new ArrayDeque<>();
        
        private int references;
        
        private JobLock(final String jobName) {
            this.jobName = jobName;
        }
        
        // The check and the deferral are atomic with the taking of the deliveries, so a delivery is either deferred to the holder which releases the lock, or
        // run by the caller because the lock is free.
        private synchronized boolean deferDelivery(final Runnable delivery) {
            if (!lock.isLocked()) {
                return false;
            }
            deferredDeliveries.add(delivery);
            return true;
        }
        
        private synchronized List<Runnable> takeDeferredDeliveries() {
            if (lock.isLocked()) {
                return Collections.emptyList();
            }
            List<Runnable> result = new ArrayList<>(deferredDeliveries);
            deferredDeliveries.clear();
            return result;
        }
        
        @Override
        public void close() {
            JobRegistry.getInstance().releaseJobLock(jobName, this);
        }
    }
    
    private static final class RegistryCenterConnectionState {
        
        private long version;
        
        private boolean available = true;
        
        private long sessionVersion;
        
        private int restorations;
        
        synchronized boolean isAwaitingReconnection(final long expectedSessionVersion) {
            return (!available || 0 < restorations) && expectedSessionVersion == sessionVersion;
        }
        
        synchronized boolean isRestoring() {
            return 0 < restorations;
        }
        
        synchronized Runnable beginRestoration() {
            change(true);
            restorations++;
            AtomicBoolean ended = new AtomicBoolean();
            return () -> {
                if (ended.compareAndSet(false, true)) {
                    endRestoration();
                }
            };
        }
        
        private synchronized void endRestoration() {
            restorations--;
        }
        
        synchronized void loseSession() {
            sessionVersion++;
            change(false);
        }
        
        synchronized OptionalLong findAvailableSessionVersion() {
            return available ? OptionalLong.of(sessionVersion) : OptionalLong.empty();
        }
        
        synchronized void change(final boolean available) {
            version++;
            this.available = available;
        }
        
        synchronized OptionalLong findAvailableVersion() {
            return available ? OptionalLong.of(version) : OptionalLong.empty();
        }
    }
}
