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

package org.apache.shardingsphere.elasticjob.kernel.internal.setup;

import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.reconcile.ReconcileService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService.ServerStatusReplacement;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Collection;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Set up facade.
 */
@Slf4j
public final class SetUpFacade {
    
    private final LeaderService leaderService;
    
    private final ServerService serverService;
    
    private final InstanceService instanceService;
    
    private final ReconcileService reconcileService;
    
    private final ListenerManager listenerManager;
    
    /**
     * JobName.
     */
    private final String jobName;
    
    /**
     * Registry center.
     */
    private final CoordinatorRegistryCenter regCenter;
    
    private final BooleanSupplier isCurrentScheduler;
    
    public SetUpFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners) {
        this(regCenter, jobName, elasticJobListeners, () -> true, () -> null);
    }
    
    public SetUpFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners,
                       final BooleanSupplier isCurrentScheduler) {
        this(regCenter, jobName, elasticJobListeners, isCurrentScheduler, () -> null);
    }
    
    public SetUpFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners,
                       final BooleanSupplier isCurrentScheduler, final Supplier<JobScheduleController> currentController) {
        leaderService = new LeaderService(regCenter, jobName);
        serverService = new ServerService(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
        reconcileService = new ReconcileService(regCenter, jobName);
        listenerManager = new ListenerManager(regCenter, jobName, elasticJobListeners, isCurrentScheduler, currentController);
        listenerManager.setStaleListenerHandler(this::removeStaleListeners);
        this.jobName = jobName;
        this.regCenter = regCenter;
        this.isCurrentScheduler = isCurrentScheduler;
    }
    
    /**
     * Register start up info.
     * 
     * @param enabled enable job on startup
     */
    public void registerStartUpInfo(final boolean enabled) {
        ServerStatusReplacement serverStatusReplacement = null;
        boolean started = false;
        try {
            // The listeners of the job belong to the scheduler which is current now, so the listeners of an older scheduler are replaced.
            listenerManager.takeOverListeners();
            startListeners();
            // Each write is made only while this scheduler is the current one. A newer scheduler of the job which registered meanwhile owns the instance, the leader
            // and the server status, and once it has shut down, the job is no longer held by this scheduler, so it must not write them then.
            ensureCurrent();
            leaderService.electLeader();
            ensureCurrent();
            serverStatusReplacement = serverService.persistOnline(enabled);
            ensureCurrent();
            instanceService.persistOnline();
            ensureCurrent();
            instanceService.removeGracefulShutdownNode();
            ensureCurrent();
            // Other instances may have removed the server node as an offline one before the instance node was persisted
            serverService.persistOnlineIfAbsent(enabled);
            ensureCurrent();
            if (!reconcileService.isRunning()) {
                reconcileService.startAsync();
            }
            serverService.removeOfflineServers();
            // The last step, as a scheduler which fails to start must leave the connection state listener where the replaced one needs it.
            if (isCurrentScheduler.getAsBoolean()) {
                listenerManager.moveConnectionStateListener();
            }
            started = true;
        } finally {
            if (!started) {
                rollbackStartUp(serverStatusReplacement);
            }
        }
    }
    
    /**
     * Start the listeners of the job.
     */
    public void startListeners() {
        listenerManager.startAllListeners();
    }
    
    /**
     * Start the listeners of the job again, for the scheduler which was current before a newer one failed to start. The data listeners of the job are removed by
     * the path first, so that none of them is registered twice. The connection state listener is registered once for the job, so it is not removed.
     */
    public void restartListeners() {
        regCenter.removeDataListeners("/" + jobName);
        listenerManager.startAllListeners();
    }
    
    /**
     * Deliver the registry state to the listeners which have been started again, which may have missed the events of the registry center while they were removed.
     *
     * <p>The connection state listener stays registered, but it pauses and resumes the scheduler which is registered at the time, so the restored scheduler is paused
     * or resumed by the state which the job has recorded. The instance, the server status and the configuration are delivered as well.</p>
     */
    public void replayRegistryState() {
        JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
        if (null != jobScheduleController) {
            listenerManager.deliverMissedConnectionStates();
            listenerManager.alignWithConnectionState(jobScheduleController);
        }
        listenerManager.replayChanges();
    }
    
    /**
     * Write what this scheduler has registered again, after nodes which it uses may have been removed.
     *
     * @param writeInstanceNode whether the instance node may have been removed
     * @param removeGracefulShutdownNode whether a graceful shutdown node may have been written for this job instance, which is removed then
     */
    public void rewriteRegistration(final boolean writeInstanceNode, final boolean removeGracefulShutdownNode) {
        if (writeInstanceNode) {
            instanceService.persistOnline();
        }
        if (removeGracefulShutdownNode) {
            instanceService.removeGracefulShutdownNode();
        }
    }
    
    /**
     * Elect a leader if there is none, for a leader node which may have been removed although this scheduler uses it.
     */
    public void electLeaderIfAbsent() {
        if (!leaderService.hasLeader()) {
            leaderService.electLeader();
        }
    }
    
    // The listener which was registered after a newer scheduler took the listeners over is removed. The listeners of the job are removed by the path, so the
    // listeners of the scheduler which is registered now are started again, as they are removed as well. Nothing is left when no scheduler is registered.
    // This runs under the job lock of the caller, and a failure is only logged, as the caller reports the takeover. Each step is tried on its own, so that a failing
    // one does not keep the others from running.
    private void removeStaleListeners() {
        JobScheduleController registered = JobRegistry.getInstance().getJobScheduleController(jobName);
        if (null == registered) {
            logStaleListenersFailure(this::removeConnectionStateListener, "remove the connection state listener");
            logStaleListenersFailure(() -> regCenter.removeDataListeners("/" + jobName), "remove the data listeners");
        } else {
            logStaleListenersFailure(registered::startListeners, "start the listeners of the registered scheduler");
        }
    }
    
    private void logStaleListenersFailure(final Runnable step, final String description) {
        try {
            step.run();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to {} of job '{}' after another scheduler took the listeners over.", description, jobName, ex);
        }
    }
    
    private void ensureCurrent() {
        if (!isCurrentScheduler.getAsBoolean()) {
            throw new JobSystemException("Job '%s' is not started by this scheduler, which is replaced by a newer one.", jobName);
        }
    }
    
    /**
     * Remove the leader and the instance of this JVM, for a scheduler which fails to start while no other scheduler of the job is registered. Nothing else
     * removes them while the JVM is alive, and the others would keep this JVM as the leader.
     */
    public void removeInstanceAndLeader() {
        // The instance is registered before the nodes of the instance are written, so nothing has been written without it.
        if (null == JobRegistry.getInstance().getJobInstance(jobName)) {
            return;
        }
        // Each removal is tried on its own, so that a failing one does not keep the other from running. The instance which is left behind is still registered
        // while the JVM is alive, and the others would assign sharding items to it.
        rollbackStep(() -> {
            if (leaderService.isLeader()) {
                leaderService.removeLeader();
            }
        }, "remove the leader");
        rollbackStep(instanceService::removeInstance, "remove the instance");
    }
    
    // A scheduler which fails to start must not leave its listeners and its server status behind. The listeners of the job are shared by the schedulers of the job
    // in this JVM, and the scheduler which is registered again starts its own listeners again, so they are removed by the path. Each step is tried on its own,
    // so that a failing one does not keep the others from running. The status of the server node is restored, because an operator may have enabled or disabled
    // the server before, and it is only restored when this scheduler has written it.
    private void rollbackStartUp(final ServerStatusReplacement serverStatusReplacement) {
        // It is not shared with the other schedulers of the job, and nothing else stops it.
        if (reconcileService.isRunning()) {
            reconcileService.stopAsync();
        }
        // A newer scheduler of the job which is registered meanwhile owns the listeners and the server status of the job, so they are left alone. Once that one has
        // shut down, nothing is registered and nothing else owns them, so the failed scheduler removes them as usual.
        if (null != JobRegistry.getInstance().getJobScheduleController(jobName) && !isCurrentScheduler.getAsBoolean()) {
            return;
        }
        rollbackStep(() -> regCenter.removeDataListeners("/" + jobName), "remove the data listeners");
        if (null != serverStatusReplacement) {
            rollbackStep(() -> serverService.restoreServerStatus(serverStatusReplacement), "restore the status of the server");
        }
    }
    
    /**
     * Remove the connection state listener of the job, for a scheduler which fails to start while no other scheduler of the job is registered. Nothing else
     * removes it while the JVM is alive, and it is not registered again by a scheduler of the job which starts later, as it is still registered.
     */
    public void removeConnectionStateListenerOfUnusedJob() {
        try {
            removeConnectionStateListener();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to remove the connection state listener of job '{}' which failed to start.", jobName, ex);
        }
    }
    
    private void removeConnectionStateListener() {
        CoordinatorRegistryCenter registeredIn = JobRegistry.getInstance().getConnectionStateListenerRegistryCenter(jobName);
        (null == registeredIn ? regCenter : registeredIn).removeConnStateListener("/" + jobName);
        JobRegistry.getInstance().unmarkConnectionStateListenerRegistered(jobName);
        listenerManager.retireConnectionStateListeners();
    }
    
    private void rollbackStep(final Runnable step, final String description) {
        try {
            step.run();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            // The original failure is the one to report, so this one is only logged.
            log.warn("Failed to {} of job '{}' which failed to start.", description, jobName, ex);
        }
    }
    
    /**
     * Check the ready sharding items of the job, and trigger it if any is ready.
     */
    public void checkReadyShardingItems() {
        listenerManager.checkReadyShardingItems();
    }
    
    /**
     * Stop the periodic synchronization of the upstream jobs.
     */
    public void stopDependencyListeners() {
        listenerManager.stopDependencyListeners();
    }
    
    /**
     * Stop restoring the job after reconnections, and wait for the restoration which is running.
     */
    public void stopRestoration() {
        listenerManager.stopRestoration();
    }
    
    /**
     * Judge whether the job is still being restored after a reconnection.
     *
     * @return whether a restoration is running, or waits for its turn, on a thread other than the calling one
     */
    public boolean isRestoring() {
        return listenerManager.isRestoring();
    }
    
    /**
     * Tell that the shutdown of the job is finished, so that a restoration which it did not wait for can remove what it has written since.
     */
    public void shutdownFinished() {
        listenerManager.shutdownFinished();
    }
    
    /**
     * Tear down.
     */
    public void tearDown() {
        tearDown(true);
    }
    
    /**
     * Tear down.
     *
     * @param removeListeners whether the listeners of the job are removed; only the current scheduler of the job removes them, as they are shared by all schedulers of the job
     */
    public void tearDown(final boolean removeListeners) {
        // The dependency listeners of the scheduler are not shared with the other schedulers of the job, so they are stopped whether or not the scheduler is the current one.
        listenerManager.stopDependencyListeners();
        // The ownership is checked again before each removal, because the registry center can call back into the application and create a new scheduler of the job.
        if (removeListeners && isCurrentScheduler.getAsBoolean()) {
            removeConnectionStateListener();
            if (isCurrentScheduler.getAsBoolean()) {
                regCenter.removeDataListeners("/" + this.jobName);
            }
        }
        if (reconcileService.isRunning()) {
            reconcileService.stopAsync();
        }
    }
}
