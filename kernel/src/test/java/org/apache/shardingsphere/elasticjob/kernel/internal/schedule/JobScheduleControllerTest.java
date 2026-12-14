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

import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.CronScheduleBuilder;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.ScheduleBuilder;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.triggers.CronTriggerImpl;
import org.quartz.impl.triggers.SimpleTriggerImpl;
import org.quartz.listeners.TriggerListenerSupport;
import org.quartz.simpl.SimpleThreadPool;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobScheduleControllerTest {
    
    private static final int QUEUED_MANUAL_TRIGGER_COUNT = 5000;
    
    private static final String EXECUTION_COUNT_KEY = "executionCount";
    
    private static final String FIRST_EXECUTION_STARTED_LATCH_KEY = "firstExecutionStartedLatch";
    
    private static final String FIRST_EXECUTION_RELEASE_LATCH_KEY = "firstExecutionReleaseLatch";
    
    @Mock
    private Scheduler scheduler;
    
    @Mock
    private JobDetail jobDetail;
    
    private JobScheduleController jobScheduleController;
    
    @BeforeEach
    void setUp() {
        jobScheduleController = new JobScheduleController(scheduler, jobDetail, "test_job_Trigger");
    }
    
    @Test
    void assertIsPausedFailure() {
        assertThrows(JobSystemException.class, () -> {
            doThrow(SchedulerException.class).when(scheduler).getTriggerState(new TriggerKey("test_job_Trigger"));
            ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
            try {
                jobScheduleController.isPaused();
            } finally {
                verify(scheduler).getTriggerState(new TriggerKey("test_job_Trigger"));
            }
        });
    }
    
    @Test
    void assertIsPausedIfTriggerStateIsNormal() throws SchedulerException {
        when(scheduler.getTriggerState(new TriggerKey("test_job_Trigger"))).thenReturn(Trigger.TriggerState.NORMAL);
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        assertFalse(jobScheduleController.isPaused());
    }
    
    @Test
    void assertIsPausedIfTriggerStateIsPaused() throws SchedulerException {
        when(scheduler.getTriggerState(new TriggerKey("test_job_Trigger"))).thenReturn(Trigger.TriggerState.PAUSED);
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        assertTrue(jobScheduleController.isPaused());
    }
    
    @Test
    void assertIsPauseJobIfShutdown() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(true);
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        assertFalse(jobScheduleController.isPaused());
    }
    
    @Test
    void assertPauseJobIfShutdown() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(true);
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.pauseJob();
        verify(scheduler, times(0)).pauseAll();
    }
    
    @Test
    void assertPauseJobFailure() {
        assertThrows(JobSystemException.class, () -> {
            doThrow(SchedulerException.class).when(scheduler).pauseAll();
            ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
            try {
                jobScheduleController.pauseJob();
            } finally {
                verify(scheduler).pauseAll();
            }
        });
    }
    
    @Test
    void assertPauseJobSuccess() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.pauseJob();
        verify(scheduler).pauseAll();
    }
    
    @Test
    void assertResumeJobIfShutdown() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(true);
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.resumeJob();
        verify(scheduler, times(0)).resumeAll();
    }
    
    @Test
    void assertResumeJobFailure() {
        assertThrows(JobSystemException.class, () -> {
            doThrow(SchedulerException.class).when(scheduler).resumeAll();
            ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
            try {
                jobScheduleController.resumeJob();
            } finally {
                verify(scheduler).resumeAll();
            }
        });
    }
    
    @Test
    void assertResumeJobSuccess() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.resumeJob();
        verify(scheduler).resumeAll();
    }
    
    @Test
    void assertTriggerJobIfShutdown() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(true);
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        ReflectionUtils.setFieldValue(jobScheduleController, "jobDetail", jobDetail);
        jobScheduleController.triggerJob();
        verify(jobDetail, times(0)).getKey();
        verify(scheduler, times(0)).scheduleJob(any(Trigger.class));
    }
    
    @Test
    void assertTriggerJobFailure() {
        assertThrows(JobSystemException.class, () -> {
            JobKey jobKey = new JobKey("test_job");
            when(jobDetail.getKey()).thenReturn(jobKey);
            when(scheduler.checkExists(jobKey)).thenReturn(true);
            doThrow(SchedulerException.class).when(scheduler).scheduleJob(any(Trigger.class));
            ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
            ReflectionUtils.setFieldValue(jobScheduleController, "jobDetail", jobDetail);
            try {
                jobScheduleController.triggerJob();
            } finally {
                verify(jobDetail, times(2)).getKey();
                verify(scheduler).scheduleJob(any(Trigger.class));
            }
        });
    }
    
    @Test
    void assertTriggerJobSuccess() throws SchedulerException {
        JobKey jobKey = new JobKey("test_job");
        when(jobDetail.getKey()).thenReturn(jobKey);
        when(scheduler.checkExists(any(JobKey.class))).thenReturn(true);
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        ReflectionUtils.setFieldValue(jobScheduleController, "jobDetail", jobDetail);
        jobScheduleController.triggerJob();
        verify(jobDetail, times(2)).getKey();
        final ArgumentCaptor<Trigger> triggerCaptor = ArgumentCaptor.forClass(Trigger.class);
        verify(scheduler).scheduleJob(triggerCaptor.capture());
        assertThat(triggerCaptor.getValue().getJobKey(), is(jobKey));
        assertThat(triggerCaptor.getValue().getKey(), not(TriggerKey.triggerKey("test_job_Trigger")));
        assertThat(triggerCaptor.getValue().getMisfireInstruction(), is(Trigger.MISFIRE_INSTRUCTION_IGNORE_MISFIRE_POLICY));
    }
    
    @Test
    void assertTriggerOneOffJobSuccess() throws SchedulerException {
        JobKey jobKey = new JobKey("test_job");
        when(jobDetail.getKey()).thenReturn(jobKey);
        when(scheduler.checkExists(jobDetail.getKey())).thenReturn(false);
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        ReflectionUtils.setFieldValue(jobScheduleController, "jobDetail", jobDetail);
        jobScheduleController.triggerJob();
        verify(jobDetail, times(2)).getKey();
        final ArgumentCaptor<Trigger> triggerCaptor = ArgumentCaptor.forClass(Trigger.class);
        verify(scheduler).scheduleJob(eq(jobDetail), triggerCaptor.capture());
        assertThat(triggerCaptor.getValue().getKey(), is(TriggerKey.triggerKey("test_job_Trigger")));
        assertThat(triggerCaptor.getValue().getMisfireInstruction(), is(Trigger.MISFIRE_INSTRUCTION_IGNORE_MISFIRE_POLICY));
        verify(scheduler).start();
    }
    
    @Test
    void assertTriggerJobRepeatedlyWhileWorkerThreadIsBusy() throws SchedulerException, InterruptedException {
        final AtomicInteger executionCount = new AtomicInteger();
        final AtomicInteger misfireCount = new AtomicInteger();
        final CountDownLatch firstExecutionStartedLatch = new CountDownLatch(1);
        final CountDownLatch firstExecutionReleaseLatch = new CountDownLatch(1);
        final JobDetail realJobDetail = JobBuilder.newJob(BlockingFirstExecutionJob.class).withIdentity("test_job").build();
        realJobDetail.getJobDataMap().put(EXECUTION_COUNT_KEY, executionCount);
        realJobDetail.getJobDataMap().put(FIRST_EXECUTION_STARTED_LATCH_KEY, firstExecutionStartedLatch);
        realJobDetail.getJobDataMap().put(FIRST_EXECUTION_RELEASE_LATCH_KEY, firstExecutionReleaseLatch);
        final Scheduler realScheduler = createRealScheduler();
        realScheduler.getListenerManager().addTriggerListener(new MisfireCountingTriggerListener(misfireCount));
        final JobScheduleController realJobScheduleController = new JobScheduleController(realScheduler, realJobDetail, "test_job_Trigger");
        try {
            realJobScheduleController.triggerJob();
            assertTrue(firstExecutionStartedLatch.await(10L, TimeUnit.SECONDS));
            for (int i = 0; i < QUEUED_MANUAL_TRIGGER_COUNT; i++) {
                realJobScheduleController.triggerJob();
            }
            firstExecutionReleaseLatch.countDown();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> executionCount.get() > 1);
            assertFalse(assertTimeoutPreemptively(Duration.ofSeconds(5L), realJobScheduleController::isPaused));
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> QUEUED_MANUAL_TRIGGER_COUNT + 1 == executionCount.get());
            assertThat(misfireCount.get(), is(0));
        } finally {
            firstExecutionReleaseLatch.countDown();
            realScheduler.shutdown();
        }
    }
    
    @Test
    void assertShutdownIfIdleWaitsForRunningExecution() throws SchedulerException, InterruptedException {
        final CountDownLatch executionStartedLatch = new CountDownLatch(1);
        final CountDownLatch executionReleaseLatch = new CountDownLatch(1);
        final Scheduler realScheduler = createRealScheduler();
        final JobScheduleController realJobScheduleController =
                new JobScheduleController(realScheduler, createBlockingJobDetail(new AtomicInteger(), executionStartedLatch, executionReleaseLatch), "test_job_Trigger");
        final AtomicInteger beforeShutdownCount = new AtomicInteger();
        try {
            realJobScheduleController.triggerJob();
            assertTrue(executionStartedLatch.await(10L, TimeUnit.SECONDS));
            assertFalse(realJobScheduleController.shutdownIfIdle(beforeShutdownCount::incrementAndGet));
            assertFalse(realScheduler.isShutdown());
            assertThat(beforeShutdownCount.get(), is(0));
            executionReleaseLatch.countDown();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> realJobScheduleController.shutdownIfIdle(beforeShutdownCount::incrementAndGet));
            assertTrue(realScheduler.isShutdown());
            assertTrue(realJobScheduleController.shutdownIfIdle(beforeShutdownCount::incrementAndGet));
            assertThat(beforeShutdownCount.get(), is(1));
        } finally {
            executionReleaseLatch.countDown();
            realScheduler.shutdown();
        }
    }
    
    @Test
    void assertShutdownIfIdleWaitsForQueuedExecution() throws SchedulerException {
        final AtomicInteger executionCount = new AtomicInteger();
        final Scheduler realScheduler = createRealScheduler();
        final JobScheduleController realJobScheduleController =
                new JobScheduleController(realScheduler, createBlockingJobDetail(executionCount, new CountDownLatch(1), new CountDownLatch(0)), "test_job_Trigger");
        try {
            realJobScheduleController.pauseJob();
            realJobScheduleController.triggerJob();
            assertFalse(realJobScheduleController.shutdownIfIdle(() -> {
            }));
            realJobScheduleController.resumeJob();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> realJobScheduleController.shutdownIfIdle(() -> {
            }));
            assertThat(executionCount.get(), is(1));
        } finally {
            realScheduler.shutdown();
        }
    }
    
    @Test
    void assertShutdownIfIdleWhenLastFireTimeIsMissed() throws SchedulerException {
        final Scheduler realScheduler = createRealScheduler();
        final JobDetail realJobDetail = createBlockingJobDetail(new AtomicInteger(), new CountDownLatch(1), new CountDownLatch(0));
        final JobScheduleController realJobScheduleController = new JobScheduleController(realScheduler, realJobDetail, "test_job_Trigger");
        try {
            LocalDateTime fireTime = LocalDateTime.now().plusSeconds(2L);
            realScheduler.scheduleJob(realJobDetail, createTrigger(CronScheduleBuilder.cronSchedule(String.format("%d %d %d %d %d ? %d",
                    fireTime.getSecond(), fireTime.getMinute(), fireTime.getHour(), fireTime.getDayOfMonth(), fireTime.getMonthValue(), fireTime.getYear()))
                    .withMisfireHandlingInstructionDoNothing()));
            realScheduler.start();
            realJobScheduleController.pauseJob();
            assertTrue(realJobScheduleController.hasFireTimeLeft());
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> LocalDateTime.now().isAfter(fireTime.plusSeconds(1L)));
            realJobScheduleController.resumeJob();
            assertThat(realScheduler.getTriggerState(TriggerKey.triggerKey("test_job_Trigger")), is(Trigger.TriggerState.COMPLETE));
            assertFalse(realJobScheduleController.hasFireTimeLeft());
            assertTrue(realJobScheduleController.shutdownIfIdle(() -> {
            }));
        } finally {
            realScheduler.shutdown();
        }
    }
    
    @Test
    void assertHasFireTimeLeftOfRepeatingScheduleOnly() throws SchedulerException {
        final Scheduler realScheduler = createRealScheduler();
        final JobDetail realJobDetail = createBlockingJobDetail(new AtomicInteger(), new CountDownLatch(1), new CountDownLatch(0));
        final JobScheduleController realJobScheduleController = new JobScheduleController(realScheduler, realJobDetail, "test_job_Trigger");
        final TriggerKey triggerKey = TriggerKey.triggerKey("test_job_Trigger");
        try {
            assertFalse(realJobScheduleController.hasFireTimeLeft());
            realScheduler.scheduleJob(realJobDetail, createTrigger(SimpleScheduleBuilder.simpleSchedule()));
            assertFalse(realJobScheduleController.hasFireTimeLeft());
            realScheduler.rescheduleJob(triggerKey, createTrigger(CronScheduleBuilder.cronSchedule("0 0 0 1 1 ? 2099")));
            assertTrue(realJobScheduleController.hasFireTimeLeft());
            realScheduler.rescheduleJob(triggerKey, createTrigger(SimpleScheduleBuilder.repeatSecondlyForever()));
            assertTrue(realJobScheduleController.hasFireTimeLeft());
            realJobScheduleController.shutdown();
            assertFalse(realJobScheduleController.hasFireTimeLeft());
        } finally {
            realScheduler.shutdown();
        }
    }
    
    @Test
    void assertShutdownIfIdleWaitsForExecutionAssignment() throws SchedulerException, InterruptedException {
        final Scheduler realScheduler = createRealScheduler();
        // shutdownIfIdle waits for the assignment in progress, which triggers the job once it is released.
        // The job stays blocked until the check, so its triggered execution has not completed when shutdownIfIdle checks.
        final CountDownLatch jobReleaseLatch = new CountDownLatch(1);
        final JobScheduleController realJobScheduleController =
                new JobScheduleController(realScheduler, createBlockingJobDetail(new AtomicInteger(), new CountDownLatch(1), jobReleaseLatch), "test_job_Trigger");
        final CountDownLatch assignmentStartedLatch = new CountDownLatch(1);
        final CountDownLatch assignmentReleaseLatch = new CountDownLatch(1);
        final AtomicBoolean shutDown = new AtomicBoolean(true);
        final Thread assignmentThread = new Thread(() -> realJobScheduleController.assignExecution(() -> {
            assignmentStartedLatch.countDown();
            awaitQuietly(assignmentReleaseLatch);
            realJobScheduleController.pauseJob();
            realJobScheduleController.triggerJob();
        }));
        final Thread shutdownThread = new Thread(() -> shutDown.set(realJobScheduleController.shutdownIfIdle(() -> {
        })));
        try {
            assignmentThread.start();
            assertTrue(assignmentStartedLatch.await(10L, TimeUnit.SECONDS));
            shutdownThread.start();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.BLOCKED == shutdownThread.getState());
            assignmentReleaseLatch.countDown();
            shutdownThread.join(10000L);
            assertFalse(shutDown.get());
            assertFalse(realScheduler.isShutdown());
        } finally {
            assignmentReleaseLatch.countDown();
            jobReleaseLatch.countDown();
            realScheduler.shutdown();
        }
    }
    
    @Test
    void assertAssignExecution() {
        final AtomicInteger assignmentCount = new AtomicInteger();
        jobScheduleController.assignExecution(assignmentCount::incrementAndGet);
        assertThat(assignmentCount.get(), is(1));
    }
    
    @Test
    void assertDoNotAssignExecutionIfShutdown() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(true);
        final AtomicInteger assignmentCount = new AtomicInteger();
        jobScheduleController.assignExecution(assignmentCount::incrementAndGet);
        assertThat(assignmentCount.get(), is(0));
    }
    
    private JobDetail createBlockingJobDetail(final AtomicInteger executionCount, final CountDownLatch executionStartedLatch, final CountDownLatch executionReleaseLatch) {
        final JobDetail result = JobBuilder.newJob(BlockingFirstExecutionJob.class).withIdentity("test_job").build();
        result.getJobDataMap().put(EXECUTION_COUNT_KEY, executionCount);
        result.getJobDataMap().put(FIRST_EXECUTION_STARTED_LATCH_KEY, executionStartedLatch);
        result.getJobDataMap().put(FIRST_EXECUTION_RELEASE_LATCH_KEY, executionReleaseLatch);
        return result;
    }
    
    private Trigger createTrigger(final ScheduleBuilder<?> scheduleBuilder) {
        return TriggerBuilder.newTrigger().withIdentity("test_job_Trigger").withSchedule(scheduleBuilder).build();
    }
    
    private void awaitQuietly(final CountDownLatch latch) {
        try {
            latch.await(10L, TimeUnit.SECONDS);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
    
    private Scheduler createRealScheduler() throws SchedulerException {
        final Properties props = new Properties();
        props.put("org.quartz.threadPool.class", SimpleThreadPool.class.getName());
        props.put("org.quartz.threadPool.threadCount", "1");
        props.put("org.quartz.scheduler.instanceName", "JobScheduleControllerTest_" + UUID.randomUUID());
        props.put("org.quartz.jobStore.misfireThreshold", "1");
        final StdSchedulerFactory factory = new StdSchedulerFactory();
        factory.initialize(props);
        return factory.getScheduler();
    }
    
    @Test
    void assertShutdownJobIfShutdown() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        when(scheduler.isShutdown()).thenReturn(true);
        jobScheduleController.shutdown();
        verify(scheduler, times(0)).shutdown();
    }
    
    @Test
    void assertShutdownFailure() {
        assertThrows(JobSystemException.class, () -> {
            doThrow(SchedulerException.class).when(scheduler).shutdown(false);
            ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
            try {
                jobScheduleController.shutdown();
            } finally {
                verify(scheduler).shutdown(false);
            }
        });
    }
    
    @Test
    void assertShutdownSuccess() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.shutdown();
        verify(scheduler).shutdown(false);
    }
    
    @Test
    void assertRescheduleJobIfShutdown() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        when(scheduler.isShutdown()).thenReturn(true);
        jobScheduleController.rescheduleJob("0/1 * * * * ?", null);
        verify(scheduler, times(0)).rescheduleJob(eq(TriggerKey.triggerKey("test_job_Trigger")), any());
    }
    
    @Test
    void assertRescheduleJobFailure() {
        assertThrows(JobSystemException.class, () -> {
            when(scheduler.getTrigger(TriggerKey.triggerKey("test_job_Trigger"))).thenReturn(new CronTriggerImpl());
            doThrow(SchedulerException.class).when(scheduler).rescheduleJob(eq(TriggerKey.triggerKey("test_job_Trigger")), any());
            ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
            try {
                jobScheduleController.rescheduleJob("0/1 * * * * ?", null);
            } finally {
                verify(scheduler).rescheduleJob(eq(TriggerKey.triggerKey("test_job_Trigger")), any());
            }
        });
    }
    
    @Test
    void assertRescheduleJobSuccess() throws SchedulerException {
        when(scheduler.getTrigger(TriggerKey.triggerKey("test_job_Trigger"))).thenReturn(new CronTriggerImpl());
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.rescheduleJob("0/1 * * * * ?", null);
        verify(scheduler).rescheduleJob(eq(TriggerKey.triggerKey("test_job_Trigger")), any());
    }
    
    @Test
    void assertRescheduleJobWhenTriggerIsNull() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.rescheduleJob("0/1 * * * * ?", null);
        verify(scheduler, times(0)).rescheduleJob(eq(TriggerKey.triggerKey("test_job_Trigger")), any());
    }
    
    @Test
    void assertRescheduleJobIfShutdownForOneOffJob() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        when(scheduler.isShutdown()).thenReturn(true);
        jobScheduleController.rescheduleJob();
        verify(scheduler, times(0)).rescheduleJob(eq(TriggerKey.triggerKey("test_job_Trigger")), any());
    }
    
    @Test
    void assertRescheduleJobFailureForOneOffJob() {
        assertThrows(JobSystemException.class, () -> {
            when(scheduler.getTrigger(TriggerKey.triggerKey("test_job_Trigger"))).thenReturn(new SimpleTriggerImpl());
            doThrow(SchedulerException.class).when(scheduler).rescheduleJob(eq(TriggerKey.triggerKey("test_job_Trigger")), any());
            ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
            try {
                jobScheduleController.rescheduleJob();
            } finally {
                verify(scheduler).rescheduleJob(eq(TriggerKey.triggerKey("test_job_Trigger")), any());
            }
        });
    }
    
    @Test
    void assertRescheduleJobSuccessForOneOffJob() throws SchedulerException {
        when(scheduler.getTrigger(TriggerKey.triggerKey("test_job_Trigger"))).thenReturn(new SimpleTriggerImpl());
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.rescheduleJob();
        final ArgumentCaptor<Trigger> triggerCaptor = ArgumentCaptor.forClass(Trigger.class);
        verify(scheduler).rescheduleJob(eq(TriggerKey.triggerKey("test_job_Trigger")), triggerCaptor.capture());
        assertThat(triggerCaptor.getValue().getMisfireInstruction(), is(Trigger.MISFIRE_INSTRUCTION_IGNORE_MISFIRE_POLICY));
    }
    
    @Test
    void assertRescheduleJobWhenTriggerIsNullForOneOffJob() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.rescheduleJob();
        verify(scheduler, times(0)).rescheduleJob(eq(TriggerKey.triggerKey("test_job_Trigger")), any());
    }
    
    public static final class BlockingFirstExecutionJob implements Job {
        
        @Override
        public void execute(final JobExecutionContext context) throws JobExecutionException {
            final JobDataMap jobDataMap = context.getMergedJobDataMap();
            ((AtomicInteger) jobDataMap.get(EXECUTION_COUNT_KEY)).incrementAndGet();
            ((CountDownLatch) jobDataMap.get(FIRST_EXECUTION_STARTED_LATCH_KEY)).countDown();
            try {
                ((CountDownLatch) jobDataMap.get(FIRST_EXECUTION_RELEASE_LATCH_KEY)).await();
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new JobExecutionException(ex);
            }
        }
    }
    
    @RequiredArgsConstructor
    private static final class MisfireCountingTriggerListener extends TriggerListenerSupport {
        
        private final AtomicInteger misfireCount;
        
        @Override
        public String getName() {
            return "MisfireCountingTriggerListener";
        }
        
        @Override
        public void triggerMisfired(final Trigger trigger) {
            misfireCount.incrementAndGet();
        }
    }
}
