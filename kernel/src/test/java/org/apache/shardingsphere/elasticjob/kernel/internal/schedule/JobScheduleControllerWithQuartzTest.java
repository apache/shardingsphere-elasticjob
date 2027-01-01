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
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.quartz.CronTrigger;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.simpl.SimpleThreadPool;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.Locale;
import java.util.Properties;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobScheduleControllerWithQuartzTest {
    
    private static final String JOB_NAME = "job_schedule_controller_with_quartz";
    
    private static final TriggerKey TRIGGER_KEY = TriggerKey.triggerKey(JOB_NAME);
    
    private static final String EXECUTION_COUNT_KEY = "executionCount";
    
    private static final String EXECUTION_RELEASE_KEY = "executionRelease";
    
    private final AtomicInteger executionCount = new AtomicInteger();
    
    private final CountDownLatch executionRelease = new CountDownLatch(1);
    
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
        JobDetail jobDetail = JobBuilder.newJob(RecordingJob.class).withIdentity(JOB_NAME).build();
        jobDetail.getJobDataMap().put(EXECUTION_COUNT_KEY, executionCount);
        jobDetail.getJobDataMap().put(EXECUTION_RELEASE_KEY, executionRelease);
        jobScheduleController = new JobScheduleController(scheduler, jobDetail, JOB_NAME);
    }
    
    @AfterEach
    void tearDown() throws SchedulerException {
        executionRelease.countDown();
        scheduler.shutdown();
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"UTC", "Asia/Shanghai", "America/New_York"})
    void assertCronTriggerWithRegionId(final String timeZone) throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 2 * * ?").timeZone(timeZone).build());
        CronTrigger actual = (CronTrigger) scheduler.getTrigger(TRIGGER_KEY);
        assertThat(actual.getTimeZone().getID(), is(timeZone));
    }
    
    @Test
    void assertCronTriggerSkipsMissingLocalTime() throws SchedulerException {
        CronTrigger trigger = createNewYorkTrigger("0 30 2 * * ?");
        Date next = trigger.getFireTimeAfter(Date.from(Instant.parse("2027-03-13T07:30:00Z")));
        assertThat(next.toInstant(), is(Instant.parse("2027-03-15T06:30:00Z")));
    }
    
    @Test
    void assertCronTriggerFiresOnceAtRepeatedLocalTime() throws SchedulerException {
        CronTrigger trigger = createNewYorkTrigger("0 30 1 * * ?");
        Date next = trigger.getFireTimeAfter(Date.from(Instant.parse("2027-11-06T05:30:00Z")));
        assertThat(next.toInstant().atZone(ZoneId.of("America/New_York")).toLocalDateTime(), is(LocalDateTime.of(2027, 11, 7, 1, 30)));
        assertThat(trigger.getFireTimeAfter(next).toInstant(), is(Instant.parse("2027-11-08T06:30:00Z")));
    }
    
    private CronTrigger createNewYorkTrigger(final String cron) throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron(cron).timeZone("America/New_York").build());
        CronTrigger trigger = (CronTrigger) scheduler.getTrigger(TRIGGER_KEY);
        // Keep the transition dates within the trigger's lifetime regardless of when the test runs.
        return trigger.getTriggerBuilder().startAt(Date.from(Instant.parse("2027-01-01T00:00:00Z"))).build();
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
    
    @Test
    void assertRemoveScheduleWithoutExecutingTheJob() throws SchedulerException {
        executionRelease.countDown();
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ? 2099").build());
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).build());
        assertExecutionCountStays(0);
        assertThat(scheduler.getTrigger(TRIGGER_KEY), is(nullValue()));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(100L).build());
        awaitExecutionCountAtLeast(2);
    }
    
    @Test
    void assertScheduleAgainWhileManualTriggerIsExecuting() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").build());
        jobScheduleController.triggerJob();
        awaitExecutionCountAtLeast(1);
        // Quartz removes the trigger like this when its CRON expression has no more fire times, the job stays for the manual trigger.
        scheduler.unscheduleJob(TRIGGER_KEY);
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(100L).build());
        assertThat(scheduler.getTrigger(TRIGGER_KEY), instanceOf(SimpleTrigger.class));
        executionRelease.countDown();
        awaitExecutionCountAtLeast(3);
    }
    
    @Test
    void assertScheduleJobAfterItIsTriggeredManually() throws SchedulerException {
        jobScheduleController.triggerJob();
        awaitExecutionCountAtLeast(1);
        jobScheduleController.triggerJob();
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").build());
        assertThat(scheduler.getTrigger(TRIGGER_KEY), instanceOf(CronTrigger.class));
        executionRelease.countDown();
        awaitExecutionCountAtLeast(2);
        assertThat(scheduler.getTrigger(TRIGGER_KEY), instanceOf(CronTrigger.class));
    }
    
    @Test
    void assertNotScheduleOneOffJobByConfigurationChangedWhileItIsExecuting() throws SchedulerException {
        jobScheduleController.triggerJob();
        awaitExecutionCountAtLeast(1);
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(100L).build());
        executionRelease.countDown();
        assertExecutionCountStays(1);
        assertThat(scheduler.getTrigger(TRIGGER_KEY), is(nullValue()));
    }
    
    @Test
    void assertConfigurationChangedAfterLastFireTimeOfCron() throws SchedulerException {
        executionRelease.countDown();
        String cron = cronFiringOnceAt(System.currentTimeMillis() + 2_000L);
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron(cron).build());
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> null == scheduler.getTrigger(TRIGGER_KEY));
        assertThat(executionCount.get(), is(1));
        assertDoesNotThrow(() -> jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron(cron).description("changed").build()));
        assertThat(scheduler.getTrigger(TRIGGER_KEY), is(nullValue()));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").build());
        assertThat(scheduler.getTrigger(TRIGGER_KEY), instanceOf(CronTrigger.class));
    }
    
    @Test
    void assertKeepScheduleIfNewCronHasNoMoreFireTimes() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").build());
        assertDoesNotThrow(() -> jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ? 2020").build()));
        assertThat(((CronTrigger) scheduler.getTrigger(TRIGGER_KEY)).getCronExpression(), is("0 0 0 1 1 ?"));
    }
    
    @Test
    void assertJobPausedWithoutTriggerStaysPausedWhenScheduleIsAddedAgain() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").build());
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).build());
        jobScheduleController.pauseJob();
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(100L).build());
        assertTrue(jobScheduleController.isPaused());
        assertExecutionCountStays(0);
        executionRelease.countDown();
        jobScheduleController.resumeJob();
        awaitExecutionCountAtLeast(1);
    }
    
    @Test
    void assertJobResumedWithoutTriggerExecutesWhenScheduleIsAddedAgain() throws SchedulerException {
        executionRelease.countDown();
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ?").build());
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).build());
        jobScheduleController.pauseJob();
        jobScheduleController.resumeJob();
        assertThat(scheduler.getTrigger(TRIGGER_KEY), is(nullValue()));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder(JOB_NAME, 1).fixedRateMillis(100L).build());
        assertFalse(jobScheduleController.isPaused());
        awaitExecutionCountAtLeast(2);
    }
    
    private void awaitExecutionCountAtLeast(final int expected) {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> executionCount.get() >= expected);
    }
    
    private void assertExecutionCountStays(final int expected) {
        Awaitility.await().during(500L, TimeUnit.MILLISECONDS).atMost(2L, TimeUnit.SECONDS).until(() -> expected == executionCount.get());
    }
    
    private String cronFiringOnceAt(final long epochMillis) {
        ZonedDateTime time = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault());
        return String.format(Locale.ROOT, "%d %d %d %d %d ? %d", time.getSecond(), time.getMinute(), time.getHour(), time.getDayOfMonth(), time.getMonthValue(), time.getYear());
    }
    
    public static final class RecordingJob implements Job {
        
        @Override
        public void execute(final JobExecutionContext context) {
            JobDataMap jobDataMap = context.getMergedJobDataMap();
            ((AtomicInteger) jobDataMap.get(EXECUTION_COUNT_KEY)).incrementAndGet();
            try {
                ((CountDownLatch) jobDataMap.get(EXECUTION_RELEASE_KEY)).await(10L, TimeUnit.SECONDS);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
