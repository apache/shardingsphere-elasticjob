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

import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.RescheduleListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.dependency.DependencyListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.ElectionListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.guarantee.GuaranteeListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.ShutdownListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.MonitorExecutionListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.kernel.internal.trigger.TriggerListenerManager;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Collection;

/**
 * Listener manager facade.
 */
public final class ListenerManager {
    
    private final JobNodeStorage jobNodeStorage;
    
    private final ElectionListenerManager electionListenerManager;
    
    private final ShardingListenerManager shardingListenerManager;
    
    private final FailoverListenerManager failoverListenerManager;
    
    private final MonitorExecutionListenerManager monitorExecutionListenerManager;
    
    private final ShutdownListenerManager shutdownListenerManager;
    
    private final TriggerListenerManager triggerListenerManager;
    
    private final DependencyListenerManager dependencyListenerManager;
    
    private final RescheduleListenerManager rescheduleListenerManager;
    
    private final GuaranteeListenerManager guaranteeListenerManager;
    
    private final RegistryCenterConnectionStateListener regCenterConnectionStateListener;
    
    public ListenerManager(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners) {
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(jobName);
        electionListenerManager = new ElectionListenerManager(regCenter, jobName);
        shardingListenerManager = new ShardingListenerManager(regCenter, jobName);
        failoverListenerManager = new FailoverListenerManager(regCenter, jobName);
        monitorExecutionListenerManager = new MonitorExecutionListenerManager(regCenter, jobName);
        shutdownListenerManager = new ShutdownListenerManager(regCenter, jobName);
        triggerListenerManager = new TriggerListenerManager(regCenter, jobName);
        dependencyListenerManager = new DependencyListenerManager(regCenter, jobName);
        rescheduleListenerManager = new RescheduleListenerManager(regCenter, jobName);
        guaranteeListenerManager = new GuaranteeListenerManager(regCenter, jobName, elasticJobListeners);
        regCenterConnectionStateListener = new RegistryCenterConnectionStateListener(regCenter, jobName);
    }
    
    /**
     * Start all listeners.
     */
    public void startAllListeners() {
        electionListenerManager.start();
        shardingListenerManager.start();
        failoverListenerManager.start();
        monitorExecutionListenerManager.start();
        shutdownListenerManager.start();
        triggerListenerManager.start();
        dependencyListenerManager.start();
        rescheduleListenerManager.start();
        guaranteeListenerManager.start();
        jobNodeStorage.addConnectionStateListener(regCenterConnectionStateListener);
    }
    
    /**
     * Check the ready sharding items of the job, and trigger it if any is ready.
     */
    public void checkReadyShardingItems() {
        dependencyListenerManager.checkReadyShardingItems();
    }
    
    /**
     * Stop restoring the job after reconnections, and wait for the restoration which is running, when the job is shut down.
     */
    public void stopRestoration() {
        regCenterConnectionStateListener.stopRestoration();
    }
    
    /**
     * Judge whether the job is still being restored after a reconnection.
     *
     * @return whether a restoration is running, or waits for its turn, on a thread other than the calling one
     */
    public boolean isRestoring() {
        return regCenterConnectionStateListener.isRestoring();
    }
    
    /**
     * Tell that the shutdown of the job is finished, so that a restoration which it did not wait for can remove what it has written since.
     */
    public void shutdownFinished() {
        regCenterConnectionStateListener.shutdownFinished();
    }
    
    /**
     * Stop the listeners which keep a schedule, when the job is torn down.
     */
    public void stopDependencyListeners() {
        dependencyListenerManager.stop();
    }
}
