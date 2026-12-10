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

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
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

import java.util.TimeZone;

/**
 * Job schedule controller.
 */
@RequiredArgsConstructor
public final class JobScheduleController {
    
    private final Object assignmentLock = new Object();
    
    private final Scheduler scheduler;
    
    private final JobDetail jobDetail;
    
    private final String triggerIdentity;
    
    /**
     * Schedule job.
     * 
     * @param cron CRON expression
     * @param timeZone the time zone
     */
    public void scheduleJob(final String cron, final String timeZone) {
        try {
            if (!scheduler.checkExists(jobDetail.getKey())) {
                scheduler.scheduleJob(jobDetail, createCronTrigger(cron, timeZone));
            }
            scheduler.start();
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    /**
     * Reschedule job.
     * 
     * @param cron CRON expression
     * @param timeZone the time zone
     */
    public synchronized void rescheduleJob(final String cron, final String timeZone) {
        try {
            CronTrigger trigger = (CronTrigger) scheduler.getTrigger(TriggerKey.triggerKey(triggerIdentity));
            if (!scheduler.isShutdown() && null != trigger && !cron.equals(trigger.getCronExpression())) {
                scheduler.rescheduleJob(TriggerKey.triggerKey(triggerIdentity), createCronTrigger(cron, timeZone));
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    /**
     * Reschedule OneOff job.
     */
    public synchronized void rescheduleJob() {
        try {
            SimpleTrigger trigger = (SimpleTrigger) scheduler.getTrigger(TriggerKey.triggerKey(triggerIdentity));
            if (!scheduler.isShutdown() && null != trigger) {
                scheduler.rescheduleJob(TriggerKey.triggerKey(triggerIdentity), createOneOffTrigger());
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    private Trigger createCronTrigger(final String cron, final String timeZoneString) {
        return TriggerBuilder.newTrigger().withIdentity(triggerIdentity).withSchedule(
                CronScheduleBuilder.cronSchedule(cron).inTimeZone(parseTimeZoneString(timeZoneString)).withMisfireHandlingInstructionDoNothing()).build();
    }
    
    /**
     * Get the TimeZone for the time zone specification.
     *
     * @param timeZoneString must start with "GMT", such as "GMT+8:00"
     * @return the specified TimeZone, or the GMT zone if the `timeZoneString` cannot be understood.
     */
    private TimeZone parseTimeZoneString(final String timeZoneString) {
        if (Strings.isNullOrEmpty(timeZoneString)) {
            return TimeZone.getDefault();
        }
        Preconditions.checkArgument(timeZoneString.startsWith("GMT"), "Invalid time zone specification '%s'.", timeZoneString);
        return TimeZone.getTimeZone(timeZoneString);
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
            if (!scheduler.isShutdown()) {
                scheduler.pauseAll();
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    /**
     * Resume job.
     */
    public synchronized void resumeJob() {
        try {
            if (!scheduler.isShutdown()) {
                scheduler.resumeAll();
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    /**
     * Trigger job.
     */
    public synchronized void triggerJob() {
        try {
            if (scheduler.isShutdown()) {
                return;
            }
            if (!scheduler.checkExists(jobDetail.getKey())) {
                scheduler.scheduleJob(jobDetail, createOneOffTrigger());
            } else {
                scheduler.scheduleJob(createManualTrigger());
            }
            if (!scheduler.isStarted()) {
                scheduler.start();
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    private Trigger createOneOffTrigger() {
        return TriggerBuilder.newTrigger().withIdentity(triggerIdentity).withSchedule(SimpleScheduleBuilder.simpleSchedule().withMisfireHandlingInstructionIgnoreMisfires()).build();
    }
    
    private Trigger createManualTrigger() {
        // Manual triggers are usually queued while the only worker thread is busy, so they always misfire with the 1 ms misfire threshold.
        // With the default smart policy, RAMJobStore keeps re-applying the misfire to them while holding its lock and never fires them once there are enough of them.
        return TriggerBuilder.newTrigger().forJob(jobDetail).withSchedule(SimpleScheduleBuilder.simpleSchedule().withMisfireHandlingInstructionIgnoreMisfires()).build();
    }
    
    /**
     * Run the task which assigns an execution to this instance and triggers it, unless the scheduler is shut down.
     * 
     * <p>
     * {@link #shutdownIfIdle(Runnable)} waits while the task runs, so it never shuts the scheduler down between the assignment and the trigger.
     * </p>
     * 
     * @param assignment task which assigns and triggers the execution
     */
    public void assignExecution(final Runnable assignment) {
        synchronized (assignmentLock) {
            if (!isSchedulerShutdown()) {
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
            if (scheduler.isShutdown()) {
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
     * @param beforeShutdown task to run right before shutting down
     * @return whether the scheduler is shut down
     */
    public boolean shutdownIfIdle(final Runnable beforeShutdown) {
        synchronized (assignmentLock) {
            synchronized (this) {
                if (isSchedulerShutdown()) {
                    return true;
                }
                if (hasPendingExecution()) {
                    return false;
                }
                beforeShutdown.run();
                shutdown(false);
                return true;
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
    public synchronized void shutdown() {
        shutdown(false);
    }
    
    /**
     * Shutdown scheduler graceful.
     * @param isCleanShutdown if wait jobs complete
     */
    public synchronized void shutdown(final boolean isCleanShutdown) {
        try {
            if (!scheduler.isShutdown()) {
                scheduler.shutdown(isCleanShutdown);
            }
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
}
