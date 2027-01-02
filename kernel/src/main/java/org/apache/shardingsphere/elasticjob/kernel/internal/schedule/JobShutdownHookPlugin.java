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

import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.spi.ClassLoadHelper;
import org.quartz.spi.SchedulerPlugin;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Job shutdown hook plugin.
 */
@Getter
@Slf4j
public final class JobShutdownHookPlugin implements SchedulerPlugin {
    
    /**
     * Key of the scheduler context which holds a {@link BooleanSupplier} that tells whether the scheduler is still registered for its job.
     */
    public static final String CURRENT_SCHEDULER_CONTEXT_KEY = "elasticjob.current.scheduler";
    
    /**
     * Key of the scheduler context which holds the registry center of the job of this scheduler.
     */
    public static final String REG_CENTER_CONTEXT_KEY = "elasticjob.reg.center";
    
    /**
     * Key of the scheduler context which holds the name of the job of this scheduler.
     */
    public static final String JOB_NAME_CONTEXT_KEY = "elasticjob.job.name";
    
    /**
     * Key of the scheduler context which holds the executor of the job of this scheduler.
     */
    public static final String EXECUTOR_CONTEXT_KEY = "elasticjob.executor";
    
    // The hooks of the schedulers which are not shut down yet, and, once the JVM is shutting down, the ones which it runs.
    private static final Set<Thread> SHUTDOWN_HOOKS = ConcurrentHashMap.newKeySet();
    
    @Getter(AccessLevel.NONE)
    private Scheduler scheduler;
    
    @Getter(AccessLevel.NONE)
    private String schedulerName;
    
    @Setter
    private boolean cleanShutdown = true;
    
    @Getter(AccessLevel.NONE)
    private Thread shutdownHook;
    
    /**
     * Wait for the shutdown hooks of the job schedulers to end. Only to be called once the JVM is shutting down.
     *
     * @throws InterruptedException if interrupted while waiting
     */
    public static void awaitShutdownHooks() throws InterruptedException {
        long startNanos = System.nanoTime();
        for (Thread each : SHUTDOWN_HOOKS) {
            awaitStart(each, startNanos);
            each.join();
        }
    }
    
    // The JVM starts its hooks one after another, and joining a thread which has not started yet returns at once. A thread which does not start soon is not waited
    // for, as its hook has been removed without the plugin.
    private static void awaitStart(final Thread hook, final long startNanos) throws InterruptedException {
        while (Thread.State.NEW == hook.getState() && System.nanoTime() - startNanos < TimeUnit.SECONDS.toNanos(1L)) {
            TimeUnit.MILLISECONDS.sleep(10L);
        }
    }
    
    @Override
    public void initialize(final String name, final Scheduler scheduler, final ClassLoadHelper classLoadHelper) throws SchedulerException {
        this.scheduler = scheduler;
        schedulerName = scheduler.getSchedulerName();
        registerShutdownHook();
    }
    
    /**
     * <p>
     * Called when the associated <code>Scheduler</code> is started, in order
     * to let the plug-in know it can now make calls into the scheduler if it
     * needs to.
     * </p>
     */
    @Override
    public void start() {
        
    }
    
    /**
     * Remove the JVM shutdown hook, and then remove the leader and the instance from the registry center.
     *
     * <p>
     * The JVM shutdown hook is only needed while the scheduler is running. Removing it when the scheduler is shut down by other means than the hook
     * keeps the hooks of the jobs, which are created and shut down repeatedly, from piling up.
     * </p>
     */
    @Override
    public void shutdown() {
        removeShutdownHook();
        String jobName = findJobName();
        // Without the name of the job, the instance and the leader cannot be told apart from the others, so they are kept.
        if (null == jobName) {
            return;
        }
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobName)) {
            // A scheduler which is not registered any more has been shut down by the job registry, which has removed the leader and the instance under the job lock,
            // or it has been replaced by another scheduler of the job, which owns them now.
            if (!isCurrentScheduler()) {
                log.info("Scheduler of job '{}' is not registered any more, keep the instance and leader in the registry center.", jobName);
                return;
            }
            // Read while this scheduler is the registered one, as a registry center call can notify a listener which creates a new scheduler of the job.
            JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
            CoordinatorRegistryCenter regCenter = findRegCenter(jobName);
            if (null == regCenter) {
                return;
            }
            persistGracefulShutdown(regCenter, jobName);
            handBackClaimedFailoverItems(regCenter, jobName);
            // Each removal is tried on its own, so that a failing one does not keep the other from running.
            try {
                LeaderService leaderService = new LeaderService(regCenter, jobName);
                // The listeners of the job are still registered, so the removal of the leader would otherwise have this instance elected again.
                if (null != jobScheduleController) {
                    jobScheduleController.markLeaderReleased();
                }
                // The registry center call can notify a listener which creates a new scheduler of the job, so the ownership is checked again.
                if (isCurrentScheduler() && leaderService.isLeader()) {
                    if (!isCurrentScheduler()) {
                        return;
                    }
                    leaderService.removeLeader();
                }
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                // Quartz stops shutting the scheduler down if a plugin of it fails, and its listeners are not notified. The nodes are ephemeral.
                log.error("Failed to remove the leader of job '{}' from the registry center.", jobName, ex);
            }
            try {
                if (isCurrentScheduler()) {
                    new InstanceService(regCenter, jobName).removeInstance();
                }
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                log.error("Failed to remove the instance of job '{}' from the registry center.", jobName, ex);
            }
        }
    }
    
    // The graceful shutdown node lists the sharding items which this scheduler still processes. It is written before the instance node is removed, from the
    // executor of this scheduler, so that it is written both when the job is shut down by shutdown() and when the JVM is terminated.
    // A failure to write it must not stop the removal of the instance, which then means a takeover of the items which are still running, as before.
    // The write is skipped while the connection to the registry center is unavailable: the registry center client retries the write for a long time then, which would delay
    // the removal of the leader and of the instance, and the instance node of an unreachable instance is removed with its session anyway.
    private void persistGracefulShutdown(final CoordinatorRegistryCenter regCenter, final String jobName) {
        try {
            if (null == JobRegistry.getInstance().getJobInstance(jobName)) {
                // The node is keyed by the job instance ID, which does not exist, so the node is not written.
                log.warn("Job '{}' has no job instance, the graceful shutdown node is not written.", jobName);
                return;
            }
            if (!JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent()) {
                log.warn("The registry center of job '{}' is unavailable, the graceful shutdown node is not written.", jobName);
                return;
            }
            Object executor = scheduler.getContext().get(EXECUTOR_CONTEXT_KEY);
            if (executor instanceof ElasticJobExecutor) {
                new InstanceService(regCenter, jobName).persistGracefulShutdown(((ElasticJobExecutor) executor).getProcessingItems());
            }
            // CHECKSTYLE:OFF
        } catch (final RuntimeException | SchedulerException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to persist the graceful shutdown of job '{}', its sharding items which are still executing may be taken over by another instance.", jobName, ex);
        }
    }
    
    // A sharding item which this job instance has claimed for failover, and has not started, is not run any more. Other job instances take it over when they see this
    // instance leave, but none may be online, so it is handed back to the failover items. While a run of the job is in progress, the run deals with its own items.
    private void handBackClaimedFailoverItems(final CoordinatorRegistryCenter regCenter, final String jobName) {
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        if (null == jobInstance || JobRegistry.getInstance().isJobRunning(jobName) || !JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent()) {
            return;
        }
        try {
            Object executor = scheduler.getContext().get(EXECUTOR_CONTEXT_KEY);
            if (executor instanceof ElasticJobExecutor) {
                new FailoverService(regCenter, jobName).handBackClaimedFailoverItems(jobInstance.getJobInstanceId(), ((ElasticJobExecutor) executor).getProcessingItems());
            }
            // CHECKSTYLE:OFF
        } catch (final RuntimeException | SchedulerException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to hand back the failover items of job '{}', which may stay claimed by this job instance.", jobName, ex);
        }
    }
    
    private CoordinatorRegistryCenter findRegCenter(final String jobName) {
        try {
            Object value = scheduler.getContext().get(REG_CENTER_CONTEXT_KEY);
            if (value instanceof CoordinatorRegistryCenter) {
                return (CoordinatorRegistryCenter) value;
            }
            // CHECKSTYLE:OFF
        } catch (final SchedulerException ignored) {
            // CHECKSTYLE:ON
            // The scheduler context is not available, so the registry center of the job is looked up as before.
        }
        return JobRegistry.getInstance().getRegCenter(jobName);
    }
    
    // A scheduler which has been replaced by a newer one of the same job must not remove the instance and the leader, which the newer one uses.
    // The scheduler context is not available only when the scheduler is shut down without the context of a job scheduler, so it fails closed.
    // The name of the job is not the name of the Quartz scheduler, which has a unique suffix. It is put into the scheduler context after the scheduler is
    // created, so it is looked up when it is needed. Null if the context does not have it.
    private String findJobName() {
        try {
            Object value = scheduler.getContext().get(JOB_NAME_CONTEXT_KEY);
            return value instanceof String ? (String) value : null;
        } catch (final SchedulerException ex) {
            return null;
        }
    }
    
    private boolean isCurrentScheduler() {
        try {
            Object check = scheduler.getContext().get(CURRENT_SCHEDULER_CONTEXT_KEY);
            return check instanceof BooleanSupplier && ((BooleanSupplier) check).getAsBoolean();
        } catch (final SchedulerException ex) {
            return false;
        }
    }
    
    private void registerShutdownHook() {
        log.info("Registering Quartz shutdown hook. {}", schedulerName);
        shutdownHook = new Thread("Quartz Shutdown-Hook " + schedulerName) {
            
            @Override
            public void run() {
                log.info("Shutting down Quartz... {}", schedulerName);
                String jobName = findJobName();
                if (null == jobName) {
                    return;
                }
                JobScheduleController scheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
                if (null != scheduleController) {
                    scheduleController.shutdown(isCleanShutdown());
                }
            }
        };
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        SHUTDOWN_HOOKS.add(shutdownHook);
    }
    
    private void removeShutdownHook() {
        if (null == shutdownHook) {
            return;
        }
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
            SHUTDOWN_HOOKS.remove(shutdownHook);
        } catch (final IllegalStateException ex) {
            log.debug("The JVM is shutting down, keep Quartz shutdown hook.");
        }
    }
}
