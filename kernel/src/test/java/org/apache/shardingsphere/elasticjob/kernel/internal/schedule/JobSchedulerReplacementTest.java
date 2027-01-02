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

import com.google.common.cache.Cache;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.impl.matchers.GroupMatcher;

import java.lang.reflect.Method;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Date;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JobSchedulerReplacementTest {
    
    private final CountDownLatch started = new CountDownLatch(1);
    
    private final CountDownLatch released = new CountDownLatch(1);
    
    private final CountDownLatch interrupted = new CountDownLatch(1);
    
    private final Collection<Integer> completedItems = new ConcurrentLinkedQueue<>();
    
    private MemoryRegistryCenter regCenter;
    
    private String lastFire;
    
    @BeforeEach
    void setUp() {
        regCenter = new MemoryRegistryCenter(new MemoryConfiguration("scheduler_replacement_" + System.nanoTime()));
        regCenter.init();
    }
    
    @AfterEach
    void tearDown() {
        released.countDown();
        regCenter.close();
    }
    
    // More sharding items than threads: the items which are queued when the scheduler is replaced have the job instance ID of the newer one, so nothing else
    // takes them over.
    @Test
    @Timeout(60)
    void assertQueuedItemsOfReplacedSchedulerRunWithFailover() throws InterruptedException {
        assertQueuedItemsOfReplacedSchedulerRun(true);
    }
    
    @Test
    @Timeout(60)
    void assertQueuedItemsOfReplacedSchedulerRunWithoutFailover() throws InterruptedException {
        assertQueuedItemsOfReplacedSchedulerRun(false);
    }
    
    private void assertQueuedItemsOfReplacedSchedulerRun(final boolean failover) throws InterruptedException {
        String jobName = "queued_items_job_" + failover;
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 2)
                .jobExecutorThreadPoolSizeProviderType("SINGLE_THREAD").failover(failover).monitorExecution(true).overwrite(true).build();
        JobScheduler oldScheduler = new JobScheduler(regCenter, createBlockingJob(), jobConfig);
        triggerOnceShardingIsNecessary(oldScheduler, jobName);
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        JobScheduler newScheduler = new JobScheduler(regCenter, mock(FooJob.class), jobConfig);
        try {
            released.countDown();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !JobRegistry.getInstance().isJobRunning(jobName));
            assertThat(completedItems, containsInAnyOrder(0, 1));
            assertTrue(regCenter.getChildrenKeys("/" + jobName + "/sharding").stream().noneMatch(each -> regCenter.isExisted("/" + jobName + "/sharding/" + each + "/running")));
        } finally {
            newScheduler.shutdown();
            oldScheduler.shutdown();
        }
    }
    
    @Test
    @Timeout(60)
    void assertShutdownOfNewerSchedulerInterruptsItemOfReplacedOne() throws InterruptedException {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("interrupted_item_job", 1).overwrite(true).build();
        JobScheduler oldScheduler = new JobScheduler(regCenter, createBlockingJob(), jobConfig);
        triggerOnceShardingIsNecessary(oldScheduler, "interrupted_item_job");
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        JobScheduler newScheduler = new JobScheduler(regCenter, mock(FooJob.class), jobConfig);
        assertFalse(interrupted.await(500L, TimeUnit.MILLISECONDS));
        newScheduler.shutdown();
        assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        oldScheduler.shutdown();
    }
    
    // The shutdown after the last fire stops what the job still executes, so it waits for the replaced scheduler first.
    @Test
    @Timeout(60)
    void assertShutdownAfterLastFireWaitsForItemOfReplacedScheduler() throws InterruptedException {
        String jobName = "last_fire_job";
        JobScheduler oldScheduler = new JobScheduler(regCenter, createBlockingJob(), JobConfiguration.newBuilder(jobName, 1).overwrite(true).build());
        triggerOnceShardingIsNecessary(oldScheduler, jobName);
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        String lastFire = ZonedDateTime.now().plusSeconds(3L).format(DateTimeFormatter.ofPattern("s m H d M ? yyyy"));
        JobScheduler newScheduler = new JobScheduler(regCenter, mock(FooJob.class),
                JobConfiguration.newBuilder(jobName, 1).cron(lastFire).shutdownAfterLastFire(true).overwrite(true).build());
        newScheduler.getJobScheduleController().scheduleJob(newScheduler.getJobConfig());
        assertFalse(interrupted.await(6L, TimeUnit.SECONDS));
        released.countDown();
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(jobName));
        assertThat(completedItems, containsInAnyOrder(0));
        oldScheduler.shutdown();
        newScheduler.shutdown();
    }
    
    // The job is marked to be sharded by a listener, which is notified asynchronously. An execution which is triggered before that has no sharding item to run.
    private void triggerOnceShardingIsNecessary(final JobScheduler scheduler, final String jobName) {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> regCenter.isExisted("/" + jobName + "/leader/sharding/necessary"));
        scheduler.getJobScheduleController().triggerJob();
    }
    
    private FooJob createBlockingJob() {
        FooJob result = mock(FooJob.class);
        doAnswer(invocation -> {
            started.countDown();
            try {
                released.await();
            } catch (final InterruptedException ex) {
                interrupted.countDown();
                return null;
            }
            completedItems.add(invocation.<ShardingContext>getArgument(0).getShardingItem());
            return null;
        }).when(result).foo(any());
        return result;
    }
    
    // The shutdown of the only scheduler of the job waits for the job lock, while a newer one which fails has registered over it.
    @Test
    @Timeout(60)
    void assertShutdownWhileNewerSchedulerFailsInterruptsItem() throws InterruptedException {
        assertShutdownWhileNewerSchedulerFailsInterrupts("rolled_back_single_item_job", 1);
    }
    
    @Test
    @Timeout(60)
    void assertShutdownWhileNewerSchedulerFailsEndsExecutionWithQueuedItem() throws InterruptedException {
        assertShutdownWhileNewerSchedulerFailsInterrupts("rolled_back_queued_item_job", 2);
    }
    
    private void assertShutdownWhileNewerSchedulerFailsInterrupts(final String jobName, final int shardingTotalCount) throws InterruptedException {
        MemoryRegistryCenter spiedRegCenter = spy(regCenter);
        AtomicBoolean fail = new AtomicBoolean();
        AtomicReference<JobScheduler> oldScheduler = new AtomicReference<>();
        AtomicReference<Thread> shutdownThread = new AtomicReference<>();
        doAnswer(invocation -> {
            if (fail.getAndSet(false)) {
                shutdownThread.set(startAndAwaitWaiting(() -> oldScheduler.get().shutdown()));
                throw new IllegalStateException("The newer scheduler fails.");
            }
            return invocation.callRealMethod();
        }).when(spiedRegCenter).watch(anyString(), any(), any());
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, shardingTotalCount).jobExecutorThreadPoolSizeProviderType("SINGLE_THREAD").overwrite(true).build();
        oldScheduler.set(new JobScheduler(spiedRegCenter, createBlockingJob(), jobConfig));
        triggerOnceShardingIsNecessary(oldScheduler.get(), jobName);
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        fail.set(true);
        assertThrows(IllegalStateException.class, () -> new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig));
        shutdownThread.get().join(10000L);
        assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        // The running state is reset by the shutdown in any case, so the executions in progress show whether the execution has ended.
        Map<?, ?> executionsInProgress = (Map<?, ?>) ReflectionUtils.getStaticFieldValue(ElasticJobExecutor.class, "EXECUTIONS_IN_PROGRESS");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !executionsInProgress.containsKey(jobName));
    }
    
    // A scheduler checks after its start whether it has been replaced meanwhile. A newer one which is still starting then may fail.
    @Test
    @Timeout(60)
    void assertSchedulerIsNotShutDownBecauseOfNewerOneWhichFails() throws InterruptedException {
        String jobName = "superseded_check_job";
        MemoryRegistryCenter spiedRegCenter = spy(regCenter);
        CountDownLatch newerStarting = new CountDownLatch(1);
        CountDownLatch newerMayFail = new CountDownLatch(1);
        AtomicBoolean fail = new AtomicBoolean();
        doAnswer(invocation -> {
            if (fail.getAndSet(false)) {
                newerStarting.countDown();
                newerMayFail.await();
                throw new IllegalStateException("The newer scheduler fails.");
            }
            return invocation.callRealMethod();
        }).when(spiedRegCenter).watch(anyString(), any(), any());
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).build();
        AtomicReference<Thread> newerThread = new AtomicReference<>();
        Thread constructingThread = Thread.currentThread();
        // The replaced scheduler is shut down between the start of the scheduler and its check.
        JobScheduleController replaced = mock(JobScheduleController.class);
        doAnswer(invocation -> {
            fail.set(true);
            newerThread.set(new Thread(() -> assertThrows(IllegalStateException.class, () -> new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig))));
            newerThread.get().start();
            assertTrue(newerStarting.await(10L, TimeUnit.SECONDS));
            new Thread(() -> {
                Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.RUNNABLE != constructingThread.getState());
                newerMayFail.countDown();
            }).start();
            return null;
        }).when(replaced).shutdownOwner();
        JobRegistry.getInstance().registerJob(jobName, replaced);
        JobScheduler scheduler = new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig);
        newerThread.get().join(10000L);
        assertFalse(scheduler.getJobScheduleController().isShutdownStarted());
        scheduler.shutdown();
    }
    
    @Test
    @Timeout(60)
    void assertScheduleJobWhileNewerSchedulerFailsSchedulesRestoredScheduler() {
        String jobName = "schedule_while_failing_job";
        MemoryRegistryCenter spiedRegCenter = spy(regCenter);
        AtomicBoolean fail = new AtomicBoolean();
        AtomicReference<JobScheduler> oldScheduler = new AtomicReference<>();
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").overwrite(true).build();
        doAnswer(invocation -> {
            if (fail.getAndSet(false)) {
                oldScheduler.get().getJobScheduleController().scheduleJob(jobConfig);
                throw new IllegalStateException("The newer scheduler fails.");
            }
            return invocation.callRealMethod();
        }).when(spiedRegCenter).watch(anyString(), any(), any());
        oldScheduler.set(new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig));
        fail.set(true);
        assertThrows(IllegalStateException.class, () -> new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig));
        assertTrue(oldScheduler.get().getJobScheduleController().hasFireTimeLeft());
        oldScheduler.get().shutdown();
    }
    
    // The job was asked to be scheduled while the scheduler was superseded, so nobody but the rollback learns that it cannot be.
    @Test
    @Timeout(60)
    void assertFailureToScheduleRestoredSchedulerDoesNotReplaceStartFailure() {
        String jobName = "unschedulable_job";
        MemoryRegistryCenter spiedRegCenter = spy(regCenter);
        AtomicBoolean fail = new AtomicBoolean();
        AtomicReference<JobScheduler> oldScheduler = new AtomicReference<>();
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).build();
        doAnswer(invocation -> {
            if (fail.getAndSet(false)) {
                oldScheduler.get().getJobScheduleController().scheduleJob(JobConfiguration.newBuilder(jobName, 1).cron("not a cron").build());
                throw new IllegalStateException("The newer scheduler fails.");
            }
            return invocation.callRealMethod();
        }).when(spiedRegCenter).watch(anyString(), any(), any());
        oldScheduler.set(new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig));
        fail.set(true);
        IllegalStateException actual = assertThrows(IllegalStateException.class, () -> new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig));
        assertThat(actual.getMessage(), is("The newer scheduler fails."));
        oldScheduler.get().shutdown();
    }
    
    // The execution is vetoed before the scheduler is restored, and recorded after the rollback has looked for it.
    @Test
    @Timeout(60)
    void assertExecutionVetoedBeforeRestoreAndRecordedAfterwardsRuns() throws ReflectiveOperationException, InterruptedException {
        String jobName = "late_veto_job";
        JobScheduler scheduler = new JobScheduler(regCenter, createBlockingJob(), JobConfiguration.newBuilder(jobName, 1).overwrite(true).build());
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> regCenter.isExisted("/" + jobName + "/leader/sharding/necessary"));
        Method recordVetoedExecution = JobScheduler.class.getDeclaredMethod("recordVetoedExecution", Trigger.class);
        recordVetoedExecution.setAccessible(true);
        recordVetoedExecution.invoke(scheduler, TriggerBuilder.newTrigger().build());
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        released.countDown();
        scheduler.shutdown();
    }
    
    @Test
    @Timeout(60)
    void assertRemoteShutdownOfNewerSchedulerInterruptsItemOfReplacedOne() throws InterruptedException {
        String jobName = "remote_shutdown_replaced_job";
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).build();
        JobScheduler oldScheduler = new JobScheduler(regCenter, createBlockingJob(), jobConfig);
        triggerOnceShardingIsNecessary(oldScheduler, jobName);
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        new JobScheduler(regCenter, mock(FooJob.class), jobConfig);
        JobRegistry.getInstance().shutdown(jobName);
        assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        oldScheduler.shutdown();
    }
    
    private Thread startAndAwaitWaiting(final Runnable runnable) {
        Thread result = new Thread(runnable);
        result.setDaemon(true);
        result.start();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.WAITING == result.getState());
        return result;
    }
    
    // The scheduler whose execution has been vetoed, which is the last one of its CRON expression, say, must still be there to run it if the newer one fails.
    @Test
    @Timeout(60)
    void assertSchedulerWithVetoedExecutionIsNotShutDownAsIdle() throws InterruptedException {
        String jobName = "idle_vetoed_job";
        AtomicBoolean shutDownAsIdle = new AtomicBoolean();
        final JobScheduler oldScheduler = failNewerScheduler(jobName, createBlockingJob(), old -> {
            old.getJobScheduleController().triggerJob();
            Scheduler quartzScheduler = (Scheduler) ReflectionUtils.getFieldValue(old.getJobScheduleController(), "scheduler");
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> ((AtomicBoolean) ReflectionUtils.getFieldValue(old.getJobScheduleController(), "fireVetoed")).get()
                    && quartzScheduler.getTriggerKeys(GroupMatcher.anyTriggerGroup()).isEmpty() && quartzScheduler.getCurrentlyExecutingJobs().isEmpty());
            shutDownAsIdle.set(old.getJobScheduleController().shutdownIfIdle(() -> {
            }));
        });
        assertFalse(shutDownAsIdle.get());
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        released.countDown();
        oldScheduler.shutdown();
    }
    
    @Test
    @Timeout(60)
    void assertSchedulerWithPendingScheduleIsNotShutDownAsIdle() {
        String jobName = "idle_pending_job";
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").overwrite(true).build();
        MemoryRegistryCenter spiedRegCenter = spy(regCenter);
        AtomicBoolean fail = new AtomicBoolean();
        AtomicBoolean shutDownAsIdle = new AtomicBoolean();
        AtomicReference<JobScheduler> oldScheduler = new AtomicReference<>();
        doAnswer(invocation -> {
            if (fail.getAndSet(false)) {
                oldScheduler.get().getJobScheduleController().scheduleJob(jobConfig);
                shutDownAsIdle.set(oldScheduler.get().getJobScheduleController().shutdownIfIdle(() -> {
                }));
                throw new IllegalStateException("The newer scheduler fails.");
            }
            return invocation.callRealMethod();
        }).when(spiedRegCenter).watch(anyString(), any(), any());
        oldScheduler.set(new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig));
        fail.set(true);
        assertThrows(IllegalStateException.class, () -> new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig));
        assertFalse(shutDownAsIdle.get());
        assertTrue(oldScheduler.get().getJobScheduleController().hasFireTimeLeft());
        oldScheduler.get().shutdown();
    }
    
    // The job is executing and its next fire time is missed while a newer scheduler, which fails afterwards, is starting.
    @Test
    @Timeout(60)
    void assertMisfireWhileNewerSchedulerStartsIsRecorded() throws InterruptedException {
        String jobName = "misfire_while_starting_job";
        final JobScheduler oldScheduler = new JobScheduler(regCenter, createBlockingJob(), JobConfiguration.newBuilder(jobName, 1).monitorExecution(true).overwrite(true).build());
        triggerOnceShardingIsNecessary(oldScheduler, jobName);
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        AtomicBoolean recorded = new AtomicBoolean();
        failNewerScheduler(oldScheduler, jobName, old -> {
            Trigger trigger = mock(Trigger.class);
            when(trigger.getPreviousFireTime()).thenReturn(new Date());
            try {
                ((Scheduler) ReflectionUtils.getFieldValue(old.getJobScheduleController(), "scheduler")).getListenerManager().getTriggerListener("JobTriggerListener").triggerMisfired(trigger);
            } catch (final SchedulerException ex) {
                throw new IllegalStateException(ex);
            }
            recorded.set(regCenter.isExisted("/" + jobName + "/sharding/0/misfire"));
        });
        assertTrue(recorded.get());
        released.countDown();
        oldScheduler.shutdown();
    }
    
    // The registry is left without a scheduler of the job when the newer one fails, while a replaced one is still executing.
    @Test
    @Timeout(60)
    void assertFailedSchedulerDoesNotStopExecutionOfReplacedOne() throws InterruptedException {
        String jobName = "failed_start_job";
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).build();
        final JobScheduler oldScheduler = new JobScheduler(regCenter, createBlockingJob(), jobConfig);
        triggerOnceShardingIsNecessary(oldScheduler, jobName);
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        final JobScheduler newScheduler = new JobScheduler(regCenter, mock(FooJob.class), jobConfig);
        JobScheduleController shutDownController = mock(JobScheduleController.class);
        when(shutDownController.isShutdownStarted()).thenReturn(true);
        JobRegistry.getInstance().registerJob(jobName, shutDownController);
        MemoryRegistryCenter spiedRegCenter = spy(regCenter);
        doThrow(new IllegalStateException("The newer scheduler fails.")).when(spiedRegCenter).watch(anyString(), any(), any());
        assertThrows(IllegalStateException.class, () -> new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig));
        assertFalse(interrupted.await(500L, TimeUnit.MILLISECONDS));
        // The controller which stands in for another scheduler has taken the listeners of the job over, so no shutdown below removes them.
        regCenter.removeDataListeners("/" + jobName);
        released.countDown();
        newScheduler.shutdown();
        oldScheduler.shutdown();
    }
    
    // The restored scheduler cannot start its listeners, and another scheduler fails before it is shut down.
    @Test
    @Timeout(60)
    void assertSchedulerWhichCannotBeRestoredIsNotRestoredByNextFailure() {
        String jobName = "two_failures_job";
        MemoryRegistryCenter spiedRegCenter = spy(regCenter);
        AtomicBoolean fail = new AtomicBoolean();
        doAnswer(invocation -> {
            if (fail.getAndSet(false)) {
                throw new IllegalStateException("The newer scheduler fails.");
            }
            return invocation.callRealMethod();
        }).when(spiedRegCenter).watch(anyString(), any(), any());
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).build();
        JobScheduler oldScheduler = new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig);
        AtomicInteger restarts = new AtomicInteger();
        oldScheduler.getJobScheduleController().setListenersStarter(() -> {
            restarts.incrementAndGet();
            throw new IllegalStateException("The listeners cannot be started.");
        });
        oldScheduler.getJobScheduleController().setOwnerShutdown(() -> {
            fail.set(true);
            assertThrows(IllegalStateException.class, () -> new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig));
            oldScheduler.shutdown();
        });
        fail.set(true);
        assertThrows(IllegalStateException.class, () -> new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig));
        assertThat(restarts.get(), is(1));
        assertTrue(oldScheduler.getJobScheduleController().isShutdownStarted());
    }
    
    @Test
    @Timeout(60)
    void assertCallbackOfOldRegistryCenterDoesNotAffectSchedulerWhichHasMovedToAnotherOne() {
        String jobName = "moved_center_job";
        MemoryRegistryCenter oldCenter = spy(regCenter);
        MemoryRegistryCenter newCenter = spy(createRegistryCenter("moved_center_" + System.nanoTime()));
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).build();
        final JobScheduler oldScheduler = new JobScheduler(oldCenter, mock(FooJob.class), jobConfig);
        ConnectionStateChangedEventListener oldListener = captureConnectionStateListener(oldCenter, jobName);
        final JobScheduler newScheduler = new JobScheduler(newCenter, mock(FooJob.class), jobConfig);
        oldListener.onStateChanged(oldCenter, State.UNAVAILABLE);
        assertTrue(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent());
        oldListener.onStateChanged(oldCenter, State.LOST);
        assertTrue(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent());
        captureConnectionStateListener(newCenter, jobName).onStateChanged(newCenter, State.UNAVAILABLE);
        oldListener.onStateChanged(oldCenter, State.RECONNECTED);
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent());
        newScheduler.shutdown();
        oldScheduler.shutdown();
        // The listeners which were left in the registry center of the replaced scheduler are removed by the move, so closing it notifies none of them.
        // Once as its scheduler takes the listeners over, and once by the move.
        verify(oldCenter, times(2)).removeDataListeners("/" + jobName);
        newCenter.close();
    }
    
    @Test
    @Timeout(60)
    void assertCallbackOfRemovedListenerDoesNotAffectNewScheduler() {
        String jobName = "removed_listener_job";
        MemoryRegistryCenter spiedRegCenter = spy(regCenter);
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).build();
        JobScheduler oldScheduler = new JobScheduler(spiedRegCenter, mock(FooJob.class), jobConfig);
        ConnectionStateChangedEventListener oldListener = captureConnectionStateListener(spiedRegCenter, jobName);
        oldScheduler.shutdown();
        JobScheduler newScheduler = new JobScheduler(regCenter, mock(FooJob.class), jobConfig);
        oldListener.onStateChanged(spiedRegCenter, State.UNAVAILABLE);
        assertTrue(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent());
        newScheduler.shutdown();
    }
    
    @Test
    @Timeout(60)
    void assertNothingIsKeptOfSchedulersWhichAreShutDownOrCannotBeCreated() {
        for (int i = 0; i < 3; i++) {
            new JobScheduler(regCenter, mock(FooJob.class), JobConfiguration.newBuilder("released_job_" + i, 1).overwrite(true).build()).shutdown();
        }
        assertThrows(RuntimeException.class, () -> new JobScheduler(regCenter, mock(FooJob.class),
                JobConfiguration.newBuilder("released_job_failed", 1).jobExecutorThreadPoolSizeProviderType("NOT_EXISTING").build()));
        Cache<?, ?> jobStops = (Cache<?, ?>) ReflectionUtils.getStaticFieldValue(ElasticJobExecutor.class, "JOB_STOPS");
        Cache<?, ?> restorations = (Cache<?, ?>) ReflectionUtils.getFieldValue(JobRegistry.getInstance(), "reconnectionRestorationsMap");
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> {
            System.gc();
            return Stream.of(jobStops, restorations).allMatch(each -> each.asMap().keySet().stream().noneMatch(key -> key.toString().startsWith("released_job_")));
        });
    }
    
    private ConnectionStateChangedEventListener captureConnectionStateListener(final MemoryRegistryCenter center, final String jobName) {
        ArgumentCaptor<ConnectionStateChangedEventListener> result = ArgumentCaptor.forClass(ConnectionStateChangedEventListener.class);
        verify(center).addConnectionStateChangedEventListener(eq("/" + jobName), result.capture());
        return result.getValue();
    }
    
    private MemoryRegistryCenter createRegistryCenter(final String namespace) {
        MemoryRegistryCenter result = new MemoryRegistryCenter(new MemoryConfiguration(namespace));
        result.init();
        return result;
    }
    
    private JobScheduler failNewerScheduler(final String jobName, final FooJob job, final Consumer<JobScheduler> duringStart) {
        JobScheduler result = new JobScheduler(regCenter, job, JobConfiguration.newBuilder(jobName, 1).overwrite(true).build());
        failNewerScheduler(result, jobName, duringStart);
        return result;
    }
    
    // Construct a newer scheduler which fails while it starts, after the action has run.
    private void failNewerScheduler(final JobScheduler old, final String jobName, final Consumer<JobScheduler> duringStart) {
        MemoryRegistryCenter spiedRegCenter = spy(regCenter);
        AtomicBoolean fail = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (fail.getAndSet(false)) {
                duringStart.accept(old);
                throw new IllegalStateException("The newer scheduler fails.");
            }
            return invocation.callRealMethod();
        }).when(spiedRegCenter).watch(anyString(), any(), any());
        IllegalStateException actual = assertThrows(IllegalStateException.class,
                () -> new JobScheduler(spiedRegCenter, mock(FooJob.class), JobConfiguration.newBuilder(jobName, 1).monitorExecution(true).overwrite(true).build()));
        assertThat(actual.getMessage(), is("The newer scheduler fails."));
    }
    
    @Test
    @Timeout(60)
    void assertNothingOfReplacedSchedulerIsLeftInRegistryCenterWhichJobHasLeft() {
        String jobName = "left_center_job";
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).build();
        MemoryRegistryCenter newCenter = createRegistryCenter("left_center_" + System.nanoTime());
        final JobScheduler oldScheduler = new JobScheduler(regCenter, mock(FooJob.class), jobConfig);
        final JobScheduler newScheduler = new JobScheduler(newCenter, mock(FooJob.class), jobConfig);
        assertNoInstanceAndLeader(regCenter, jobName);
        assertInstanceAndLeader(newCenter, jobName);
        newScheduler.shutdown();
        oldScheduler.shutdown();
        newCenter.close();
    }
    
    @Test
    @Timeout(60)
    void assertExecutionForRegistryCenterWhichJobHasLeftIsShutDown() throws InterruptedException {
        String jobName = "left_executing_job";
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).monitorExecution(true).overwrite(true).build();
        MemoryRegistryCenter newCenter = createRegistryCenter("left_executing_" + System.nanoTime());
        MemoryRegistryCenter oldCenter = spy(regCenter);
        JobScheduler oldScheduler = new JobScheduler(oldCenter, createBlockingJob(), jobConfig);
        triggerOnceShardingIsNecessary(oldScheduler, jobName);
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        final JobScheduler newScheduler = new JobScheduler(newCenter, mock(FooJob.class), jobConfig);
        assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        // The other instances are told which items were still being processed, before the instance is removed.
        verify(oldCenter, timeout(10000L)).compareAndSet(eq("/" + jobName + "/graceful-shutdown/" + new JobInstance().getJobInstanceId()), anyString(), eq("0,"), eq(true));
        assertNoInstanceAndLeader(regCenter, jobName);
        assertInstanceAndLeader(newCenter, jobName);
        newScheduler.shutdown();
        newCenter.close();
    }
    
    @Test
    @Timeout(60)
    void assertNodesAreKeptWhenNewSchedulerUsesAnotherClientOfSameRegistryCenter() throws InterruptedException {
        String jobName = "same_data_job";
        String namespace = "same_data_" + System.nanoTime();
        MemoryRegistryCenter oldCenter = createRegistryCenter(namespace);
        final MemoryRegistryCenter newCenter = createRegistryCenter(namespace);
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).build();
        JobScheduler oldScheduler = new JobScheduler(oldCenter, createBlockingJob(), jobConfig);
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> oldCenter.isExisted("/" + jobName + "/leader/sharding/necessary"));
        oldScheduler.getJobScheduleController().triggerJob();
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        final JobScheduler newScheduler = new JobScheduler(newCenter, mock(FooJob.class), jobConfig);
        assertFalse(interrupted.await(500L, TimeUnit.MILLISECONDS));
        assertInstanceAndLeader(newCenter, jobName);
        released.countDown();
        newScheduler.shutdown();
        oldCenter.close();
        newCenter.close();
    }
    
    @Test
    @Timeout(60)
    void assertFailedSchedulerLeavesNothingInItsOwnRegistryCenter() {
        String jobName = "failed_center_job";
        MemoryRegistryCenter newCenter = spy(createRegistryCenter("failed_center_" + System.nanoTime()));
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).build();
        final JobScheduler oldScheduler = new JobScheduler(regCenter, mock(FooJob.class), jobConfig);
        // The start fails once the leader, the server and the instance are written.
        doThrow(new IllegalStateException("The newer scheduler fails.")).when(newCenter).addConnectionStateChangedEventListener(anyString(), any());
        assertThrows(IllegalStateException.class, () -> new JobScheduler(newCenter, mock(FooJob.class), jobConfig));
        assertNoInstanceAndLeader(newCenter, jobName);
        assertInstanceAndLeader(regCenter, jobName);
        oldScheduler.shutdown();
        newCenter.close();
    }
    
    // The old registry center reports the loss of its connection while the listener is about to be added to the other one, which fails.
    @Test
    @Timeout(60)
    void assertStateReportedWhileListenerCannotBeMovedIsDelivered() {
        String jobName = "missed_state_job";
        MemoryRegistryCenter oldCenter = spy(regCenter);
        MemoryRegistryCenter newCenter = spy(createRegistryCenter("missed_state_" + System.nanoTime()));
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").overwrite(true).build();
        final JobScheduler oldScheduler = new JobScheduler(oldCenter, mock(FooJob.class), jobConfig);
        ConnectionStateChangedEventListener oldListener = captureConnectionStateListener(oldCenter, jobName);
        oldScheduler.getJobScheduleController().scheduleJob(jobConfig);
        doAnswer(invocation -> {
            oldListener.onStateChanged(oldCenter, State.UNAVAILABLE);
            throw new IllegalStateException("The newer scheduler fails.");
        }).when(newCenter).addConnectionStateChangedEventListener(anyString(), any());
        assertThrows(IllegalStateException.class, () -> new JobScheduler(newCenter, mock(FooJob.class), jobConfig));
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent());
        assertTrue(oldScheduler.getJobScheduleController().isPaused());
        oldScheduler.shutdown();
        newCenter.close();
    }
    
    // The last execution of the CRON expression is in progress while a newer scheduler, which fails, is starting, and it ends before that one has failed.
    @Test
    @Timeout(60)
    void assertFinishedFlagIsWrittenWhenNewerSchedulerFailsAfterLastExecution() throws InterruptedException {
        String jobName = "finished_after_failure_job";
        AtomicReference<JobScheduler> oldScheduler = new AtomicReference<>();
        startLastExecution(jobName, oldScheduler);
        MemoryRegistryCenter spiedRegCenter = spy(regCenter);
        doAnswer(invocation -> {
            released.countDown();
            Scheduler quartzScheduler = (Scheduler) ReflectionUtils.getFieldValue(oldScheduler.get().getJobScheduleController(), "scheduler");
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> quartzScheduler.isShutdown()
                    || quartzScheduler.getTriggerKeys(GroupMatcher.anyTriggerGroup()).isEmpty() && quartzScheduler.getCurrentlyExecutingJobs().isEmpty());
            // Give the shutdown after the last fire the time to shut the idle scheduler down, which it must not do.
            Thread.sleep(1000L);
            throw new IllegalStateException("The newer scheduler fails.");
        }).when(spiedRegCenter).watch(anyString(), any(), any());
        assertThrows(IllegalStateException.class, () -> new JobScheduler(spiedRegCenter, mock(FooJob.class), lastExecutionConfiguration(jobName)));
        awaitFinishedFlag(jobName);
    }
    
    @Test
    @Timeout(60)
    void assertReplacedSchedulerWritesFinishedFlagOnceItsLastExecutionEnds() throws InterruptedException {
        String jobName = "finished_replaced_job";
        startLastExecution(jobName, new AtomicReference<>());
        final JobScheduler newScheduler = new JobScheduler(regCenter, mock(FooJob.class), lastExecutionConfiguration(jobName));
        assertTrue(regCenter.getChildrenKeys("/" + jobName + "/leader/sharding/finished").isEmpty());
        released.countDown();
        awaitFinishedFlag(jobName);
        newScheduler.shutdown();
    }
    
    private JobConfiguration lastExecutionConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron(lastFire).shutdownAfterLastFire(true).overwrite(true).build();
    }
    
    private void startLastExecution(final String jobName, final AtomicReference<JobScheduler> scheduler) throws InterruptedException {
        lastFire = ZonedDateTime.now().plusSeconds(3L).format(DateTimeFormatter.ofPattern("s m H d M ? yyyy"));
        scheduler.set(new JobScheduler(regCenter, createBlockingJob(), lastExecutionConfiguration(jobName)));
        scheduler.get().getJobScheduleController().scheduleJob(lastExecutionConfiguration(jobName));
        assertTrue(started.await(10L, TimeUnit.SECONDS));
    }
    
    private void awaitFinishedFlag(final String jobName) {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !regCenter.getChildrenKeys("/" + jobName + "/leader/sharding/finished").isEmpty());
    }
    
    private void assertInstanceAndLeader(final MemoryRegistryCenter center, final String jobName) {
        assertThat(center.getChildrenKeys("/" + jobName + "/instances").size(), is(1));
        assertTrue(center.isExisted("/" + jobName + "/leader/election/instance"));
    }
    
    // A registry center which the job has left is cleaned up on a thread of its own.
    private void assertNoInstanceAndLeader(final MemoryRegistryCenter center, final String jobName) {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS)
                .until(() -> center.getChildrenKeys("/" + jobName + "/instances").isEmpty() && !center.isExisted("/" + jobName + "/leader/election/instance"));
    }
    
    @Test
    @Timeout(60)
    void assertMonitorExecutionDisabledWhileNewerSchedulerFailsIsApplied() {
        String jobName = "monitor_disabled_job";
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").monitorExecution(true).overwrite(true).build();
        regCenter.persist("/" + jobName + "/sharding/0/running", "");
        assertEventWhileNewerSchedulerFailsIsApplied(jobName, jobConfig,
                () -> updateConfiguration(jobName, JobConfiguration.newBuilder(jobName, 1).monitorExecution(false).build()),
                () -> !regCenter.isExisted("/" + jobName + "/sharding/0/running"));
    }
    
    @Test
    @Timeout(60)
    void assertFailoverDisabledWhileNewerSchedulerFailsIsApplied() {
        String jobName = "failover_disabled_job";
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").monitorExecution(true).failover(true).overwrite(true).build();
        assertEventWhileNewerSchedulerFailsIsApplied(jobName, jobConfig, () -> {
            regCenter.persist("/" + jobName + "/sharding/0/failover", "other");
            updateConfiguration(jobName, JobConfiguration.newBuilder(jobName, 1).monitorExecution(true).failover(false).build());
        }, () -> !regCenter.isExisted("/" + jobName + "/sharding/0/failover"));
    }
    
    @Test
    @Timeout(60)
    void assertRemoteShutdownWhileNewerSchedulerFailsIsApplied() {
        String jobName = "remote_shutdown_job";
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").overwrite(true).build();
        assertEventWhileNewerSchedulerFailsIsApplied(jobName, jobConfig,
                () -> regCenter.remove("/" + jobName + "/instances/" + new JobInstance().getJobInstanceId()),
                () -> null == JobRegistry.getInstance().getJobScheduleController(jobName));
    }
    
    private void updateConfiguration(final String jobName, final JobConfiguration jobConfig) {
        regCenter.update("/" + jobName + "/config", YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
    }
    
    // The event happens while the listeners of the old scheduler are removed, before the newer one has started its own.
    private void assertEventWhileNewerSchedulerFailsIsApplied(final String jobName, final JobConfiguration jobConfig, final Runnable event, final BooleanSupplier applied) {
        MemoryRegistryCenter center = spy(regCenter);
        AtomicBoolean failing = new AtomicBoolean();
        AtomicBoolean happened = new AtomicBoolean();
        AtomicBoolean failed = new AtomicBoolean();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            if (failing.get() && happened.compareAndSet(false, true)) {
                event.run();
            }
            return null;
        }).when(center).removeDataListeners(anyString());
        doAnswer(invocation -> {
            if (failing.get() && failed.compareAndSet(false, true)) {
                throw new IllegalStateException("The newer scheduler fails.");
            }
            return invocation.callRealMethod();
        }).when(center).watch(anyString(), any(), any());
        final JobScheduler oldScheduler = new JobScheduler(center, mock(FooJob.class), jobConfig);
        oldScheduler.getJobScheduleController().scheduleJob(jobConfig);
        failing.set(true);
        assertThrows(IllegalStateException.class, () -> new JobScheduler(center, mock(FooJob.class), jobConfig));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(applied::getAsBoolean);
        oldScheduler.shutdown();
    }
    
    // The first scheduler is still executing when two others replace it, the last one of which uses another registry center.
    @Test
    @Timeout(60)
    void assertExecutionReplacedEarlierIsShutDownWhenJobLeavesItsRegistryCenter() throws InterruptedException {
        String jobName = "chain_job";
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).monitorExecution(true).overwrite(true).build();
        final MemoryRegistryCenter newCenter = createRegistryCenter("chain_" + System.nanoTime());
        JobScheduler firstScheduler = new JobScheduler(regCenter, createBlockingJob(), jobConfig);
        triggerOnceShardingIsNecessary(firstScheduler, jobName);
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        new JobScheduler(regCenter, mock(FooJob.class), jobConfig);
        assertFalse(interrupted.await(500L, TimeUnit.MILLISECONDS));
        final JobScheduler lastScheduler = new JobScheduler(newCenter, mock(FooJob.class), jobConfig);
        assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        assertNoInstanceAndLeader(regCenter, jobName);
        assertInstanceAndLeader(newCenter, jobName);
        lastScheduler.shutdown();
        newCenter.close();
    }
    
    @Test
    @Timeout(60)
    void assertFinishedFlagIsWrittenToRegistryCenterWhichJobLeavesDuringLastExecution() throws InterruptedException {
        String jobName = "finished_left_job";
        startLastExecution(jobName, new AtomicReference<>());
        final MemoryRegistryCenter newCenter = createRegistryCenter("finished_left_" + System.nanoTime());
        final JobScheduler newScheduler = new JobScheduler(newCenter, mock(FooJob.class), lastExecutionConfiguration(jobName));
        awaitFinishedFlag(jobName);
        assertTrue(newCenter.getChildrenKeys("/" + jobName + "/leader/sharding/finished").isEmpty());
        newScheduler.shutdown();
        newCenter.close();
    }
}
