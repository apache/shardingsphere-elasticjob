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

import com.google.common.base.Strings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobScheduleValidator;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.JobDetail;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.matchers.GroupMatcher;

import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Job schedule controller.
 */
@RequiredArgsConstructor
@Slf4j
public final class JobScheduleController {
    
    static final String JOB_EXECUTOR_DATA_MAP_KEY = "jobExecutor";
    
    // Quartz sets it to the property of the same name of LiteJob.
    static final String MANUAL_TRIGGERED_DATA_MAP_KEY = "manualTriggered";
    
    private final Object assignmentLock = new Object();
    
    private final Lock shutdownLock = new ReentrantLock();
    
    private final Scheduler scheduler;
    
    private final JobDetail jobDetail;
    
    private final String triggerIdentity;
    
    private boolean scheduled;
    
    // Set while the job is paused on request of the application, which only a request to resume it undoes, guarded by this.
    private boolean pausedOnRequest;
    
    // Set when another scheduler of the job replaces this one, or this one fails to start. A superseded scheduler is not the current one of the job, so it must
    // neither run the job nor release the resources which the job shares with the current scheduler.
    private volatile boolean superseded;
    
    // The job configuration of a scheduleJob call which was made while the scheduler was superseded, guarded by this.
    private JobConfiguration pendingJobConfig;
    
    // Starts the listeners of this scheduler again. The scheduler which replaces another one takes the listeners over, so when that one fails to start, the
    // listeners of the scheduler which is registered again are started again by this method.
    private volatile Runnable listenersStarter = () -> {
    };
    
    // Set when the shutdown of this scheduler starts. A scheduler which is shut down is not restored, and its listeners are not started again.
    private volatile boolean shutdownStarted;
    
    // Set once the shutdown of this scheduler removes the leader of the job, which this job instance must not be again from then on.
    private volatile boolean leaderReleased;
    
    // Set while an idle scheduler is shut down, see shutdownIfIdle.
    private volatile boolean idleShutdownStarted;
    
    // Set while this scheduler starts. A scheduler which is starting finishes or fails its own start, so a newer scheduler which fails does not restore it.
    private volatile boolean starting;
    
    // The scheduler which was registered for the job when this one started, and the registry state which this one found, so that a newer scheduler which fails
    // while this one is still starting restores the scheduler which this one replaces, with the state that scheduler had.
    private volatile JobScheduleController replaced;
    
    private volatile JobRegistry.StartUpState replacedStartUpState;
    
    // Replays the registry state which the listeners of this scheduler may have missed while they were removed, once they are started again.
    private volatile Runnable listenersStateReplayer = () -> {
    };
    
    // Shuts down the scheduler which owns this controller, which releases the resources of the scheduler as well.
    private volatile Runnable ownerShutdown = () -> {
    };
    
    // The listeners of the job which this scheduler uses. A distribute once listener which another scheduler of the job uses is not released.
    private volatile Collection<? extends ElasticJobListener> jobListeners = Collections.emptyList();
    
    // Set when a triggered execution of the job is vetoed because this scheduler is not the current one, so that it is fired again once it is restored.
    private final AtomicBoolean fireVetoed = new AtomicBoolean();
    
    // Set when one of the vetoed executions was triggered on request. They are all fired again as one execution, which keeps that source.
    private final AtomicBoolean manualFireVetoed = new AtomicBoolean();
    
    // The job configuration which rescheduleJob has been given last, guarded by this.
    private JobConfiguration rescheduledJobConfig;
    
    /**
     * Mark this scheduler as superseded, it is no longer the current one of the job.
     */
    void markSuperseded() {
        superseded = true;
    }
    
    /**
     * Clear the superseded mark, this scheduler becomes the current one of the job again.
     */
    void clearSuperseded() {
        superseded = false;
    }
    
    /**
     * Judge whether another scheduler of the job has replaced this one, or this one has failed to start.
     *
     * @return whether this scheduler is superseded
     */
    public boolean isSuperseded() {
        return superseded;
    }
    
    void markLeaderReleased() {
        leaderReleased = true;
    }
    
    /**
     * Judge whether the shutdown of this scheduler has given up the leader of the job.
     *
     * @return whether this job instance must not be elected as the leader
     */
    public boolean isLeaderReleased() {
        return leaderReleased;
    }
    
    void markShutdownStarted() {
        shutdownStarted = true;
    }
    
    void setListenersStarter(final Runnable listenersStarter) {
        this.listenersStarter = listenersStarter;
    }
    
    /**
     * Start the listeners of this scheduler again, removing the ones of the job first, so that none of them is registered twice.
     */
    public void startListeners() {
        listenersStarter.run();
    }
    
    void setStateReplayer(final Runnable listenersStateReplayer) {
        this.listenersStateReplayer = listenersStateReplayer;
    }
    
    void replayListenersState() {
        listenersStateReplayer.run();
    }
    
    void setOwnerShutdown(final Runnable ownerShutdown) {
        this.ownerShutdown = ownerShutdown;
    }
    
    void shutdownOwner() {
        ownerShutdown.run();
    }
    
    void setStarting(final boolean starting) {
        this.starting = starting;
    }
    
    boolean isStarting() {
        return starting;
    }
    
    void setReplaced(final JobScheduleController replaced, final JobRegistry.StartUpState replacedStartUpState) {
        this.replaced = replaced;
        this.replacedStartUpState = replacedStartUpState;
    }
    
    JobScheduleController getReplaced() {
        return replaced;
    }
    
    JobRegistry.StartUpState getReplacedStartUpState() {
        return replacedStartUpState;
    }
    
    void setJobListeners(final Collection<? extends ElasticJobListener> jobListeners) {
        this.jobListeners = jobListeners;
    }
    
    Collection<? extends ElasticJobListener> getJobListeners() {
        return jobListeners;
    }
    
    boolean isFireVetoed() {
        return fireVetoed.get();
    }
    
    // The trigger of the schedule, null if there is none any more or the scheduler cannot be read.
    synchronized Trigger findScheduleTrigger() {
        try {
            return scheduler.isShutdown() ? null : scheduler.getTrigger(TriggerKey.triggerKey(triggerIdentity));
        } catch (final SchedulerException ex) {
            log.warn("Failed to read the trigger of job '{}'.", triggerIdentity, ex);
            return null;
        }
    }
    
    void markFireVetoed(final boolean manualTriggered) {
        if (manualTriggered) {
            manualFireVetoed.set(true);
        }
        fireVetoed.set(true);
    }
    
    // Taking the vetoed execution and triggering it are atomic for shutdownIfIdle, which would otherwise find nothing to run in between.
    synchronized void triggerVetoedExecution() {
        if (fireVetoed.getAndSet(false)) {
            triggerJob(manualFireVetoed.getAndSet(false));
        }
    }
    
    // Schedule the job if it was asked for while the scheduler was superseded, see scheduleJob.
    synchronized void schedulePendingJob() {
        JobConfiguration jobConfig = pendingJobConfig;
        pendingJobConfig = null;
        if (null != jobConfig) {
            scheduleJob(jobConfig);
        }
    }
    
    /**
     * Schedule job.
     * 
     * <p>
     * A scheduler which has been replaced by a newer scheduler of the job does not schedule it, as the newer scheduler runs the job, and the replaced one has been shut down.
     * </p>
     * 
     * @param jobConfig job configuration with a CRON expression or a fixed rate
     */
    public synchronized void scheduleJob(final JobConfiguration jobConfig) {
        if (superseded) {
            // The newer scheduler may still fail to start, and then this one is restored and schedules the job.
            pendingJobConfig = jobConfig;
            log.warn("Job '{}' is not scheduled by this scheduler, which has been replaced by a newer scheduler of the job.", jobConfig.getJobName());
            return;
        }
        if (isShutdownStarted()) {
            return;
        }
        try {
            if (!scheduler.checkExists(TriggerKey.triggerKey(triggerIdentity))) {
                // A manual trigger may keep the job, which Quartz removes as soon as that execution completes, so add the job and the trigger in one step.
                scheduler.scheduleJob(jobDetail, Collections.singleton(createTrigger(jobConfig)), true);
            }
            scheduler.start();
            scheduled = true;
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    /**
     * Schedule job with the job configuration which has been read from the registry center, or with the change of the job configuration which has been given to
     * {@link #rescheduleJob(JobConfiguration)} since it was read.
     *
     * <p>
     * That job configuration is applied by the rules of {@link #rescheduleJob(JobConfiguration)}. The job configuration which the scheduler has been created with
     * is used where those rules keep a schedule, or if there is no other job configuration.
     * </p>
     *
     * @param createdWithJobConfig job configuration which the scheduler has been created with
     * @param storedJobConfig job configuration in the registry center, or null if it could not be read
     * @param rescheduledBeforeRead {@link #getRescheduledJobConfig()} before the job configuration was read
     */
    synchronized void scheduleJob(final JobConfiguration createdWithJobConfig, final JobConfiguration storedJobConfig, final JobConfiguration rescheduledBeforeRead) {
        JobConfiguration latest = rescheduledJobConfig == rescheduledBeforeRead ? storedJobConfig : rescheduledJobConfig;
        if (null == latest) {
            scheduleJob(createdWithJobConfig);
            return;
        }
        // The job is scheduled with the latest configuration at once, so that it never fires by a schedule which has been changed before.
        scheduleJob(isSchedulable(latest) ? latest : createdWithJobConfig);
        try {
            rescheduleJob(latest);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to apply the job configuration in the registry center to job '{}'.", latest.getJobName(), ex);
        }
    }
    
    /**
     * Reschedule job.
     * 
     * <p>
     * The trigger is replaced only if the job configuration defines a different one: another type, another CRON expression or time zone, or another fixed rate.
     * A job configuration without CRON expression and fixed rate removes the trigger, so the job only runs when it is triggered manually.
     * A job configuration whose CRON expression has no more fire times does not change the trigger.
     * </p>
     * 
     * <p>
     * If the trigger does not exist, for example the CRON expression has no more fire time, the job is scheduled again when the job configuration has a CRON expression or a fixed rate.
     * It is not scheduled if it has never been scheduled by {@link #scheduleJob(JobConfiguration)}, like a one-off job.
     * </p>
     * 
     * @param jobConfig job configuration
     */
    public synchronized void rescheduleJob(final JobConfiguration jobConfig) {
        rescheduledJobConfig = jobConfig;
        try {
            if (isShutdownStarted() || scheduler.isShutdown()) {
                return;
            }
            TriggerKey triggerKey = TriggerKey.triggerKey(triggerIdentity);
            Trigger trigger = scheduler.getTrigger(triggerKey);
            if (null == trigger && !scheduled) {
                return;
            }
            if (!jobConfig.isSchedule()) {
                scheduler.unscheduleJob(triggerKey);
            } else if (null == trigger || !isSameTrigger(trigger, jobConfig)) {
                replaceTrigger(trigger, jobConfig);
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    /**
     * Get the job configuration which {@link #rescheduleJob(JobConfiguration)} has been given last.
     *
     * @return job configuration, or null if there is none
     */
    synchronized JobConfiguration getRescheduledJobConfig() {
        return rescheduledJobConfig;
    }
    
    private boolean isSchedulable(final JobConfiguration jobConfig) {
        try {
            return jobConfig.isSchedule() && null != createTrigger(jobConfig).getFireTimeAfter(new Date());
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("The schedule of job '{}' in the registry center is invalid.", jobConfig.getJobName(), ex);
            return false;
        }
    }
    
    private void replaceTrigger(final Trigger oldTrigger, final JobConfiguration jobConfig) throws SchedulerException {
        Trigger newTrigger = createTrigger(jobConfig);
        if (null == newTrigger.getFireTimeAfter(new Date())) {
            log.warn("The CRON expression '{}' of job '{}' has no more fire times, the schedule is not changed.", jobConfig.getCron(), jobConfig.getJobName());
            return;
        }
        // Quartz does not replace a trigger which has been removed in the meantime, because the last execution of its CRON expression has just completed.
        if (null == oldTrigger || null == scheduler.rescheduleJob(oldTrigger.getKey(), newTrigger)) {
            scheduleJob(jobConfig);
        }
    }
    
    private Trigger createTrigger(final JobConfiguration jobConfig) {
        return Strings.isNullOrEmpty(jobConfig.getCron()) ? createFixedRateTrigger(jobConfig.getFixedRateMillis()) : createCronTrigger(jobConfig.getCron(), jobConfig.getTimeZone());
    }
    
    private Trigger createCronTrigger(final String cron, final String timeZoneString) {
        JobScheduleValidator.checkCronSupported();
        return TriggerBuilder.newTrigger().withIdentity(triggerIdentity).withSchedule(
                CronScheduleBuilder.cronSchedule(cron).inTimeZone(JobScheduleValidator.parseTimeZone(timeZoneString)).withMisfireHandlingInstructionDoNothing()).build();
    }
    
    /**
     * Create fixed rate trigger.
     * 
     * <p>
     * The first fire time is the next integer multiple of the fixed rate since the epoch, and the following ones are spaced by the fixed rate.
     * So every job instance fires at the same moments, no matter when it starts or when the trigger is replaced.
     * A missed fire time is skipped, and the next fire time is the next one in the future.
     * Firing immediately after a miss is avoided on purpose, because the misfire threshold is very small and a job slower than the fixed rate would then run back to back.
     * </p>
     * 
     * @param fixedRateMillis fixed rate in milliseconds
     * @return fixed rate trigger
     */
    private Trigger createFixedRateTrigger(final long fixedRateMillis) {
        Date startTime = new Date((System.currentTimeMillis() / fixedRateMillis + 1) * fixedRateMillis);
        return TriggerBuilder.newTrigger().withIdentity(triggerIdentity).startAt(startTime).withSchedule(
                SimpleScheduleBuilder.simpleSchedule().withIntervalInMilliseconds(fixedRateMillis).repeatForever().withMisfireHandlingInstructionNextWithRemainingCount()).build();
    }
    
    private boolean isSameTrigger(final Trigger trigger, final JobConfiguration jobConfig) {
        if (!Strings.isNullOrEmpty(jobConfig.getCron())) {
            return trigger instanceof CronTrigger && isSameCronTrigger((CronTrigger) trigger, jobConfig.getCron(), jobConfig.getTimeZone());
        }
        return trigger instanceof SimpleTrigger && isSameFixedRateTrigger((SimpleTrigger) trigger, jobConfig.getFixedRateMillis());
    }
    
    private boolean isSameCronTrigger(final CronTrigger trigger, final String cron, final String timeZoneString) {
        // Quartz keeps the CRON expression in upper case.
        return cron.equalsIgnoreCase(trigger.getCronExpression()) && JobScheduleValidator.parseTimeZone(timeZoneString).equals(trigger.getTimeZone());
    }
    
    private boolean isSameFixedRateTrigger(final SimpleTrigger trigger, final long fixedRateMillis) {
        return SimpleTrigger.REPEAT_INDEFINITELY == trigger.getRepeatCount() && fixedRateMillis == trigger.getRepeatInterval();
    }
    
    /**
     * Judge job is pause or not.
     * 
     * @return job is pause or not
     */
    public synchronized boolean isPaused() {
        try {
            return !scheduler.isShutdown() && Trigger.TriggerState.PAUSED == scheduler.getTriggerState(new TriggerKey(triggerIdentity));
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    /**
     * Pause job.
     */
    public synchronized void pauseJob() {
        try {
            if (!isShutdownStarted() && !scheduler.isShutdown()) {
                scheduler.pauseAll();
                // Pausing all only pauses the groups of existing triggers, and the job has no trigger while it has no schedule.
                scheduler.pauseTriggers(GroupMatcher.triggerGroupEquals(Scheduler.DEFAULT_GROUP));
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    /**
     * Pause job on request of the application. The job stays paused until {@link #resumeJobOnRequest()} is called.
     */
    public synchronized void pauseJobOnRequest() {
        pausedOnRequest = true;
        pauseJob();
    }
    
    /**
     * Resume job on request of the application. While the registry center connection is lost, or the job is being restored after a reconnection, the job stays
     * paused, and it is resumed once it is restored.
     */
    public synchronized void resumeJobOnRequest() {
        pausedOnRequest = false;
        // The trigger identity is the name of the job.
        if (JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(triggerIdentity).isPresent() && !JobRegistry.getInstance().isRegistryCenterRestoring(triggerIdentity)) {
            resumeJob();
        }
    }
    
    /**
     * Resume job, unless it is paused on request of the application, see {@link #pauseJobOnRequest()}.
     */
    public synchronized void resumeJob() {
        try {
            if (!pausedOnRequest && !isShutdownStarted() && !scheduler.isShutdown()) {
                scheduler.resumeAll();
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    /**
     * Interrupt the sharding items executing on the local job instance, as the registry center connection has been lost.
     *
     * <p>
     * The sharding items which have not started are fenced once the connection version changes, so they do not run afterwards. A job which ignores the
     * interruption keeps running until it returns.
     * </p>
     */
    public void interruptRunningItems() {
        Object jobExecutor = jobDetail.getJobDataMap().get(JOB_EXECUTOR_DATA_MAP_KEY);
        if (jobExecutor instanceof ElasticJobExecutor) {
            ((ElasticJobExecutor) jobExecutor).interruptRunningItems();
        }
    }
    
    /**
     * Trigger job.
     */
    public void triggerJob() {
        triggerJob(false);
    }
    
    /**
     * Trigger job.
     *
     * @param manualTriggered whether the job is triggered on request, which is recorded as the source of the execution if the job has a schedule
     */
    public synchronized void triggerJob(final boolean manualTriggered) {
        try {
            if (isShutdownStarted() || scheduler.isShutdown()) {
                return;
            }
            // A manual trigger never takes the identity of the schedule trigger, so that it is neither mistaken for the schedule nor replaced by it.
            // Quartz removes the job, which has no schedule, as soon as its previous execution completes, so add the job and the trigger in one step.
            scheduler.scheduleJob(jobDetail, Collections.singleton(createManualTrigger(manualTriggered)), true);
            if (!scheduler.isStarted()) {
                scheduler.start();
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    private Trigger createManualTrigger(final boolean manualTriggered) {
        // Manual triggers are usually queued while the only worker thread is busy, so they always misfire with the 1 ms misfire threshold.
        // With the default smart policy, RAMJobStore keeps re-applying the misfire to them while holding its lock and never fires them once there are enough of them.
        return TriggerBuilder.newTrigger().forJob(jobDetail).usingJobData(MANUAL_TRIGGERED_DATA_MAP_KEY, manualTriggered)
                .withSchedule(SimpleScheduleBuilder.simpleSchedule().withMisfireHandlingInstructionIgnoreMisfires()).build();
    }
    
    /**
     * Run the task which assigns an execution to this instance and triggers it, unless the scheduler is shut down or is being shut down.
     * 
     * <p>
     * {@link #shutdownIfIdle(Runnable)} waits while the task runs, so it never shuts the scheduler down between the assignment and the trigger.
     * </p>
     * 
     * @param assignment task which assigns and triggers the execution
     */
    public void assignExecution(final Runnable assignment) {
        synchronized (assignmentLock) {
            if (!isShutdownStarted() && !isSchedulerShutdown()) {
                assignment.run();
            }
        }
    }
    
    /**
     * Judge whether the repeating schedule of the job, such as its CRON expression, has fire times left.
     * 
     * @return whether the schedule fires again
     */
    public synchronized boolean hasFireTimeLeft() {
        try {
            if (isShutdownStarted() || scheduler.isShutdown()) {
                return false;
            }
            Trigger trigger = scheduler.getTrigger(TriggerKey.triggerKey(triggerIdentity));
            return null != trigger && null != trigger.getNextFireTime() && !isOneOffTrigger(trigger);
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    private boolean isOneOffTrigger(final Trigger trigger) {
        // Once the CRON trigger is removed, a one-off trigger, such as the one of a failover, takes over its identity.
        return trigger instanceof SimpleTrigger && 0 == ((SimpleTrigger) trigger).getRepeatCount();
    }
    
    /**
     * Shut down the scheduler, unless an execution of the job is queued or running.
     * 
     * @param beforeShutdown task to run right before shutting down, the scheduler is not shut down if it fails
     * @return whether the scheduler is shut down
     */
    public boolean shutdownIfIdle(final Runnable beforeShutdown) {
        synchronized (assignmentLock) {
            // Held until the scheduler is shut down, so that a concurrent shutdown returns only after the task. It is not waited for here, as a shutdown which holds it may
            // wait for an execution which needs the assignment lock.
            if (!shutdownLock.tryLock()) {
                return false;
            }
            try {
                synchronized (this) {
                    if (isSchedulerShutdown()) {
                        return true;
                    }
                    if (hasPendingExecution()) {
                        return false;
                    }
                    // Triggering, rescheduling, pausing and resuming have no effect from now on, so no execution is added once the lock of the controller is released.
                    idleShutdownStarted = true;
                }
                // The lock of the controller is released, as the task and the shutdown call the registry center, which may report a connection state which pauses the job.
                boolean prepared = false;
                try {
                    beforeShutdown.run();
                    prepared = true;
                } finally {
                    idleShutdownStarted = prepared;
                }
                shutdown(false);
                return true;
            } finally {
                shutdownLock.unlock();
            }
        }
    }
    
    private boolean isSchedulerShutdown() {
        try {
            return scheduler.isShutdown();
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    private boolean hasPendingExecution() {
        // What was asked of a scheduler while it was superseded is carried out if it is restored, so it must not be shut down as idle before.
        // A superseded scheduler may be restored, and then it still has to write what it writes once its executions are over.
        if (superseded || fireVetoed.get() || null != pendingJobConfig) {
            return true;
        }
        try {
            if (!scheduler.getCurrentlyExecutingJobs().isEmpty()) {
                return true;
            }
            // A trigger stays in the scheduler until its execution completes. A complete one is left behind when its last fire time is missed.
            for (Trigger each : scheduler.getTriggersOfJob(jobDetail.getKey())) {
                if (Trigger.TriggerState.COMPLETE != scheduler.getTriggerState(each.getKey())) {
                    return true;
                }
            }
            return false;
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    /**
     * Shutdown scheduler.
     */
    public void shutdown() {
        shutdown(false);
    }
    
    /**
     * Shutdown scheduler graceful.
     *
     * <p>
     * The lock of the controller is not held while the running executions are waited for, as they may call the controller, for example to trigger the job after they have
     * taken over a failed sharding item. Those calls have no effect once the shutdown has started. Concurrent calls of this method wait for each other, and for a
     * shutdown of the idle scheduler which is in progress, see {@link #shutdownIfIdle(Runnable)}.
     * </p>
     *
     * @param isCleanShutdown if wait jobs complete
     */
    public void shutdown(final boolean isCleanShutdown) {
        synchronized (this) {
            shutdownStarted = true;
        }
        shutdownLock.lock();
        try {
            if (!scheduler.isShutdown()) {
                scheduler.shutdown(isCleanShutdown);
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        } finally {
            shutdownLock.unlock();
        }
    }
    
    /**
     * Judge whether the shutdown of the scheduler has started.
     *
     * @return whether the shutdown has started
     */
    public boolean isShutdownStarted() {
        return shutdownStarted || idleShutdownStarted;
    }
}
