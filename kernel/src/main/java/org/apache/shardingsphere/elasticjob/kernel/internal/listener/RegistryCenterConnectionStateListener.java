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
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;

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
    
    private final ExecutionService executionService;
    
    public RegistryCenterConnectionStateListener(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        configService = new ConfigurationService(regCenter, jobName);
        serverService = new ServerService(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
        shardingService = new ShardingService(regCenter, jobName);
        executionService = new ExecutionService(regCenter, jobName);
    }
    
    @Override
    public void onStateChanged(final CoordinatorRegistryCenter registryCenter, final State newState) {
        if (JobRegistry.getInstance().isShutdown(jobName)) {
            return;
        }
        if (State.UNAVAILABLE == newState) {
            JobRegistry.getInstance().markRegistryCenterUnavailable(jobName);
        } else if (State.RECONNECTED == newState) {
            JobRegistry.getInstance().markRegistryCenterReconnected(jobName);
        } else {
            return;
        }
        // The state is recorded at once, even while the job lock is held, and the effects are delivered outside the job lock, so the callback does not wait for it.
        JobRegistry.getInstance().deliverWhenJobLockReleased(jobName, () -> deliver(newState));
    }
    
    private void deliver(final State newState) {
        JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
        if (JobRegistry.getInstance().isShutdown(jobName) || null == jobScheduleController) {
            return;
        }
        if (State.UNAVAILABLE == newState) {
            jobScheduleController.pauseJob();
        } else {
            persistInstanceOnline();
            restoreServerNode();
            clearRunningInfoOfIdleJob();
            jobScheduleController.resumeJob();
        }
    }
    
    // The job is checked and the instance is persisted under the job lock, which a rollback of a failed scheduler holds while it removes the instance. So the instance
    // is not persisted after such a rollback has removed it, and is not left behind for a job which has been shut down.
    private void persistInstanceOnline() {
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobName)) {
            if (!JobRegistry.getInstance().isShutdown(jobName)) {
                instanceService.persistOnline();
            }
        }
    }
    
    // While the job is running on this instance, its running nodes belong to the sharding items it is executing, so they are kept. Otherwise the running nodes
    // of the local sharding items are cleared, but only those which still belong to this instance, as another instance may have taken an item over.
    private void clearRunningInfoOfIdleJob() {
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        if (null != jobInstance && !JobRegistry.getInstance().isJobRunning(jobName)) {
            executionService.removeRunningNodesOwnedBy(shardingService.getLocalShardingItems(), jobInstance.getJobInstanceId());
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
