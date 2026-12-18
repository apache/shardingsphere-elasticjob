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

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ListenerNotifierManager;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;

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
    
    private final Map<String, RegistryCenterConnectionState> regCenterConnectionStateMap = new ConcurrentHashMap<>();
    
    private final Map<String, Object> shutdownLocks = new ConcurrentHashMap<>();
    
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
    public synchronized void registerRegistryCenter(final String jobName, final CoordinatorRegistryCenter regCenter) {
        regCenterMap.put(jobName, regCenter);
        regCenter.addCacheData("/" + jobName);
    }
    
    /**
     * Register job.
     * 
     * @param jobName job name
     * @param jobScheduleController job schedule controller
     */
    public synchronized void registerJob(final String jobName, final JobScheduleController jobScheduleController) {
        schedulerMap.put(jobName, jobScheduleController);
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
    public synchronized void addJobInstance(final String jobName, final JobInstance jobInstance) {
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
    public synchronized void setJobRunning(final String jobName, final boolean isRunning) {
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
    public synchronized void setCurrentShardingTotalCount(final String jobName, final int currentShardingTotalCount) {
        currentShardingTotalCountMap.put(jobName, currentShardingTotalCount);
    }
    
    /**
     * Mark registry center connection of the job as unavailable.
     *
     * @param jobName job name
     */
    public synchronized void markRegistryCenterUnavailable(final String jobName) {
        regCenterConnectionStateMap.computeIfAbsent(jobName, key -> new RegistryCenterConnectionState()).change(false);
    }
    
    /**
     * Mark registry center connection of the job as reconnected.
     *
     * @param jobName job name
     */
    public synchronized void markRegistryCenterReconnected(final String jobName) {
        regCenterConnectionStateMap.computeIfAbsent(jobName, key -> new RegistryCenterConnectionState()).change(true);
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
        // The lock is per job, so that the registry center calls of one job do not block the shutdown of the other jobs.
        Object lock = shutdownLocks.computeIfAbsent(jobName, key -> new Object());
        JobScheduleController jobScheduleController;
        CoordinatorRegistryCenter regCenter;
        synchronized (lock) {
            if (null != expectedJobScheduleController && schedulerMap.get(jobName) != expectedJobScheduleController) {
                return;
            }
            if (null != beforeShutdown) {
                beforeShutdown.run();
            }
            jobScheduleController = schedulerMap.remove(jobName);
            regCenter = regCenterMap.remove(jobName);
        }
        try {
            if (null != jobScheduleController) {
                jobScheduleController.shutdown();
            }
        } finally {
            synchronized (lock) {
                // A new scheduler of the job registered meanwhile keeps the cache data and the registrations, which it uses.
                if (!schedulerMap.containsKey(jobName)) {
                    if (null != regCenter) {
                        regCenter.evictCacheData("/" + jobName);
                    }
                    // Evicting the cache can notify listeners and create a new scheduler of the job.
                    if (!schedulerMap.containsKey(jobName)) {
                        ListenerNotifierManager.getInstance().removeJobNotifyExecutor(jobName);
                        jobInstanceMap.remove(jobName);
                        jobRunningMap.remove(jobName);
                        currentShardingTotalCountMap.remove(jobName);
                        regCenterConnectionStateMap.remove(jobName);
                    }
                }
            }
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
    
    private static final class RegistryCenterConnectionState {
        
        private long version;
        
        private boolean available = true;
        
        synchronized void change(final boolean available) {
            version++;
            this.available = available;
        }
        
        synchronized OptionalLong findAvailableVersion() {
            return available ? OptionalLong.of(version) : OptionalLong.empty();
        }
    }
}
