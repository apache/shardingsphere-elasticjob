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
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.Method;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

class JobSchedulerReplacementTest {
    
    private final CountDownLatch started = new CountDownLatch(1);
    
    private final CountDownLatch released = new CountDownLatch(1);
    
    private final CountDownLatch interrupted = new CountDownLatch(1);
    
    private final Collection<Integer> completedItems = new ConcurrentLinkedQueue<>();
    
    private MemoryRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        regCenter = new MemoryRegistryCenter(new MemoryConfiguration("scheduler_replacement"));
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
        Method recordVetoedExecution = JobScheduler.class.getDeclaredMethod("recordVetoedExecution");
        recordVetoedExecution.setAccessible(true);
        recordVetoedExecution.invoke(scheduler);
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
}
