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
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ListenerNotifierManager;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Job registry.
 */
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
            schedulerMap.put(jobName, jobScheduleController);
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
     * Mark registry center connection of the job as reconnected.
     *
     * @param jobName job name
     */
    public void markRegistryCenterReconnected(final String jobName) {
        regCenterConnectionStateMap.computeIfAbsent(jobName, key -> new RegistryCenterConnectionState()).change(true);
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
        Optional.ofNullable(schedulerMap.remove(jobName)).ifPresent(JobScheduleController::shutdown);
        Optional.ofNullable(regCenterMap.remove(jobName)).ifPresent(regCenter -> regCenter.evictCacheData("/" + jobName));
        ListenerNotifierManager.getInstance().removeJobNotifyExecutor(jobName);
        jobInstanceMap.remove(jobName);
        jobRunningMap.remove(jobName);
        currentShardingTotalCountMap.remove(jobName);
        currentLabelMap.remove(jobName);
        regCenterConnectionStateMap.remove(jobName);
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
