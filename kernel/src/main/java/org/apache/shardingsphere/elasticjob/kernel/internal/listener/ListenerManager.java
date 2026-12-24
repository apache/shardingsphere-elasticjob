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

import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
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
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.trigger.TriggerListenerManager;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Collection;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Listener manager facade.
 */
public final class ListenerManager {
    
    private final String jobName;
    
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
    
    private final BooleanSupplier isCurrentScheduler;
    
    private volatile Runnable staleListenerHandler = () -> {
    };
    
    public ListenerManager(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners) {
        this(regCenter, jobName, elasticJobListeners, () -> true, () -> null);
    }
    
    public ListenerManager(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners,
                           final BooleanSupplier isCurrentScheduler) {
        this(regCenter, jobName, elasticJobListeners, isCurrentScheduler, () -> null);
    }
    
    public ListenerManager(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners,
                           final BooleanSupplier isCurrentScheduler, final Supplier<JobScheduleController> currentController) {
        this.jobName = jobName;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(jobName);
        electionListenerManager = new ElectionListenerManager(regCenter, jobName);
        shardingListenerManager = new ShardingListenerManager(regCenter, jobName);
        failoverListenerManager = new FailoverListenerManager(regCenter, jobName);
        monitorExecutionListenerManager = new MonitorExecutionListenerManager(regCenter, jobName);
        shutdownListenerManager = new ShutdownListenerManager(regCenter, jobName, currentController);
        triggerListenerManager = new TriggerListenerManager(regCenter, jobName);
        dependencyListenerManager = new DependencyListenerManager(regCenter, jobName);
        rescheduleListenerManager = new RescheduleListenerManager(regCenter, jobName);
        guaranteeListenerManager = new GuaranteeListenerManager(regCenter, jobName, elasticJobListeners);
        regCenterConnectionStateListener = new RegistryCenterConnectionStateListener(regCenter, jobName);
        this.isCurrentScheduler = isCurrentScheduler;
    }
    
    /**
     * Replace the data listeners of the job, so that only the data listeners of the current scheduler of the job are registered.
     *
     * <p>The connection state listener is not removed, as it stays registered while the job is shared by schedulers, so a connection change in between reaches it.</p>
     */
    public void takeOverListeners() {
        jobNodeStorage.removeDataListeners();
    }
    
    /**
     * Start all listeners.
     *
     * <p>Each listener is started only while the scheduler is the current one of the job. A newer scheduler of the job which is registered in between owns the
     * listeners, so the scheduler stops registering its own, rather than registering them next to the ones of the newer scheduler.</p>
     *
     * @throws JobSystemException if the scheduler is no longer the current one of the job
     */
    public void startAllListeners() {
        startListener(electionListenerManager::start);
        startListener(shardingListenerManager::start);
        startListener(failoverListenerManager::start);
        startListener(monitorExecutionListenerManager::start);
        startListener(shutdownListenerManager::start);
        startListener(triggerListenerManager::start);
        startListener(dependencyListenerManager::start);
        startListener(rescheduleListenerManager::start);
        startListener(guaranteeListenerManager::start);
        startListener(this::startConnectionStateListener);
    }
    
    // The connection state listener is registered once for the job, and it is not registered again by a scheduler which replaces another one, as the registered one
    // reads the state of the job from the job registry, not from the scheduler which registered it.
    private void startConnectionStateListener() {
        if (!JobRegistry.getInstance().isConnectionStateListenerRegistered(jobName)) {
            jobNodeStorage.addConnectionStateListener(regCenterConnectionStateListener);
            JobRegistry.getInstance().markConnectionStateListenerRegistered(jobName);
        }
    }
    
    private void startListener(final Runnable listenerStarter) {
        if (!isCurrentScheduler.getAsBoolean()) {
            throw new JobSystemException("The listeners of job are not started, as another scheduler of the job has replaced the one which starts them.");
        }
        listenerStarter.run();
        // A newer scheduler may have taken the listeners over while the listener was registered, for example from a callback of the registry center. The listener
        // which was registered after the takeover is then left next to the listeners of the newer scheduler, so the stale handler removes them again.
        if (!isCurrentScheduler.getAsBoolean()) {
            staleListenerHandler.run();
            throw new JobSystemException("The listeners of job are not started, as another scheduler of the job has replaced the one which starts them.");
        }
    }
    
    /**
     * Set the handler of a listener which is registered after another scheduler of the job has replaced this one.
     *
     * @param staleListenerHandler handler which removes the listener registered too late
     */
    public void setStaleListenerHandler(final Runnable staleListenerHandler) {
        this.staleListenerHandler = staleListenerHandler;
    }
    
    /**
     * Deliver the changes of the registry center which the listeners may have missed while they were removed.
     */
    public void replayChanges() {
        electionListenerManager.replayChanges();
        shardingListenerManager.replayChanges();
        failoverListenerManager.replayChanges();
        rescheduleListenerManager.replayChanges();
        triggerListenerManager.replayChanges();
        dependencyListenerManager.replayChanges();
    }
    
    /**
     * Deliver a reconnection of the registry center to the connection state listener, as the reconnection may have happened while the listener was removed.
     *
     * @param regCenter registry center
     */
    public void replayRegistryCenterReconnected(final CoordinatorRegistryCenter regCenter) {
        regCenterConnectionStateListener.onStateChanged(regCenter, ConnectionStateChangedEventListener.State.RECONNECTED);
    }
    
    /**
     * Check the ready sharding items of the job, and trigger it if any is ready.
     */
    public void checkReadyShardingItems() {
        dependencyListenerManager.checkReadyShardingItems();
    }
    
    /**
     * Stop the listeners which keep a schedule, when the job is torn down.
     */
    public void stopDependencyListeners() {
        dependencyListenerManager.stop();
    }
}
