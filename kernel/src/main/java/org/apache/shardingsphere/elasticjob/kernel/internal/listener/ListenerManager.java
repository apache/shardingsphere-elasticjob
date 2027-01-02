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
import org.apache.shardingsphere.elasticjob.infra.exception.ElasticJobPreconditions;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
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
@Slf4j
public final class ListenerManager {
    
    private final String jobName;
    
    private final CoordinatorRegistryCenter regCenter;
    
    private final Supplier<JobScheduleController> currentController;
    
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
        this.regCenter = regCenter;
        this.currentController = currentController;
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
    // reads the state of the job from the job registry, not from the scheduler which registered it. Keeping it registered also keeps what the registry center knows
    // of an interrupted connection, such as when the session is to be reported lost. A listener which is registered in another registry center is left there, until
    // the scheduler has started, see moveConnectionStateListener().
    private void startConnectionStateListener() {
        if (null == JobRegistry.getInstance().getConnectionStateListenerRegistryCenter(jobName)) {
            addConnectionStateListener();
        }
    }
    
    /**
     * Move the connection state listener of the job to the registry center of this scheduler, if it is registered in another one, and remove the data listeners
     * which are left in that one.
     *
     * <p>It is done only once the scheduler has started, as the scheduler which it replaces is restored if it fails to, and that one needs the listener and the
     * connection state of its own registry center.</p>
     */
    public void moveConnectionStateListener() {
        CoordinatorRegistryCenter registeredIn = JobRegistry.getInstance().getConnectionStateListenerRegistryCenter(jobName);
        if (null == registeredIn || registeredIn == regCenter) {
            return;
        }
        // The listener which is registered so far is removed only once the other one is added, so that it stays when the other one cannot be added.
        regCenterConnectionStateListener.replaceRegisteredListener(this::addConnectionStateListener);
        removeFromUnusedRegistryCenter(() -> registeredIn.removeConnStateListener("/" + jobName), "connection state listener");
        // The replaced scheduler leaves its data listeners to the one which replaces it, which takes them over in its own registry center only.
        removeFromUnusedRegistryCenter(() -> registeredIn.removeDataListeners("/" + jobName), "data listeners");
    }
    
    private void removeFromUnusedRegistryCenter(final Runnable removal, final String description) {
        try {
            removal.run();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to remove the {} of job '{}' from the registry center which it does not use any more.", description, jobName, ex);
        }
    }
    
    /**
     * Drop what the connection state listeners of the job still report, once they have been removed from the registry center.
     */
    public void retireConnectionStateListeners() {
        regCenterConnectionStateListener.retireListeners();
    }
    
    /**
     * Deliver the connection states which the registered listener reported while another one was about to take its place, and failed to.
     */
    public void deliverMissedConnectionStates() {
        regCenterConnectionStateListener.deliverMissedStates();
    }
    
    private void addConnectionStateListener() {
        regCenterConnectionStateListener.joinCurrentGeneration();
        jobNodeStorage.addConnectionStateListener(regCenterConnectionStateListener);
        JobRegistry.getInstance().markConnectionStateListenerRegistered(jobName, regCenter);
    }
    
    private void startListener(final Runnable listenerStarter) {
        ElasticJobPreconditions.checkState(isCurrentScheduler.getAsBoolean(),
                () -> new JobSystemException("The listeners of job are not started, as another scheduler of the job has replaced the one which starts them."));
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
        monitorExecutionListenerManager.replayChanges();
        shutdownListenerManager.replayChanges();
    }
    
    /**
     * Pause or resume a scheduler of the job which is restored, as the connection state may have changed while another scheduler was registered.
     *
     * @param jobScheduleController job schedule controller of the restored scheduler
     */
    public void alignWithConnectionState(final JobScheduleController jobScheduleController) {
        regCenterConnectionStateListener.alignWithConnectionState(jobScheduleController);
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
        regCenterConnectionStateListener.stopRestoration(currentController.get());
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
