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
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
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
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.triggers.SimpleTriggerImpl;
import org.quartz.listeners.TriggerListenerSupport;
import org.quartz.simpl.SimpleThreadPool;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobScheduleControllerTest {
    
    private static final TriggerKey TRIGGER_KEY = TriggerKey.triggerKey("test_job_Trigger");
    
    private static final int QUEUED_MANUAL_TRIGGER_COUNT = 5000;
    
    private static final String EXECUTION_COUNT_KEY = "executionCount";
    
    private static final String FIRST_EXECUTION_STARTED_LATCH_KEY = "firstExecutionStartedLatch";
    
    private static final String FIRST_EXECUTION_RELEASE_LATCH_KEY = "firstExecutionReleaseLatch";
    
    private static final String CONTROLLER_KEY = "controller";
    
    private static final String SHUTDOWN_RETURNED_LATCH_KEY = "shutdownReturnedLatch";
    
    @Mock
    private Scheduler scheduler;
    
    @Mock
    private JobDetail jobDetail;
    
    @Captor
    private ArgumentCaptor<Set<Trigger>> scheduledTriggersCaptor;
    
    private JobScheduleController jobScheduleController;
    
    @BeforeEach
    void setUp() {
        jobScheduleController = new JobScheduleController(scheduler, jobDetail, "test_job_Trigger");
    }
    
    @Test
    void assertDefaultCallbacksOfNewControllerDoNothing() {
        // A controller which no scheduler has set up has nothing to start, replay or shut down, and it is not shut down by calling them.
        assertDoesNotThrow(jobScheduleController::startListeners);
        assertDoesNotThrow(jobScheduleController::replayListenersState);
        assertDoesNotThrow(jobScheduleController::shutdownOwner);
        assertFalse(jobScheduleController.isShutdownStarted());
        assertFalse(jobScheduleController.isSuperseded());
        verifyNoInteractions(scheduler, jobDetail);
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
    void assertResumeJobKeepsPauseOnRequest() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.pauseJobOnRequest();
        jobScheduleController.pauseJob();
        jobScheduleController.resumeJob();
        verify(scheduler, never()).resumeAll();
        jobScheduleController.resumeJobOnRequest();
        verify(scheduler).resumeAll();
    }
    
    @Test
    void assertTriggerJobFailure() {
        assertThrows(JobSystemException.class, () -> {
            when(jobDetail.getKey()).thenReturn(new JobKey("test_job"));
            doThrow(SchedulerException.class).when(scheduler).scheduleJob(any(JobDetail.class), anySet(), eq(true));
            ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
            ReflectionUtils.setFieldValue(jobScheduleController, "jobDetail", jobDetail);
            jobScheduleController.triggerJob();
        });
    }
    
    @SuppressWarnings("unchecked")
    @Test
    void assertTriggerJobSuccess() throws SchedulerException {
        JobKey jobKey = new JobKey("test_job");
        when(jobDetail.getKey()).thenReturn(jobKey);
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        ReflectionUtils.setFieldValue(jobScheduleController, "jobDetail", jobDetail);
        jobScheduleController.triggerJob();
        final ArgumentCaptor<Set<Trigger>> triggersCaptor = ArgumentCaptor.forClass(Set.class);
        verify(scheduler).scheduleJob(eq(jobDetail), triggersCaptor.capture(), eq(true));
        Trigger actual = triggersCaptor.getValue().iterator().next();
        assertThat(actual.getJobKey(), is(jobKey));
        assertThat(actual.getKey(), not(TRIGGER_KEY));
        assertThat(actual.getMisfireInstruction(), is(Trigger.MISFIRE_INSTRUCTION_IGNORE_MISFIRE_POLICY));
        assertFalse(actual.getJobDataMap().getBoolean(JobScheduleController.MANUAL_TRIGGERED_DATA_MAP_KEY));
        verify(scheduler).start();
    }
    
    @Test
    void assertTriggerJobPassesManualTriggeredToLiteJob() throws SchedulerException {
        ElasticJobExecutor jobExecutor = mock(ElasticJobExecutor.class);
        JobDetail realJobDetail = JobBuilder.newJob(LiteJob.class).withIdentity("test_job").build();
        realJobDetail.getJobDataMap().put(JobScheduleController.JOB_EXECUTOR_DATA_MAP_KEY, jobExecutor);
        Scheduler realScheduler = createRealScheduler();
        JobScheduleController realJobScheduleController = new JobScheduleController(realScheduler, realJobDetail, "test_job_Trigger");
        try {
            realJobScheduleController.triggerJob(true);
            verify(jobExecutor, timeout(10000L)).executeManually();
            realJobScheduleController.triggerJob();
            verify(jobExecutor, timeout(10000L)).execute();
            realJobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
            verify(jobExecutor, timeout(10000L).atLeast(2)).execute();
            verify(jobExecutor, times(1)).executeManually();
        } finally {
            realScheduler.shutdown();
        }
    }
    
    @Test
    void assertTriggerJobRightAfterPreviousExecution() throws SchedulerException, InterruptedException {
        Semaphore executions = new Semaphore(0);
        JobDetail realJobDetail = JobBuilder.newJob(ReleasingJob.class).withIdentity("test_job").build();
        realJobDetail.getJobDataMap().put("executions", executions);
        Scheduler realScheduler = createRealScheduler();
        JobScheduleController realJobScheduleController = new JobScheduleController(realScheduler, realJobDetail, "test_job_Trigger");
        try {
            for (int i = 0; i < 1000; i++) {
                realJobScheduleController.triggerJob();
                assertTrue(executions.tryAcquire(30L, TimeUnit.SECONDS));
            }
        } finally {
            realScheduler.shutdown();
        }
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
            // The manual trigger is created after the pause, so it is paused only if the pause covers the trigger group, otherwise it may fire before the check.
            List<? extends Trigger> manualTriggers = realScheduler.getTriggersOfJob(JobKey.jobKey("test_job"));
            assertThat(manualTriggers.size(), is(1));
            assertThat(realScheduler.getTriggerState(manualTriggers.get(0).getKey()), is(Trigger.TriggerState.PAUSED));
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
            realScheduler.scheduleJob(realJobDetail, createTrigger(CronScheduleBuilder.cronSchedule(String.format(Locale.ROOT, "%d %d %d %d %d ? %d",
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
    
    // The task and the shutdown call the registry center, which may report a connection state on a thread which the registry center waits for, and pause the job.
    @Test
    @Timeout(30)
    void assertShutdownIfIdleDoesNotHoldLockWhileItShutsDown() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        AtomicBoolean waitedInTask = new AtomicBoolean(true);
        AtomicBoolean waitedInShutdown = new AtomicBoolean(true);
        doAnswer(invocation -> {
            waitedInShutdown.set(isWaitingForController());
            return null;
        }).when(scheduler).shutdown(false);
        assertTrue(jobScheduleController.shutdownIfIdle(() -> waitedInTask.set(isWaitingForController())));
        assertFalse(waitedInTask.get());
        assertFalse(waitedInShutdown.get());
        verify(scheduler).shutdown(false);
        verify(scheduler, never()).pauseAll();
        verify(scheduler, never()).resumeAll();
        verify(scheduler, never()).triggerJob(any());
    }
    
    private boolean isWaitingForController() {
        Thread caller = new Thread(() -> {
            jobScheduleController.triggerJob();
            jobScheduleController.pauseJob();
            jobScheduleController.resumeJob();
        });
        caller.setDaemon(true);
        caller.start();
        try {
            caller.join(5000L);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return caller.isAlive();
    }
    
    @Test
    void assertShutdownIfIdleKeepsJobWhenTaskFails() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        assertThrows(IllegalStateException.class, () -> jobScheduleController.shutdownIfIdle(() -> {
            throw new IllegalStateException("The task fails.");
        }));
        assertFalse(jobScheduleController.isShutdownStarted());
        jobScheduleController.pauseJob();
        verify(scheduler).pauseAll();
        verify(scheduler, never()).shutdown(false);
    }
    
    // A shutdown which returned meanwhile would remove the data of the job before the task has written it.
    @Test
    @Timeout(30)
    void assertShutdownReturnsOnlyAfterTaskOfShutdownIfIdle() throws InterruptedException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        CountDownLatch taskStarted = new CountDownLatch(1);
        CountDownLatch taskReleased = new CountDownLatch(1);
        Thread idleShutdown = new Thread(() -> jobScheduleController.shutdownIfIdle(() -> {
            taskStarted.countDown();
            awaitQuietly(taskReleased);
        }));
        Thread shutdown = new Thread(jobScheduleController::shutdown);
        try {
            idleShutdown.start();
            assertTrue(taskStarted.await(10L, TimeUnit.SECONDS));
            shutdown.start();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.WAITING == shutdown.getState());
        } finally {
            taskReleased.countDown();
            idleShutdown.join(10000L);
            shutdown.join(10000L);
        }
        assertFalse(shutdown.isAlive());
    }
    
    // The shutdown in progress may wait for an execution which assigns another one, so it is not waited for while the assignment lock is held.
    @Test
    @Timeout(30)
    void assertShutdownIfIdleDoesNotWaitForShutdownInProgress() throws SchedulerException, InterruptedException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        CountDownLatch shuttingDown = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        doAnswer(invocation -> {
            shuttingDown.countDown();
            awaitQuietly(released);
            return null;
        }).when(scheduler).shutdown(true);
        Thread shutdown = new Thread(() -> jobScheduleController.shutdown(true));
        AtomicInteger taskCount = new AtomicInteger();
        try {
            shutdown.start();
            assertTrue(shuttingDown.await(10L, TimeUnit.SECONDS));
            assertFalse(jobScheduleController.shutdownIfIdle(taskCount::incrementAndGet));
        } finally {
            released.countDown();
            shutdown.join(10000L);
        }
        assertThat(taskCount.get(), is(0));
    }
    
    @Test
    @Timeout(30)
    void assertShutdownIfIdleDoesNotKeepShutdownLockWhenTaskFails() throws SchedulerException, InterruptedException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        assertThrows(IllegalStateException.class, () -> jobScheduleController.shutdownIfIdle(() -> {
            throw new IllegalStateException("The task fails.");
        }));
        Thread shutdown = new Thread(jobScheduleController::shutdown);
        shutdown.setDaemon(true);
        shutdown.start();
        shutdown.join(10000L);
        assertFalse(shutdown.isAlive());
        verify(scheduler).shutdown(false);
    }
    
    @Test
    void assertInterruptRunningItems() {
        ElasticJobExecutor jobExecutor = mock(ElasticJobExecutor.class);
        JobDataMap jobDataMap = new JobDataMap();
        jobDataMap.put(JobScheduleController.JOB_EXECUTOR_DATA_MAP_KEY, jobExecutor);
        when(jobDetail.getJobDataMap()).thenReturn(jobDataMap);
        jobScheduleController.interruptRunningItems();
        verify(jobExecutor).interruptRunningItems();
    }
    
    @Test
    void assertInterruptRunningItemsWithoutJobExecutor() {
        when(jobDetail.getJobDataMap()).thenReturn(new JobDataMap());
        assertDoesNotThrow(() -> jobScheduleController.interruptRunningItems());
        verify(jobDetail).getJobDataMap();
    }
    
    @Test
    void assertInterruptRunningItemsWithOtherValueOfJobExecutorKey() {
        JobDataMap jobDataMap = new JobDataMap();
        jobDataMap.put(JobScheduleController.JOB_EXECUTOR_DATA_MAP_KEY, "not a job executor");
        when(jobDetail.getJobDataMap()).thenReturn(jobDataMap);
        assertDoesNotThrow(() -> jobScheduleController.interruptRunningItems());
        verify(jobDetail).getJobDataMap();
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
    
    @Test
    void assertShutdownFromOwnExecutionDoesNotWaitForWorkerThread() throws SchedulerException, InterruptedException {
        final Scheduler realScheduler = createRealScheduler();
        final CountDownLatch shutdownReturned = new CountDownLatch(1);
        final JobDetail realJobDetail = JobBuilder.newJob(ShutdownOwnSchedulerJob.class).withIdentity("test_job").build();
        final JobScheduleController realJobScheduleController = new JobScheduleController(realScheduler, realJobDetail, "test_job_Trigger");
        realJobDetail.getJobDataMap().put(CONTROLLER_KEY, realJobScheduleController);
        realJobDetail.getJobDataMap().put(SHUTDOWN_RETURNED_LATCH_KEY, shutdownReturned);
        try {
            realJobScheduleController.triggerJob();
            // The execution runs on the only worker thread of the scheduler, and it shuts the scheduler down without waiting for jobs. Quartz does not wait for the
            // worker which calls it, so the shutdown returns, the execution completes, and the scheduler is shut down.
            assertTrue(shutdownReturned.await(10L, TimeUnit.SECONDS), "The shutdown from the worker thread did not return.");
            assertTrue(realScheduler.isShutdown());
        } finally {
            realScheduler.shutdown();
        }
    }
    
    @Test
    void assertHasNoFireTimeLeftOnceSchedulerIsShutDown() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        when(scheduler.isShutdown()).thenReturn(true);
        assertFalse(jobScheduleController.hasFireTimeLeft());
        verify(scheduler, never()).getTrigger(any(TriggerKey.class));
    }
    
    @Test
    void assertScheduleJobDoesNothingOnceShutdownHasStarted() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        jobScheduleController.shutdown();
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        assertFalse(jobScheduleController.hasFireTimeLeft());
        verify(scheduler).isShutdown();
        verify(scheduler).shutdown(false);
        verifyNoMoreInteractions(scheduler);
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
    void assertScheduleJobWithChangeNotifiedAfterConfigurationWasRead() throws SchedulerException {
        Scheduler realScheduler = createRealScheduler();
        JobScheduleController realJobScheduleController =
                new JobScheduleController(realScheduler, JobBuilder.newJob(BlockingFirstExecutionJob.class).withIdentity("test_job").build(), "test_job_Trigger");
        try {
            JobConfiguration rescheduledBeforeRead = realJobScheduleController.getRescheduledJobConfig();
            realJobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0 0 0 1 1 ? 2099").build());
            JobConfiguration createdWith = JobConfiguration.newBuilder("test_job", 3).cron("0 0 0 1 1 ? 2097").build();
            realJobScheduleController.scheduleJob(createdWith, JobConfiguration.newBuilder("test_job", 3).cron("0 0 0 1 1 ? 2098").build(), rescheduledBeforeRead);
            assertThat(((CronTrigger) realScheduler.getTrigger(TRIGGER_KEY)).getCronExpression(), is("0 0 0 1 1 ? 2099"));
        } finally {
            realScheduler.shutdown();
        }
    }
    
    @Test
    void assertScheduleJobKeepsScheduleIfStoredCronHasNoFireTimeLeft() throws SchedulerException {
        Scheduler realScheduler = createRealScheduler();
        JobScheduleController realJobScheduleController =
                new JobScheduleController(realScheduler, JobBuilder.newJob(BlockingFirstExecutionJob.class).withIdentity("test_job").build(), "test_job_Trigger");
        try {
            realJobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0 0 0 1 1 ? 2099").build(),
                    JobConfiguration.newBuilder("test_job", 3).cron("0 0 0 1 1 ? 2000").build(), null);
            assertThat(((CronTrigger) realScheduler.getTrigger(TRIGGER_KEY)).getCronExpression(), is("0 0 0 1 1 ? 2099"));
        } finally {
            realScheduler.shutdown();
        }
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
    void assertShutdownIsStartedBeforeSchedulerShutsDown() throws SchedulerException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        AtomicBoolean startedBeforeSchedulerShutdown = new AtomicBoolean();
        doAnswer(invocation -> {
            startedBeforeSchedulerShutdown.set(jobScheduleController.isShutdownStarted());
            return null;
        }).when(scheduler).shutdown(true);
        assertFalse(jobScheduleController.isShutdownStarted());
        jobScheduleController.shutdown(true);
        assertTrue(startedBeforeSchedulerShutdown.get());
    }
    
    // A graceful shutdown, such as the one when the JVM exits, waits for the running executions, which call the controller, for example to trigger a failover.
    @Test
    @Timeout(20)
    void assertCallsDoNotWaitForGracefulShutdown() throws SchedulerException, InterruptedException {
        ReflectionUtils.setFieldValue(jobScheduleController, "scheduler", scheduler);
        CountDownLatch shuttingDown = new CountDownLatch(1);
        CountDownLatch executionsReturned = new CountDownLatch(1);
        doAnswer(invocation -> {
            shuttingDown.countDown();
            executionsReturned.await();
            return null;
        }).when(scheduler).shutdown(true);
        Thread shutdown = new Thread(() -> jobScheduleController.shutdown(true));
        shutdown.start();
        try {
            assertTrue(shuttingDown.await(5L, TimeUnit.SECONDS));
            AtomicBoolean assigned = new AtomicBoolean();
            Thread caller = new Thread(() -> {
                jobScheduleController.triggerJob();
                jobScheduleController.pauseJob();
                jobScheduleController.resumeJob();
                jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
                jobScheduleController.assignExecution(() -> assigned.set(true));
            });
            caller.setDaemon(true);
            caller.start();
            caller.join(5000L);
            assertFalse(caller.isAlive());
            assertFalse(assigned.get());
        } finally {
            executionsReturned.countDown();
            shutdown.join(5000L);
        }
        assertFalse(shutdown.isAlive());
    }
    
    @Test
    void assertScheduleJobWithCron() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").timeZone("GMT+08:00").build());
        CronTrigger actual = captureScheduledTrigger(CronTrigger.class, 1).get(0);
        assertThat(actual.getKey(), is(TRIGGER_KEY));
        assertThat(actual.getCronExpression(), is("0/1 * * * * ?"));
        assertThat(actual.getTimeZone(), is(TimeZone.getTimeZone("GMT+08:00")));
        assertThat(actual.getMisfireInstruction(), is(CronTrigger.MISFIRE_INSTRUCTION_DO_NOTHING));
        verify(scheduler).start();
    }
    
    @Test
    void assertScheduleJobWithFixedRate() throws SchedulerException {
        long before = System.currentTimeMillis();
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).fixedRateMillis(500L).build());
        long after = System.currentTimeMillis();
        SimpleTrigger actual = captureScheduledTrigger(SimpleTrigger.class, 1).get(0);
        assertStartTimeIsNextMultipleOfFixedRate(actual, 500L, before, after);
        assertThat(actual.getKey(), is(TRIGGER_KEY));
        assertThat(actual.getRepeatInterval(), is(500L));
        assertThat(actual.getRepeatCount(), is(SimpleTrigger.REPEAT_INDEFINITELY));
        assertThat(actual.getMisfireInstruction(), is(SimpleTrigger.MISFIRE_INSTRUCTION_RESCHEDULE_NEXT_WITH_REMAINING_COUNT));
        verify(scheduler).start();
    }
    
    @ParameterizedTest
    @ValueSource(longs = {1L, 7L, 200L, 500L, 1000L, 70_000L, 90_000L, 3_600_000L})
    void assertFixedRateTriggerStartsAtMultipleOfFixedRate(final long fixedRateMillis) throws SchedulerException {
        long before = System.currentTimeMillis();
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).fixedRateMillis(fixedRateMillis).build());
        long after = System.currentTimeMillis();
        SimpleTriggerImpl actual = (SimpleTriggerImpl) captureScheduledTrigger(SimpleTrigger.class, 1).get(0);
        assertStartTimeIsNextMultipleOfFixedRate(actual, fixedRateMillis, before, after);
        long startTime = actual.getStartTime().getTime();
        assertThat(actual.computeFirstFireTime(null).getTime(), is(startTime));
        assertThat(actual.getFireTimeAfter(new Date(startTime)).getTime(), is(startTime + fixedRateMillis));
        assertThat(actual.getFireTimeAfter(new Date(startTime + 3 * fixedRateMillis + fixedRateMillis / 2)).getTime(), is(startTime + 4 * fixedRateMillis));
    }
    
    @Test
    void assertFixedRateTriggerFiresAtFutureMultipleOfFixedRateAfterMisfire() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).fixedRateMillis(500L).build());
        SimpleTriggerImpl actual = (SimpleTriggerImpl) captureScheduledTrigger(SimpleTrigger.class, 1).get(0);
        long alignedTimeInThePast = System.currentTimeMillis() / 500L * 500L - 10 * 500L;
        actual.setStartTime(new Date(alignedTimeInThePast));
        actual.computeFirstFireTime(null);
        long before = System.currentTimeMillis();
        actual.updateAfterMisfire(null);
        long nextFireTime = actual.getNextFireTime().getTime();
        assertThat(nextFireTime % 500L, is(0L));
        assertTrue(nextFireTime > before);
        assertTrue(nextFireTime <= System.currentTimeMillis() + 500L);
    }
    
    @Test
    void assertScheduleJobIfTriggerExists() throws SchedulerException {
        when(scheduler.checkExists(TRIGGER_KEY)).thenReturn(true);
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        verify(scheduler, times(0)).scheduleJob(any(JobDetail.class), anySet(), anyBoolean());
        verify(scheduler).start();
    }
    
    @Test
    void assertScheduleJobFailure() throws SchedulerException {
        doThrow(SchedulerException.class).when(scheduler).scheduleJob(any(JobDetail.class), anySet(), eq(true));
        assertThrows(JobSystemException.class, () -> jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build()));
    }
    
    @Test
    void assertScheduleJobOfSupersededSchedulerDoesNothing() throws SchedulerException {
        jobScheduleController.markSuperseded();
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        verify(scheduler, times(0)).checkExists(any(TriggerKey.class));
        verify(scheduler, times(0)).scheduleJob(any(JobDetail.class), anySet(), anyBoolean());
        verify(scheduler, times(0)).start();
    }
    
    @Test
    void assertScheduleJobOfRestoredSchedulerSchedulesJob() throws SchedulerException {
        jobScheduleController.markSuperseded();
        jobScheduleController.clearSuperseded();
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        assertThat(captureScheduledTrigger(CronTrigger.class, 1).get(0).getKey(), is(TRIGGER_KEY));
        verify(scheduler).start();
    }
    
    @Test
    void assertRescheduleJobIfShutdown() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(true);
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        verify(scheduler, times(0)).getTrigger(any());
        verify(scheduler, times(0)).rescheduleJob(any(), any());
    }
    
    @Test
    void assertRescheduleJobFailure() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createCronTrigger("0/2 * * * * ?", null));
        doThrow(SchedulerException.class).when(scheduler).rescheduleJob(eq(TRIGGER_KEY), any());
        assertThrows(JobSystemException.class, () -> jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build()));
        verify(scheduler).rescheduleJob(eq(TRIGGER_KEY), any());
    }
    
    @Test
    void assertRescheduleJobWithAnotherCron() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createCronTrigger("0/2 * * * * ?", "GMT+08:00"));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").timeZone("GMT+08:00").build());
        CronTrigger actual = captureRescheduledTrigger(CronTrigger.class);
        assertThat(actual.getCronExpression(), is("0/1 * * * * ?"));
        assertThat(actual.getTimeZone(), is(TimeZone.getTimeZone("GMT+08:00")));
        assertThat(actual.getMisfireInstruction(), is(CronTrigger.MISFIRE_INSTRUCTION_DO_NOTHING));
    }
    
    @Test
    void assertRescheduleJobWithSameCronInLowerCase() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createCronTrigger("0 0 0 ? * mon-fri", null));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0 0 0 ? * mon-fri").build());
        verify(scheduler, never()).rescheduleJob(eq(TRIGGER_KEY), any(Trigger.class));
    }
    
    @Test
    void assertRescheduleJobWithAnotherTimeZoneOnly() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createCronTrigger("0/1 * * * * ?", "GMT+08:00"));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").timeZone("GMT+09:00").build());
        CronTrigger actual = captureRescheduledTrigger(CronTrigger.class);
        assertThat(actual.getCronExpression(), is("0/1 * * * * ?"));
        assertThat(actual.getTimeZone(), is(TimeZone.getTimeZone("GMT+09:00")));
    }
    
    @Test
    void assertRescheduleJobFromTimeZoneToDefaultTimeZoneOnly() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createCronTrigger("0/1 * * * * ?", "GMT+08:00"));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        CronTrigger actual = captureRescheduledTrigger(CronTrigger.class);
        assertThat(actual.getTimeZone(), is(TimeZone.getDefault()));
    }
    
    @Test
    void assertNotRescheduleJobWithSameCronAndTimeZone() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createCronTrigger("0/1 * * * * ?", "GMT+08:00"));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").timeZone("GMT+8:00").build());
        verify(scheduler, times(0)).rescheduleJob(any(), any());
    }
    
    @Test
    void assertNotRescheduleJobWithSameCronAndDefaultTimeZone() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createCronTrigger("0/1 * * * * ?", null));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        verify(scheduler, times(0)).rescheduleJob(any(), any());
    }
    
    @Test
    void assertRescheduleJobWithAnotherFixedRate() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createFixedRateTrigger(1000L));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).fixedRateMillis(500L).build());
        SimpleTrigger actual = captureRescheduledTrigger(SimpleTrigger.class);
        assertThat(actual.getRepeatInterval(), is(500L));
        assertThat(actual.getRepeatCount(), is(SimpleTrigger.REPEAT_INDEFINITELY));
        assertThat(actual.getMisfireInstruction(), is(SimpleTrigger.MISFIRE_INSTRUCTION_RESCHEDULE_NEXT_WITH_REMAINING_COUNT));
        assertThat(actual.getStartTime().getTime() % 500L, is(0L));
    }
    
    @Test
    void assertNotRescheduleJobWithSameFixedRate() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createFixedRateTrigger(500L));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).fixedRateMillis(500L).build());
        verify(scheduler, times(0)).rescheduleJob(any(), any());
    }
    
    @Test
    void assertRescheduleJobFromCronToFixedRate() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createCronTrigger("0/1 * * * * ?", null));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).fixedRateMillis(90_000L).build());
        SimpleTrigger actual = captureRescheduledTrigger(SimpleTrigger.class);
        assertThat(actual.getRepeatInterval(), is(90_000L));
        assertThat(actual.getRepeatCount(), is(SimpleTrigger.REPEAT_INDEFINITELY));
    }
    
    @Test
    void assertRescheduleJobFromFixedRateToCron() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createFixedRateTrigger(500L));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        assertThat(captureRescheduledTrigger(CronTrigger.class).getCronExpression(), is("0/1 * * * * ?"));
    }
    
    @Test
    void assertRemoveTriggerIfCronIsRemoved() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createCronTrigger("0/1 * * * * ?", null));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).build());
        verify(scheduler).unscheduleJob(TRIGGER_KEY);
        verify(scheduler, times(0)).rescheduleJob(any(), any());
    }
    
    @Test
    void assertRemoveTriggerIfFixedRateIsRemoved() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createFixedRateTrigger(500L));
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).build());
        verify(scheduler).unscheduleJob(TRIGGER_KEY);
        verify(scheduler, times(0)).rescheduleJob(any(), any());
    }
    
    @Test
    void assertRescheduleJobWhenTriggerIsNullAndJobIsNeverScheduled() throws SchedulerException {
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        verify(scheduler, times(0)).rescheduleJob(any(), any());
        verify(scheduler, times(0)).scheduleJob(any(JobDetail.class), anySet(), anyBoolean());
        verify(scheduler, times(0)).start();
    }
    
    @Test
    void assertRescheduleJobWhenTriggerIsNullAfterJobIsScheduled() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ? 2020").build());
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        List<CronTrigger> actual = captureScheduledTrigger(CronTrigger.class, 2);
        assertThat(actual.get(0).getCronExpression(), is("0/1 * * * * ? 2020"));
        assertThat(actual.get(1).getCronExpression(), is("0/1 * * * * ?"));
        verify(scheduler, times(0)).rescheduleJob(any(), any());
        verify(scheduler, times(2)).start();
    }
    
    @Test
    void assertRescheduleJobWithFixedRateWhenTriggerIsNullAfterJobIsScheduled() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ? 2020").build());
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).fixedRateMillis(500L).build());
        List<Trigger> actual = captureScheduledTrigger(Trigger.class, 2);
        assertThat(actual.get(1), instanceOf(SimpleTrigger.class));
        assertThat(((SimpleTrigger) actual.get(1)).getRepeatInterval(), is(500L));
    }
    
    @Test
    void assertRescheduleJobToOneOffWhenTriggerIsNullAfterJobIsScheduled() throws SchedulerException {
        jobScheduleController.scheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ? 2020").build());
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).build());
        captureScheduledTrigger(CronTrigger.class, 1);
        verify(scheduler, times(0)).rescheduleJob(any(), any());
    }
    
    @Test
    void assertRescheduleJobToOneOffWhenTriggerIsNullAndJobIsNeverScheduled() throws SchedulerException {
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).build());
        verify(scheduler, times(0)).rescheduleJob(any(), any());
        verify(scheduler, times(0)).unscheduleJob(any());
    }
    
    @Test
    void assertScheduleJobAgainIfTriggerIsRemovedWhileItIsBeingReplaced() throws SchedulerException {
        when(scheduler.getTrigger(TRIGGER_KEY)).thenReturn(createCronTrigger("0/2 * * * * ?", null));
        when(scheduler.rescheduleJob(eq(TRIGGER_KEY), any())).thenReturn(null);
        jobScheduleController.rescheduleJob(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        assertThat(captureScheduledTrigger(CronTrigger.class, 1).get(0).getCronExpression(), is("0/1 * * * * ?"));
        verify(scheduler).start();
    }
    
    private void assertStartTimeIsNextMultipleOfFixedRate(final SimpleTrigger trigger, final long fixedRateMillis, final long before, final long after) {
        long startTime = trigger.getStartTime().getTime();
        assertThat(startTime % fixedRateMillis, is(0L));
        assertTrue(startTime > before);
        assertTrue(startTime <= after + fixedRateMillis);
    }
    
    private <T extends Trigger> List<T> captureScheduledTrigger(final Class<T> triggerType, final int expectedTimes) throws SchedulerException {
        verify(scheduler, times(expectedTimes)).scheduleJob(eq(jobDetail), scheduledTriggersCaptor.capture(), eq(true));
        List<T> result = new LinkedList<>();
        for (Set<Trigger> each : scheduledTriggersCaptor.getAllValues()) {
            Trigger trigger = each.iterator().next();
            assertThat(trigger, instanceOf(triggerType));
            result.add(triggerType.cast(trigger));
        }
        return result;
    }
    
    private <T extends Trigger> T captureRescheduledTrigger(final Class<T> triggerType) throws SchedulerException {
        ArgumentCaptor<Trigger> captor = ArgumentCaptor.forClass(Trigger.class);
        verify(scheduler).rescheduleJob(eq(TRIGGER_KEY), captor.capture());
        assertThat(captor.getValue().getKey(), is(TRIGGER_KEY));
        assertThat(captor.getValue(), instanceOf(triggerType));
        return triggerType.cast(captor.getValue());
    }
    
    private Trigger createCronTrigger(final String cron, final String timeZone) {
        CronScheduleBuilder scheduleBuilder = CronScheduleBuilder.cronSchedule(cron);
        if (null != timeZone) {
            scheduleBuilder.inTimeZone(TimeZone.getTimeZone(timeZone));
        }
        return TriggerBuilder.newTrigger().withIdentity(TRIGGER_KEY).withSchedule(scheduleBuilder).build();
    }
    
    private Trigger createFixedRateTrigger(final long fixedRateMillis) {
        return TriggerBuilder.newTrigger().withIdentity(TRIGGER_KEY).withSchedule(SimpleScheduleBuilder.simpleSchedule().withIntervalInMilliseconds(fixedRateMillis).repeatForever()).build();
    }
    
    public static final class ReleasingJob implements Job {
        
        @Override
        public void execute(final JobExecutionContext context) {
            ((Semaphore) context.getMergedJobDataMap().get("executions")).release();
        }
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
    
    public static final class ShutdownOwnSchedulerJob implements Job {
        
        @Override
        public void execute(final JobExecutionContext context) {
            final JobDataMap jobDataMap = context.getMergedJobDataMap();
            ((JobScheduleController) jobDataMap.get(CONTROLLER_KEY)).shutdown(false);
            ((CountDownLatch) jobDataMap.get(SHUTDOWN_RETURNED_LATCH_KEY)).countDown();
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
