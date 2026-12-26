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

package org.apache.shardingsphere.elasticjob.kernel.internal.listener;

import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;

import java.util.ArrayList;
import java.util.List;

/**
 * Registry center connection state listener.
 */
@Slf4j
public final class RegistryCenterConnectionStateListener implements ConnectionStateChangedEventListener {
    
    private final String jobName;
    
    private final ConfigurationService configService;
    
    private final ServerService serverService;
    
    private final InstanceService instanceService;
    
    private final ShardingService shardingService;
    
    private final FailoverService failoverService;
    
    private final ExecutionService executionService;
    
    public RegistryCenterConnectionStateListener(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        configService = new ConfigurationService(regCenter, jobName);
        serverService = new ServerService(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
        shardingService = new ShardingService(regCenter, jobName);
        failoverService = new FailoverService(regCenter, jobName);
        executionService = new ExecutionService(regCenter, jobName);
    }
    
    @Override
    public void onStateChanged(final CoordinatorRegistryCenter registryCenter, final State newState) {
        if (JobRegistry.getInstance().isShutdown(jobName)) {
            return;
        }
        // The job may be shut down after it is checked, and then it has no schedule controller any more.
        JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
        if (null == jobScheduleController) {
            return;
        }
        if (State.UNAVAILABLE == newState) {
            JobRegistry.getInstance().markRegistryCenterUnavailable(jobName);
            jobScheduleController.pauseJob();
        } else if (State.LOST == newState) {
            JobRegistry.getInstance().markRegistryCenterSessionLost(jobName);
            jobScheduleController.pauseJob();
            // The sharding items executing on this instance are interrupted, as others may take them over now that the registry center session is lost.
            jobScheduleController.interruptRunningItems();
        } else if (State.RECONNECTED == newState) {
            instanceService.persistOnline();
            restoreServerNode();
            try {
                clearRunningInfoOfIdleJob();
            } finally {
                // Marked after the running info is cleared, so that a run which waits for the reconnection writes its running nodes after that.
                JobRegistry.getInstance().markRegistryCenterReconnected(jobName);
                // The job is resumed even if the registry center fails the clearing, or the job would stay paused.
                jobScheduleController.resumeJob();
            }
        }
    }
    
    // While the job is running on this instance, its running nodes belong to the sharding items it is executing, so they are kept. Otherwise the running nodes
    // of the local sharding items are cleared, but only those which still belong to this instance, as another instance may have taken an item over.
    private void clearRunningInfoOfIdleJob() {
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        // The job instance is removed when the job is shut down concurrently, in which case there is nothing to clear.
        if (null != jobInstance && !JobRegistry.getInstance().isJobRunning(jobName)) {
            String jobInstanceId = jobInstance.getJobInstanceId();
            List<Integer> items = new ArrayList<>(shardingService.getLocalShardingItems());
            // A sharding item which is failing over to this instance is not assigned to it by sharding, but its running node may belong to this instance.
            items.addAll(failoverService.getFailoveringItems(jobInstanceId));
            executionService.removeRunningNodesOwnedBy(items, jobInstanceId);
        }
    }
    
    private void restoreServerNode() {
        try {
            serverService.persistOnlineIfAbsent(!configService.load(true).isDisabled());
        } catch (final JobConfigurationException ex) {
            log.warn("Elastic Job: job configuration of `{}` was not found, skip restoring server node.", jobName);
        }
    }
}
