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

package org.apache.shardingsphere.elasticjob.kernel.internal.election;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.BoundedWaitGuard;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.WaitTimeoutNotifier;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.BlockUtils;

/**
 * Leader service.
 */
@Slf4j
public final class LeaderService {
    
    private final String jobName;
    
    private final ServerService serverService;
    
    private final JobNodeStorage jobNodeStorage;
    
    private final ConfigurationService configService;
    
    public LeaderService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        serverService = new ServerService(regCenter, jobName);
        configService = new ConfigurationService(regCenter, jobName);
    }
    
    /**
     * Elect leader.
     */
    public void electLeader() {
        log.debug("Elect a new leader now.");
        jobNodeStorage.executeInLeaderUnlessShutDownWhileUnavailable(LeaderNode.LATCH, new LeaderElectionExecutionCallback());
        log.debug("Leader election completed.");
    }
    
    /**
     * Judge current server is leader or not.
     *
     * <p>
     * If leader is electing, this method will block until leader elected success.
     * </p>
     *
     * @return current server is leader or not
     */
    public boolean isLeaderUntilBlock() {
        JobConfiguration jobConfig = null;
        BoundedWaitGuard waitGuard = null;
        while (!jobNodeStorage.isShutDownWhileUnavailable() && !hasLeader() && serverService.hasAvailableServers()) {
            if (null == waitGuard) {
                try {
                    jobConfig = configService.load(true);
                } catch (final JobConfigurationException ex) {
                    return isLeader();
                }
                waitGuard = BoundedWaitGuard.start(jobConfig.getMaxWaitMillis());
            }
            if (waitGuard.shouldGiveUp()) {
                WaitTimeoutNotifier.notifyTimeout(jobName, jobConfig, waitGuard.isInterrupted() ? "leader election to complete (interrupted)" : "leader election to complete");
                return isLeader();
            }
            log.info("Leader is electing, waiting for {} ms", 100);
            BlockUtils.waitingShortTime();
            if (!JobRegistry.getInstance().isShutdown(jobName) && serverService.isAvailableServer(JobRegistry.getInstance().getJobInstance(jobName).getServerIp())) {
                electLeader();
            }
        }
        // Asked first, as reading an unreachable registry center takes long.
        return !jobNodeStorage.isShutDownWhileUnavailable() && isLeader();
    }
    
    /**
     * Judge current server is leader or not.
     *
     * @return current server is leader or not
     */
    public boolean isLeader() {
        return !JobRegistry.getInstance().isShutdown(jobName) && JobRegistry.getInstance().getJobInstance(jobName).getJobInstanceId().equals(jobNodeStorage.getJobNodeData(LeaderNode.INSTANCE));
    }
    
    /**
     * Judge has leader or not in current time.
     * 
     * @return has leader or not in current time
     */
    public boolean hasLeader() {
        return jobNodeStorage.isJobNodeExisted(LeaderNode.INSTANCE);
    }
    
    /**
     * Remove leader and trigger leader election.
     */
    public void removeLeader() {
        // Not looked for first, as a registry center which is unreachable may tell that the node does not exist, and then would not remember to remove it.
        jobNodeStorage.removeJobNode(LeaderNode.INSTANCE);
    }
    
    /**
     * Callback executed while holding the leader latch.
     *
     * <p>
     * The job instance is read before the leader check, and the callback returns without writing when it is absent,
     * because the instance is removed from the registry before this callback is torn down during shutdown.
     * </p>
     */
    @RequiredArgsConstructor
    class LeaderElectionExecutionCallback implements LeaderExecutionCallback {
        
        // Taken before the latch is waited for, as a shutdown removes the scheduler from the job registry before the job instance.
        private final JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
        
        @Override
        public void execute() {
            JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
            if (null == jobInstance || isLeaderReleased() || hasLeader()) {
                return;
            }
            jobNodeStorage.fillEphemeralJobNode(LeaderNode.INSTANCE, jobInstance.getJobInstanceId());
            // The shutdown may have looked for the leader before the node was written.
            if (isLeaderReleased()) {
                jobNodeStorage.removeJobNodeIfEquals(LeaderNode.INSTANCE, jobInstance.getJobInstanceId());
            }
        }
        
        private boolean isLeaderReleased() {
            return null != jobScheduleController && jobScheduleController.isLeaderReleased();
        }
    }
}
