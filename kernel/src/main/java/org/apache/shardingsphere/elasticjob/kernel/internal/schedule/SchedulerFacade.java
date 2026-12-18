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

import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

/**
 * Scheduler facade.
 */
public final class SchedulerFacade {
    
    private final String jobName;
    
    private final LeaderService leaderService;
    
    private final ShardingService shardingService;
    
    private final ExecutionService executionService;
    
    public SchedulerFacade(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        leaderService = new LeaderService(regCenter, jobName);
        shardingService = new ShardingService(regCenter, jobName);
        executionService = new ExecutionService(regCenter, jobName);
    }
    
    /**
     * Create job trigger listener.
     *
     * @return job trigger listener
     */
    public JobTriggerListener newJobTriggerListener() {
        return new JobTriggerListener(executionService, shardingService);
    }
    
    /**
     * Set finished flag of this instance, which has executed the last fire of the CRON expression.
     *
     * @param cron CRON expression
     */
    public void setFinishedFlag(final String cron) {
        shardingService.setFinishedFlag(cron);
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
        JobRegistry.getInstance().shutdown(jobName, jobScheduleController, () -> {
            if (leaderService.isLeader()) {
                leaderService.removeLeader();
            }
        });
    }
}
