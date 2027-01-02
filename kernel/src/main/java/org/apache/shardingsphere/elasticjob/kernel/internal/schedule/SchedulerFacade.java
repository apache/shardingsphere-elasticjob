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
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.quartz.Trigger;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Scheduler facade.
 */
@Slf4j
public final class SchedulerFacade {
    
    private final String jobName;
    
    private final LeaderService leaderService;
    
    private final ShardingService shardingService;
    
    private final ExecutionService executionService;
    
    private final InstanceService instanceService;
    
    private final BooleanSupplier isCurrentScheduler;
    
    public SchedulerFacade(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this(regCenter, jobName, () -> true);
    }
    
    /**
     * Create scheduler facade.
     *
     * @param regCenter registry center
     * @param jobName job name
     * @param isCurrentScheduler tells whether the scheduler which uses this facade is still the current one of the job
     */
    public SchedulerFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final BooleanSupplier isCurrentScheduler) {
        this.jobName = jobName;
        leaderService = new LeaderService(regCenter, jobName);
        shardingService = new ShardingService(regCenter, jobName);
        executionService = new ExecutionService(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
        this.isCurrentScheduler = isCurrentScheduler;
    }
    
    /**
     * Create job trigger listener.
     *
     * @param isCurrentScheduler tells whether the scheduler of the listener is still the current one of the job
     * @return job trigger listener
     */
    public JobTriggerListener newJobTriggerListener(final BooleanSupplier isCurrentScheduler) {
        return newJobTriggerListener(isCurrentScheduler, trigger -> {
        }, () -> false);
    }
    
    /**
     * Create job trigger listener.
     *
     * @param isCurrentScheduler tells whether the scheduler of the listener is still the current one of the job
     * @param vetoedExecutionHandler handles the trigger of an execution which is vetoed because the scheduler is not the current one
     * @param isSchedulerBeingReplaced tells whether a newer scheduler of the job, which may still fail to start, is replacing the one of the listener
     * @return job trigger listener
     */
    public JobTriggerListener newJobTriggerListener(final BooleanSupplier isCurrentScheduler, final Consumer<Trigger> vetoedExecutionHandler,
                                                    final BooleanSupplier isSchedulerBeingReplaced) {
        return new JobTriggerListener(executionService, shardingService, isCurrentScheduler, vetoedExecutionHandler, isSchedulerBeingReplaced);
    }
    
    /**
     * Set finished flag of this instance, which has executed the last fire of the CRON expression.
     *
     * <p>The flag belongs to the instance, which the current scheduler of the job shares with the schedulers it replaces, so a replaced scheduler does not write it.</p>
     *
     * @param cron CRON expression
     */
    public void setFinishedFlag(final String cron) {
        if (isCurrentScheduler.getAsBoolean()) {
            shardingService.setFinishedFlag(cron);
        }
    }
    
    /**
     * Shutdown instance.
     */
    public void shutdownInstance() {
        shutdownInstance(null);
    }
    
    /**
     * Shutdown instance if the scheduler is still the current one of the job.
     * 
     * @param jobScheduleController job schedule controller of the scheduler being shut down, null to shut down the current scheduler
     */
    public void shutdownInstance(final JobScheduleController jobScheduleController) {
        shutdownInstance(jobScheduleController, true);
    }
    
    /**
     * Shutdown instance if the scheduler is still the current one of the job.
     * 
     * @param jobScheduleController job schedule controller of the scheduler being shut down
     * @param shutdownController whether to shut the job schedule controller down here, false if the caller has shut it down already
     */
    public void shutdownInstance(final JobScheduleController jobScheduleController, final boolean shutdownController) {
        // The leader and the instance are removed while the scheduler is still registered, under the job lock, the same as the shutdown plugin of the scheduler
        // does for a shutdown which goes through the Quartz scheduler first. The registry center may have become unavailable, the instance and the leader are
        // ephemeral then, and the shutdown must still release the job, so the failure is only logged.
        JobRegistry.getInstance().shutdown(jobName, jobScheduleController, this::removeLeaderAndInstance, shutdownController);
    }
    
    // Each removal is tried on its own, so that a failing one does not keep the other from running. A failure is only logged, as the job is released whatever happens.
    private void removeLeaderAndInstance() {
        JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
        if (null != jobScheduleController) {
            jobScheduleController.markLeaderReleased();
        }
        try {
            if (leaderService.isLeader()) {
                leaderService.removeLeader();
            }
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to remove the leader of job '{}' while shutting it down.", jobName, ex);
        }
        try {
            instanceService.removeInstance();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to remove the instance of job '{}' while shutting it down.", jobName, ex);
        }
    }
}
