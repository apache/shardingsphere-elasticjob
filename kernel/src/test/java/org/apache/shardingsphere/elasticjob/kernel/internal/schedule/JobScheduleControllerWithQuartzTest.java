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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.quartz.CronTrigger;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.simpl.SimpleThreadPool;

import java.util.Properties;
import java.util.TimeZone;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobScheduleControllerWithQuartzTest {
    
    private static final String JOB_NAME = "job_schedule_controller_with_quartz";
    
    private static final TriggerKey TRIGGER_KEY = TriggerKey.triggerKey(JOB_NAME);
    
    private Scheduler scheduler;
    
    private JobScheduleController jobScheduleController;
    
    @BeforeEach
    void setUp() throws SchedulerException {
        Properties props = new Properties();
        props.put("org.quartz.threadPool.class", SimpleThreadPool.class.getName());
        props.put("org.quartz.threadPool.threadCount", "1");
        props.put("org.quartz.scheduler.instanceName", JOB_NAME);
        props.put("org.quartz.jobStore.misfireThreshold", "1");
        StdSchedulerFactory factory = new StdSchedulerFactory();
        factory.initialize(props);
        scheduler = factory.getScheduler();
        JobDetail jobDetail = JobBuilder.newJob(NoopJob.class).withIdentity(JOB_NAME).build();
        jobScheduleController = new JobScheduleController(scheduler, jobDetail, JOB_NAME);
    }
    
    @AfterEach
    void tearDown() throws SchedulerException {
        scheduler.shutdown();
    }
    
    @Test
    void assertSwitchBetweenCronAndFixedRate() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").timeZone("GMT+08:00").build());
        CronTrigger cronTrigger = (CronTrigger) scheduler.getTrigger(TRIGGER_KEY);
        assertThat(cronTrigger.getCronExpression(), is("0 0 0 1 1 ?"));
        assertThat(cronTrigger.getTimeZone(), is(TimeZone.getTimeZone("GMT+08:00")));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(90_000L).build());
        SimpleTrigger fixedRateTrigger = (SimpleTrigger) scheduler.getTrigger(TRIGGER_KEY);
        assertThat(fixedRateTrigger.getRepeatInterval(), is(90_000L));
        assertThat(fixedRateTrigger.getRepeatCount(), is(SimpleTrigger.REPEAT_INDEFINITELY));
        assertThat(fixedRateTrigger.getNextFireTime().getTime() % 90_000L, is(0L));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(70_000L).build());
        assertThat(((SimpleTrigger) scheduler.getTrigger(TRIGGER_KEY)).getRepeatInterval(), is(70_000L));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").timeZone("GMT+09:00").build());
        assertThat(((CronTrigger) scheduler.getTrigger(TRIGGER_KEY)).getTimeZone(), is(TimeZone.getTimeZone("GMT+09:00")));
    }
    
    @Test
    void assertRescheduleKeepsPausedState() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(90_000L).build());
        jobScheduleController.pauseJob();
        assertThat(scheduler.getTriggerState(TRIGGER_KEY), is(Trigger.TriggerState.PAUSED));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(70_000L).build());
        assertThat(((SimpleTrigger) scheduler.getTrigger(TRIGGER_KEY)).getRepeatInterval(), is(70_000L));
        assertTrue(jobScheduleController.isPaused());
        jobScheduleController.resumeJob();
        assertThat(scheduler.getTriggerState(TRIGGER_KEY), is(Trigger.TriggerState.NORMAL));
    }
    
    @Test
    void assertRescheduleAfterTriggerIsRemoved() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").build());
        scheduler.unscheduleJob(TRIGGER_KEY);
        assertThat(scheduler.getTrigger(TRIGGER_KEY), is(nullValue()));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").timeZone("GMT+08:00").build());
        assertThat(scheduler.getTrigger(TRIGGER_KEY), instanceOf(CronTrigger.class));
        scheduler.unscheduleJob(TRIGGER_KEY);
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(90_000L).build());
        assertThat(((SimpleTrigger) scheduler.getTrigger(TRIGGER_KEY)).getRepeatInterval(), is(90_000L));
    }
    
    @Test
    void assertNotRescheduleAfterTriggerIsRemovedIfJobConfigurationIsOneOff() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").build());
        scheduler.unscheduleJob(TRIGGER_KEY);
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).build());
        assertThat(scheduler.getTrigger(TRIGGER_KEY), is(nullValue()));
    }
    
    @Test
    void assertNotRescheduleIfJobIsNeverScheduled() throws SchedulerException {
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(90_000L).build());
        assertThat(scheduler.getTrigger(TRIGGER_KEY), is(nullValue()));
    }
    
    public static final class NoopJob implements Job {
        
        @Override
        public void execute(final JobExecutionContext context) {
        }
    }
}
