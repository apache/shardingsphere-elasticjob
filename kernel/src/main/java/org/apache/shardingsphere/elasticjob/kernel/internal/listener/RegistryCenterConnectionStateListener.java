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

import com.google.common.util.concurrent.Uninterruptibles;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ReconnectionRestorations.Abandonment;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ReconnectionRestorations.Restoration;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Registry center connection state listener.
 */
@Slf4j
public final class RegistryCenterConnectionStateListener implements ConnectionStateChangedEventListener {
    
    // How long a shutdown waits for the restorations which are running. The calls of a registry center have no time limit with every provider.
    private static final long STOP_RESTORATION_TIMEOUT_MILLISECONDS = 10_000L;
    
    private final String jobName;
    
    private final CoordinatorRegistryCenter regCenter;
    
    private final ConfigurationService configService;
    
    private final ServerService serverService;
    
    private final InstanceService instanceService;
    
    private final ShardingService shardingService;
    
    private final FailoverService failoverService;
    
    private volatile ExecutionService executionService;
    
    // Shared with the listeners of the other schedulers of the job.
    private final ReconnectionRestorations restorations;
    
    // Counted down once the shutdown of the scheduler of this listener is finished.
    private final CountDownLatch shutdownFinished = new CountDownLatch(1);
    
    // The generation of the listeners of the job when this one was registered.
    private volatile Object generation;
    
    public RegistryCenterConnectionStateListener(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        this.regCenter = regCenter;
        restorations = JobRegistry.getInstance().getReconnectionRestorations(jobName);
        configService = new ConfigurationService(regCenter, jobName);
        serverService = new ServerService(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
        shardingService = new ShardingService(regCenter, jobName);
        failoverService = new FailoverService(regCenter, jobName);
        executionService = new ExecutionService(regCenter, jobName);
        joinCurrentGeneration();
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
        List<Runnable> followUps = new ArrayList<>(1);
        synchronized (restorations.getStateLock()) {
            if (isStale()) {
                restorations.recordMissed(generation, newState);
                return;
            }
            // What was missed happened before this, so it is applied first, in the same step, so that nothing which is reported meanwhile gets in between.
            restorations.takeMissed().forEach(each -> followUps.add(apply(registryCenter, jobScheduleController, each)));
            followUps.add(apply(registryCenter, jobScheduleController, newState));
        }
        followUps.forEach(Runnable::run);
    }
    
    // Record the state, under the state lock which the caller holds, and return what is left to do without it.
    private Runnable apply(final CoordinatorRegistryCenter registryCenter, final JobScheduleController jobScheduleController, final State newState) {
        if (State.UNAVAILABLE == newState) {
            restorations.addConnectionLoss();
            JobRegistry.getInstance().markRegistryCenterUnavailable(jobName);
            return this::pauseOutsideJobLock;
        }
        if (State.LOST == newState) {
            restorations.addConnectionLoss();
            JobRegistry.getInstance().markRegistryCenterSessionLost(jobName);
            // The sharding items executing on this instance are interrupted, as others may take them over now that the registry center session is lost. It is done
            // under the state lock, so that a listener which has been moved meanwhile does not interrupt what runs with the other registry center.
            jobScheduleController.interruptRunningItems();
            return this::pauseOutsideJobLock;
        }
        if (State.RECONNECTED != newState) {
            return () -> {
            };
        }
        long lossesBefore = restorations.getConnectionLosses();
        // The connection is available from now on, while a run which waits for the reconnection goes on only once the job is restored.
        Runnable restorationEnd = JobRegistry.getInstance().beginRegistryCenterRestoration(jobName);
        return () -> startRestoration(registryCenter, jobScheduleController, lossesBefore, restorationEnd);
    }
    
    private void startRestoration(final CoordinatorRegistryCenter registryCenter, final JobScheduleController jobScheduleController, final long lossesBefore,
                                  final Runnable restorationEnd) {
        Consumer<Restoration> restoration = each -> {
            try {
                restore(jobScheduleController, lossesBefore, each, restorationEnd);
            } finally {
                restorationEnd.run();
            }
        };
        // A registry center reports its states on a thread of its own, and its calls can block for as long as it is unreachable, so the restoration runs
        // on another thread there. Otherwise the next loss of the connection, of this job and of the others, would be reported only after it.
        if (registryCenter.isReportingConnectionStatesOnCurrentThread()) {
            restoreInBackground(restoration, restorationEnd);
        } else {
            // The thread which reports the state here is calling the registry center, and the job is to be restored when that call returns. If the job lock is held,
            // it is restored once the lock is released, see JobRegistry#deliverWhenJobLockReleased.
            JobRegistry.getInstance().deliverWhenJobLockReleased(jobName, () -> restoreOnReportingThread(restoration));
        }
    }
    
    // The lock of the schedule controller is taken before the job lock, and the thread which reports the state may hold the job lock, or a lock of the registry center
    // which the holder of the job lock waits for. So the job is paused once the job lock is free, unless it has been restored by then.
    private void pauseOutsideJobLock() {
        JobRegistry.getInstance().deliverWhenJobLockReleased(jobName, () -> {
            JobScheduleController current = JobRegistry.getInstance().getJobScheduleController(jobName);
            if (null != current && isToBePaused()) {
                current.pauseJob();
            }
        });
    }
    
    private void restoreInBackground(final Consumer<Restoration> restoration, final Runnable restorationEnd) {
        AtomicReference<Restoration> current = new AtomicReference<>();
        Thread result = new Thread(() -> {
            // The restorations in the background run one at a time. A caller of the registry center, which may hold a lock of it, does not wait for them.
            restorations.getRestorationLock().lock();
            try {
                restoration.accept(current.get());
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                log.error("Elastic Job: failed to restore job `{}` after the registry center reconnected.", jobName, ex);
            } finally {
                restorations.getRestorationLock().unlock();
                unregisterRestoration(current.get());
            }
        }, "elasticjob-reconnection-" + jobName);
        result.setDaemon(true);
        // Registered before it starts, so that a shutdown waits for it also while it waits for its turn.
        current.set(registerRestoration(result));
        boolean started = false;
        try {
            result.start();
            started = true;
        } finally {
            // A thread which fails to start, for example as no native thread can be created, never ends the restoration, and the runs would wait for it for good.
            if (!started) {
                unregisterRestoration(current.get());
                restorationEnd.run();
            }
        }
    }
    
    // These restorations do not wait for the ones in the background, as their thread may hold a lock of the registry center.
    private void restoreOnReportingThread(final Consumer<Restoration> restoration) {
        Restoration current = registerRestoration(Thread.currentThread());
        try {
            restoration.accept(current);
        } finally {
            unregisterRestoration(current);
        }
    }
    
    private Restoration registerRestoration(final Thread thread) {
        Restoration result = new Restoration(thread, this::stopRemovingRunningNodes);
        synchronized (restorations.getStateLock()) {
            restorations.add(result);
        }
        return result;
    }
    
    private void unregisterRestoration(final Restoration restoration) {
        synchronized (restorations.getStateLock()) {
            restorations.remove(restoration);
        }
    }
    
    // A newer scheduler of the job in this JVM writes running nodes with the same job instance ID, which a restoration that goes on must not remove. The listener
    // may go on to restore the job for that scheduler, so it uses a new service from now on.
    private void stopRemovingRunningNodes() {
        executionService.stopRemovingRunningNodes();
        executionService = new ExecutionService(regCenter, jobName);
    }
    
    /**
     * Stop restoring the job after reconnections, and wait for the restorations which are running or wait for their turn, so that they do not write to the
     * registry center after the job is shut down. The wait has a time limit, and what a restoration which is not waited for any longer writes is cleaned up once
     * the shutdown is finished. A restoration which the calling thread is running is not waited for.
     */
    void stopRestoration() {
        stopRestoration(null);
    }
    
    /**
     * Stop restoring one scheduler of the job, see {@link #stopRestoration()}. Another scheduler of the job which is registered meanwhile is still restored.
     *
     * @param stoppedScheduler job schedule controller of the scheduler which is shut down, null for the registered one
     */
    void stopRestoration(final JobScheduleController stoppedScheduler) {
        synchronized (restorations.getStateLock()) {
            restorations.stop(null == stoppedScheduler ? JobRegistry.getInstance().getJobScheduleController(jobName) : stoppedScheduler);
        }
        // The shutdown may run on a thread which it has interrupted itself, as that thread was executing the job.
        boolean interrupted = Thread.interrupted();
        try {
            if (!awaitRestorations()) {
                abandonRestorations();
                log.warn("Elastic Job: job `{}` is still being restored after the registry center reconnected, shut it down anyway.", jobName);
            }
        } catch (final InterruptedException ex) {
            abandonRestorations();
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
    
    private void abandonRestorations() {
        synchronized (restorations.getStateLock()) {
            restorations.abandon(shutdownFinished);
        }
    }
    
    private boolean awaitRestorations() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_RESTORATION_TIMEOUT_MILLISECONDS);
        synchronized (restorations.getStateLock()) {
            while (restorations.isRunningOnOtherThread()) {
                long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remaining <= 0L) {
                    return false;
                }
                restorations.getStateLock().wait(remaining);
            }
            return true;
        }
    }
    
    /**
     * Judge whether a restoration is running, or waits for its turn, on a thread other than the calling one.
     *
     * @return whether the job is being restored
     */
    boolean isRestoring() {
        synchronized (restorations.getStateLock()) {
            return restorations.isRunningOnOtherThread();
        }
    }
    
    /**
     * Let a restoration which the shutdown did not wait for remove what it has written since.
     */
    void shutdownFinished() {
        shutdownFinished.countDown();
    }
    
    /**
     * Take what the listeners of this generation report from now on, as this one is about to be registered.
     */
    void joinCurrentGeneration() {
        synchronized (restorations.getStateLock()) {
            generation = restorations.getListenerGeneration();
        }
    }
    
    /**
     * Drop what the listeners which have been registered so far still report, as they have been removed.
     */
    void retireListeners() {
        synchronized (restorations.getStateLock()) {
            restorations.newListenerGeneration();
        }
    }
    
    /**
     * Take the place of the listener which is registered in another registry center. What that one has reported does not apply to the registry center of this one.
     * If this listener cannot be registered, that one stays, and what it has reported meanwhile is delivered later, see {@link #deliverMissedStates()}.
     *
     * @param registration registers this listener
     */
    void replaceRegisteredListener(final Runnable registration) {
        Consumer<Boolean> endReplacement;
        Runnable restoreConnectionState;
        synchronized (restorations.getStateLock()) {
            endReplacement = restorations.replaceListener();
            restoreConnectionState = JobRegistry.getInstance().clearRegistryCenterConnectionState(jobName);
        }
        boolean registered = false;
        try {
            registration.run();
            registered = true;
        } finally {
            synchronized (restorations.getStateLock()) {
                endReplacement.accept(registered);
                if (!registered) {
                    restoreConnectionState.run();
                }
            }
        }
    }
    
    /**
     * Deliver the connection states which this registry center reported while another listener was about to take the place of the registered one, and failed to.
     */
    void deliverMissedStates() {
        JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
        if (null == jobScheduleController) {
            return;
        }
        List<Runnable> followUps = new ArrayList<>(1);
        synchronized (restorations.getStateLock()) {
            if (!isStale()) {
                restorations.takeMissed().forEach(each -> followUps.add(apply(regCenter, jobScheduleController, each)));
            }
        }
        followUps.forEach(Runnable::run);
    }
    
    // The caller holds the state lock.
    private boolean isStale() {
        return generation != restorations.getListenerGeneration();
    }
    
    /**
     * Pause or resume a scheduler of the job which may not have been told of the latest connection states, as another scheduler was registered then.
     *
     * @param jobScheduleController job schedule controller of the scheduler
     */
    void alignWithConnectionState(final JobScheduleController jobScheduleController) {
        boolean paused = isToBePaused();
        while (true) {
            if (paused) {
                jobScheduleController.pauseJob();
            } else {
                jobScheduleController.resumeJob();
            }
            // The connection may change while the scheduler is called.
            if (paused == isToBePaused()) {
                return;
            }
            paused = !paused;
        }
    }
    
    private boolean isToBePaused() {
        synchronized (restorations.getStateLock()) {
            return !JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent() || !restorations.isRestoredSinceLatestLoss();
        }
    }
    
    // A restoration which the connection was lost again after is left to the next reconnection. One whose job has been shut down while it waited for its turn is
    // dropped, as a job of the same name may have been registered meanwhile.
    private void restore(final JobScheduleController reportedFor, final long lossesBefore, final Restoration restoration, final Runnable restorationEnd) {
        JobScheduleController jobScheduleController = findSchedulerToRestore(reportedFor, lossesBefore);
        if (null == jobScheduleController) {
            return;
        }
        boolean stopped;
        synchronized (restorations.getStateLock()) {
            stopped = restorations.isStopped(jobScheduleController);
            restorations.abandonIfStopped(restoration, jobScheduleController);
        }
        if (stopped) {
            // The job is being shut down, so its nodes are not written again. The running nodes of the sharding items which it no longer executes are removed all the
            // same, or the other instances could not reshard while the registry center session lasts.
            clearRunningInfoOfIdleJob(restoration);
            return;
        }
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        try {
            instanceService.persistOnline();
            if (restoration.isAbandoned()) {
                return;
            }
            restoreServerNode();
            try {
                clearRunningInfoOfIdleJob(restoration);
            } finally {
                // A run which waits for the reconnection goes on after the running info is cleared, so that it writes its running nodes after that.
                restorationEnd.run();
                // The job is resumed even if the registry center fails the clearing, or the job would stay paused.
                resume(reportedFor, lossesBefore);
            }
        } finally {
            Abandonment abandonment = restoration.getAbandonment();
            if (null != abandonment && null != jobInstance) {
                removeLateNodeAfterShutdown(abandonment, jobInstance.getJobInstanceId());
            }
        }
    }
    
    // The scheduler which the job is restored for: the one which the reconnection was reported for, or the one which is registered in place of it, when that one has
    // been replaced or has failed to start. Null if the connection has been lost again, or if the job has been shut down, even if a job of the same name has been
    // registered since, which is not to be restored or resumed by this.
    private JobScheduleController findSchedulerToRestore(final JobScheduleController reportedFor, final long lossesBefore) {
        JobScheduleController registered = JobRegistry.getInstance().getJobScheduleController(jobName);
        synchronized (restorations.getStateLock()) {
            if (isStale()) {
                // A restoration which was in flight is run again if this listener stays, unless what was reported since says more.
                if (!restorations.hasMissed()) {
                    restorations.recordMissed(generation, State.RECONNECTED);
                }
                return null;
            }
            if (lossesBefore != restorations.getConnectionLosses()) {
                return null;
            }
        }
        return null != registered && (registered == reportedFor || reportedFor.isSuperseded()) ? registered : null;
    }
    
    // A shutdown which stops waiting removes the instance node meanwhile, and a write which lands after that leaves the job online, so that sharding items would be
    // assigned to a job which does not run them. The node is removed again once the shutdown is finished, on a thread of its own, as the shutdown may wait for this one.
    private void removeLateNodeAfterShutdown(final Abandonment abandonment, final String jobInstanceId) {
        Thread result = new Thread(() -> {
            Uninterruptibles.awaitUninterruptibly(abandonment.getShutdownFinished());
            try {
                // A newer scheduler of the job in this JVM writes the same instance node, which is left to that one.
                JobRegistry.getInstance().runUnlessRegisteredAgain(jobName, abandonment.getScheduler(), () -> instanceService.removeInstance(jobInstanceId));
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                log.error("Elastic Job: failed to remove the instance of job `{}`, which was restored while the job was shut down.", jobName, ex);
            }
        }, "elasticjob-reconnection-cleanup-" + jobName);
        result.setDaemon(true);
        result.start();
    }
    
    // The schedule controller is not called under the state lock: a thread which holds the lock of the controller, to shut the job down for example, can find the
    // session expired by a call to the registry center, and it then reports the loss here.
    private void resume(final JobScheduleController reportedFor, final long lossesBefore) {
        JobScheduleController jobScheduleController = findSchedulerToRestore(reportedFor, lossesBefore);
        while (null != jobScheduleController) {
            synchronized (restorations.getStateLock()) {
                restorations.setRestoredConnectionLosses(lossesBefore);
            }
            resumeUnlessToStayPaused(jobScheduleController);
            // Another scheduler of the job may have been registered or restored meanwhile, which may have been paused before the job was restored.
            if (jobScheduleController == JobRegistry.getInstance().getJobScheduleController(jobName)) {
                return;
            }
            jobScheduleController = findSchedulerToRestore(reportedFor, lossesBefore);
        }
    }
    
    private void resumeUnlessToStayPaused(final JobScheduleController jobScheduleController) {
        jobScheduleController.resumeJob();
        // The connection may have been lost since that check, and the job paused for that before it was resumed here. It is paused only while the connection is
        // lost or a newer restoration is still to resume it, as a newer one may have resumed it meanwhile, and it is resumed again if one does so while it is
        // paused here.
        while (isToStayPaused()) {
            jobScheduleController.pauseJob();
            if (isToStayPaused()) {
                return;
            }
            jobScheduleController.resumeJob();
        }
    }
    
    // The connection is available from a reconnection on, while the job is to stay paused until it is restored for that reconnection.
    private boolean isToStayPaused() {
        synchronized (restorations.getStateLock()) {
            return !JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent()
                    || !restorations.isRestoredSinceLatestLoss() && JobRegistry.getInstance().isRegistryCenterRestoring(jobName);
        }
    }
    
    // While the job is running on this instance, its running nodes belong to the sharding items it is executing, so they are kept. Otherwise the running nodes
    // of the local sharding items are cleared, but only those which still belong to this instance, as another instance may have taken an item over.
    private void clearRunningInfoOfIdleJob(final Restoration restoration) {
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        // The job instance is removed when the job is shut down concurrently, in which case there is nothing to clear.
        if (null != jobInstance && !JobRegistry.getInstance().isJobRunning(jobName)) {
            String jobInstanceId = jobInstance.getJobInstanceId();
            List<Integer> items = new ArrayList<>(shardingService.getLocalShardingItems());
            // A sharding item which is failing over to this instance is not assigned to it by sharding, but its running node may belong to this instance.
            items.addAll(failoverService.getFailoveringItems(jobInstanceId));
            // A shutdown which has stopped waiting may be followed by a newer scheduler of the job, whose running nodes carry the same job instance ID.
            // The service is read before the check, so that a shutdown which stops waiting in between stops it.
            ExecutionService service = executionService;
            if (!restoration.isAbandoned()) {
                service.removeRunningNodesOwnedBy(items, jobInstanceId);
            }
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
