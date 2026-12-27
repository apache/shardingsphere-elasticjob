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
import java.util.concurrent.locks.ReentrantLock;

/**
 * Registry center connection state listener.
 */
@Slf4j
public final class RegistryCenterConnectionStateListener implements ConnectionStateChangedEventListener {
    
    // How long a shutdown waits for the restorations which are running. The calls of a registry center have no time limit with every provider.
    private static final long STOP_RESTORATION_TIMEOUT_MILLISECONDS = 10_000L;
    
    private final String jobName;
    
    private final ConfigurationService configService;
    
    private final ServerService serverService;
    
    private final InstanceService instanceService;
    
    private final ShardingService shardingService;
    
    private final FailoverService failoverService;
    
    private final ExecutionService executionService;
    
    private final Object stateLock = new Object();
    
    private final ReentrantLock restorationLock = new ReentrantLock();
    
    private volatile boolean restorationStopped;
    
    // Set when a shutdown stops waiting for the restoration which is still running.
    private volatile boolean restorationAbandoned;
    
    private final CountDownLatch shutdownFinished = new CountDownLatch(1);
    
    // Guarded by the state lock.
    private long connectionLosses;
    
    // Guarded by the state lock: the connection losses as of the latest reconnection which the job has been restored and resumed for.
    private long restoredConnectionLosses;
    
    // Guarded by the state lock: the threads which restore the job, in the background or as they report a reconnection, once for each of their restorations.
    private final List<Thread> restoringThreads = new ArrayList<>();
    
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
            synchronized (stateLock) {
                connectionLosses++;
                JobRegistry.getInstance().markRegistryCenterUnavailable(jobName);
            }
            jobScheduleController.pauseJob();
        } else if (State.LOST == newState) {
            synchronized (stateLock) {
                connectionLosses++;
                JobRegistry.getInstance().markRegistryCenterSessionLost(jobName);
            }
            jobScheduleController.pauseJob();
            // The sharding items executing on this instance are interrupted, as others may take them over now that the registry center session is lost.
            jobScheduleController.interruptRunningItems();
        } else if (State.RECONNECTED == newState) {
            long lossesBefore;
            Runnable restorationEnd;
            synchronized (stateLock) {
                lossesBefore = connectionLosses;
                // The connection is available from now on, while a run which waits for the reconnection goes on only once the job is restored.
                restorationEnd = JobRegistry.getInstance().beginRegistryCenterRestoration(jobName);
            }
            Runnable restoration = () -> {
                try {
                    restore(jobScheduleController, lossesBefore, restorationEnd);
                } finally {
                    restorationEnd.run();
                }
            };
            // A registry center reports its states on a thread of its own, and its calls can block for as long as it is unreachable, so the restoration runs
            // on another thread there. Otherwise the next loss of the connection, of this job and of the others, would be reported only after it.
            if (registryCenter.isReportingConnectionStatesOnCurrentThread()) {
                restoreInBackground(restoration, restorationEnd);
            } else {
                // The thread which reports the state here is calling the registry center, and the job is to be restored when that call returns.
                restoreOnReportingThread(restoration);
            }
        }
    }
    
    private void restoreInBackground(final Runnable restoration, final Runnable restorationEnd) {
        Thread result = new Thread(() -> {
            // The restorations in the background run one at a time. A caller of the registry center, which may hold a lock of it, does not wait for them.
            restorationLock.lock();
            try {
                restoration.run();
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                log.error("Elastic Job: failed to restore job `{}` after the registry center reconnected.", jobName, ex);
            } finally {
                restorationLock.unlock();
                unregisterRestoringThread(Thread.currentThread());
            }
        }, "elasticjob-reconnection-" + jobName);
        result.setDaemon(true);
        // Registered before it starts, so that a shutdown waits for it also while it waits for its turn.
        registerRestoringThread(result);
        boolean started = false;
        try {
            result.start();
            started = true;
        } finally {
            // A thread which fails to start, for example as no native thread can be created, never ends the restoration, and the runs would wait for it for good.
            if (!started) {
                unregisterRestoringThread(result);
                restorationEnd.run();
            }
        }
    }
    
    // These restorations do not wait for the ones in the background, as their thread may hold a lock of the registry center.
    private void restoreOnReportingThread(final Runnable restoration) {
        registerRestoringThread(Thread.currentThread());
        try {
            restoration.run();
        } finally {
            unregisterRestoringThread(Thread.currentThread());
        }
    }
    
    private void registerRestoringThread(final Thread thread) {
        synchronized (stateLock) {
            restoringThreads.add(thread);
        }
    }
    
    private void unregisterRestoringThread(final Thread thread) {
        synchronized (stateLock) {
            restoringThreads.remove(thread);
            stateLock.notifyAll();
        }
    }
    
    /**
     * Stop restoring the job after reconnections, and wait for the restorations which are running or wait for their turn, so that they do not write to the
     * registry center after the job is shut down. The wait has a time limit, and what a restoration which is not waited for any longer writes is cleaned up once
     * the shutdown is finished. A restoration which the calling thread is running is not waited for.
     */
    void stopRestoration() {
        restorationStopped = true;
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
    
    // A newer scheduler of the job in this JVM writes running nodes with the same job instance ID, which a restoration that goes on must not remove.
    private void abandonRestorations() {
        restorationAbandoned = true;
        executionService.stopRemovingRunningNodes();
    }
    
    private boolean awaitRestorations() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_RESTORATION_TIMEOUT_MILLISECONDS);
        synchronized (stateLock) {
            while (isRestoring()) {
                long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remaining <= 0L) {
                    return false;
                }
                stateLock.wait(remaining);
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
        synchronized (stateLock) {
            return restoringThreads.stream().anyMatch(each -> each != Thread.currentThread());
        }
    }
    
    /**
     * Let a restoration which the shutdown did not wait for remove what it has written since.
     */
    void shutdownFinished() {
        shutdownFinished.countDown();
    }
    
    // A restoration which the connection was lost again after is left to the next reconnection. One whose job has been shut down while it waited for its turn is
    // dropped, as a job of the same name may have been registered meanwhile.
    private void restore(final JobScheduleController jobScheduleController, final long lossesBefore, final Runnable restorationEnd) {
        if (isSuperseded(jobScheduleController, lossesBefore)) {
            return;
        }
        if (restorationStopped) {
            // The job is being shut down, so its nodes are not written again. The running nodes of the sharding items which it no longer executes are removed all the
            // same, or the other instances could not reshard while the registry center session lasts.
            clearRunningInfoOfIdleJob();
            return;
        }
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        try {
            instanceService.persistOnline();
            if (restorationAbandoned) {
                return;
            }
            restoreServerNode();
            try {
                clearRunningInfoOfIdleJob();
            } finally {
                // A run which waits for the reconnection goes on after the running info is cleared, so that it writes its running nodes after that.
                restorationEnd.run();
                // The job is resumed even if the registry center fails the clearing, or the job would stay paused.
                resume(jobScheduleController, lossesBefore);
            }
        } finally {
            if (restorationAbandoned && null != jobInstance) {
                removeLateNodeAfterShutdown(jobScheduleController, jobInstance.getJobInstanceId());
            }
        }
    }
    
    // A shutdown which stops waiting removes the instance node meanwhile, and a write which lands after that leaves the job online, so that sharding items would be
    // assigned to a job which does not run them. The node is removed again once the shutdown is finished, on a thread of its own, as the shutdown may wait for this one.
    private void removeLateNodeAfterShutdown(final JobScheduleController jobScheduleController, final String jobInstanceId) {
        Thread result = new Thread(() -> {
            Uninterruptibles.awaitUninterruptibly(shutdownFinished);
            try {
                // A newer scheduler of the job in this JVM writes the same instance node, which is left to that one.
                JobRegistry.getInstance().runUnlessRegisteredAgain(jobName, jobScheduleController, () -> instanceService.removeInstance(jobInstanceId));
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
    private void resume(final JobScheduleController jobScheduleController, final long lossesBefore) {
        synchronized (stateLock) {
            if (isSuperseded(jobScheduleController, lossesBefore)) {
                return;
            }
            restoredConnectionLosses = lossesBefore;
        }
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
        synchronized (stateLock) {
            return !JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent()
                    || restoredConnectionLosses != connectionLosses && JobRegistry.getInstance().isRegistryCenterRestoring(jobName);
        }
    }
    
    // The job may have been shut down meanwhile, and a job of the same name registered, which is not to be restored or resumed by this.
    private boolean isSuperseded(final JobScheduleController jobScheduleController, final long lossesBefore) {
        synchronized (stateLock) {
            return lossesBefore != connectionLosses || jobScheduleController != JobRegistry.getInstance().getJobScheduleController(jobName);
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
            // A shutdown which has stopped waiting may be followed by a newer scheduler of the job, whose running nodes carry the same job instance ID.
            if (!restorationAbandoned) {
                executionService.removeRunningNodesOwnedBy(items, jobInstanceId);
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
