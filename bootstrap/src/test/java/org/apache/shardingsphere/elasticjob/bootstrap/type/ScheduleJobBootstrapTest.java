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

package org.apache.shardingsphere.elasticjob.bootstrap.type;

import lombok.extern.slf4j.Slf4j;
import org.apache.curator.CuratorZookeeperClient;
import org.apache.curator.retry.ExponentialBackoffRetry;
import org.apache.curator.test.TestingServer;
import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.ShutdownListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.reconcile.ReconcileService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.quartz.CronTrigger;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleTrigger;
import org.quartz.TriggerKey;
import org.quartz.core.JobRunShell;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

@Slf4j
class ScheduleJobBootstrapTest {
    
    private static final String OTHER_SERVER_IP = "192.0.2.1";
    
    private static final String OTHER_INSTANCE_ID = OTHER_SERVER_IP + "@-@1-0123abcd";
    
    private TestingServer testingServer;
    
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void beforeEach() throws Exception {
        testingServer = new TestingServer();
        try (
                CuratorZookeeperClient client = new CuratorZookeeperClient(testingServer.getConnectString(),
                        60000, 500, null,
                        new ExponentialBackoffRetry(500, 3, 1500))) {
            client.start();
            Awaitility.await().atMost(Duration.ofSeconds(30L)).ignoreExceptions().until(client::isConnected);
        }
        regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(testingServer.getConnectString(), "elasticjob-test"));
        regCenter.init();
    }
    
    @AfterEach
    void afterEach() throws IOException {
        regCenter.close();
        testingServer.close();
    }
    
    @Test
    void testWhenShutdownThenTaskCanCaptureInterruptedException() {
        Logger jobRunShell = (Logger) LoggerFactory.getLogger(JobRunShell.class.getName());
        Logger errorLogger = (Logger) LoggerFactory.getLogger("org.quartz.core.ErrorLogger");
        Level originJobRunShellLevel = jobRunShell.getLevel();
        Level originErrorLoggerLevel = errorLogger.getLevel();
        try {
            jobRunShell.setLevel(Level.OFF);
            errorLogger.setLevel(Level.OFF);
            testCaptureInterruptedException(1);
            testCaptureInterruptedException(2);
        } finally {
            jobRunShell.setLevel(originJobRunShellLevel);
            errorLogger.setLevel(originErrorLoggerLevel);
        }
    }
    
    @SuppressWarnings({"InfiniteLoopStatement", "BusyWait"})
    private void testCaptureInterruptedException(final int shardingTotalCount) {
        String jobName = "testTaskCaptureInterruptedTask" + shardingTotalCount;
        AtomicBoolean captured = new AtomicBoolean(false);
        AtomicBoolean running = new AtomicBoolean(false);
        String cronExpression = "0/1 * * * * ?";
        SimpleJob job = shardingContext -> {
            try {
                running.set(true);
                while (true) {
                    Thread.sleep(100L);
                }
            } catch (final InterruptedException ex) {
                captured.set(true);
                Thread.currentThread().interrupt();
            }
        };
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, job, JobConfiguration.newBuilder(jobName, shardingTotalCount).cron(cronExpression).build());
        bootstrap.schedule();
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).ignoreExceptions().until(running::get);
        bootstrap.shutdown();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).ignoreExceptions().until(captured::get);
    }
    
    @Test
    void assertRemove() {
        String jobName = "testRemoveScheduleJob";
        AtomicInteger executedCount = new AtomicInteger();
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> executedCount.incrementAndGet(),
                JobConfiguration.newBuilder(jobName, 1).cron("0/5 * * * * ?").build());
        bootstrap.schedule();
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> executedCount.get() > 0);
        assertTrue(regCenter.isExisted("/" + jobName));
        bootstrap.remove();
        int executedCountWhenRemoved = executedCount.get();
        assertTrue(JobRegistry.getInstance().isShutdown(jobName));
        assertFalse(regCenter.isExisted("/" + jobName));
        Awaitility.await().during(3L, TimeUnit.SECONDS).atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> {
            assertFalse(regCenter.isExisted("/" + jobName));
            assertThat(executedCount.get(), is(executedCountWhenRemoved));
        });
        assertDoesNotThrow(bootstrap::remove);
    }
    
    @Test
    void assertRemoveSameAsShutdownAndRemovingJobByOtherClient() {
        ZookeeperRegistryCenter otherRegCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(testingServer.getConnectString(), "elasticjob-test"));
        otherRegCenter.init();
        try {
            ScheduleJobBootstrap removedJob = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
            }, JobConfiguration.newBuilder("testRemoveJob", 1).cron("0 0 0 1 1 ? 2099").build());
            ScheduleJobBootstrap shutdownJob = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
            }, JobConfiguration.newBuilder("testRemoveJob2", 1).cron("0 0 0 1 1 ? 2099").build());
            removedJob.schedule();
            shutdownJob.schedule();
            removedJob.remove();
            shutdownJob.shutdown();
            otherRegCenter.remove("/testRemoveJob2");
            assertFalse(otherRegCenter.isExisted("/testRemoveJob"));
            assertFalse(otherRegCenter.isExisted("/testRemoveJob2"));
            assertTrue(otherRegCenter.getChildrenKeys("/").isEmpty());
        } finally {
            otherRegCenter.close();
        }
    }
    
    @Test
    void assertRemoveKeepsOtherJobs() {
        ScheduleJobBootstrap removedJob = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("testRemoveJob", 1).cron("0 0 0 1 1 ? 2099").build());
        ScheduleJobBootstrap otherJob = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("testRemoveJobOther", 1).cron("0 0 0 1 1 ? 2099").build());
        removedJob.schedule();
        otherJob.schedule();
        try {
            removedJob.remove();
            assertFalse(regCenter.isExisted("/testRemoveJob"));
            assertTrue(regCenter.isExisted("/testRemoveJobOther/config"));
            assertFalse(JobRegistry.getInstance().isShutdown("testRemoveJobOther"));
        } finally {
            otherJob.shutdown();
        }
    }
    
    @Test
    void assertRemoveWaitsForRunningItemsOfOtherInstancesBeforeShuttingThemDown() throws Exception {
        String jobName = "testRemoveWaitForRunningItems";
        ScheduleJobBootstrap bootstrap = createIdleJob(jobName, 30000L);
        registerOtherInstance(jobName);
        regCenter.persistEphemeral("/" + jobName + "/sharding/0/running", OTHER_INSTANCE_ID);
        CompletableFuture<Void> removing = CompletableFuture.runAsync(bootstrap::remove);
        Thread.sleep(1000L);
        assertFalse(removing.isDone());
        assertThat(regCenter.getDirectly("/" + jobName + "/servers/" + OTHER_SERVER_IP), is("DISABLED"));
        assertTrue(regCenter.isExisted("/" + jobName + "/instances/" + OTHER_INSTANCE_ID));
        regCenter.remove("/" + jobName + "/sharding/0/running");
        removing.get(30L, TimeUnit.SECONDS);
        assertFalse(regCenter.isExisted("/" + jobName));
    }
    
    @Test
    void assertRemoveGivesUpWaitingForRunningItemsAfterMaxWaitMillis() {
        String jobName = "testRemoveGiveUpWaiting";
        ScheduleJobBootstrap bootstrap = createIdleJob(jobName, 1000L);
        registerOtherInstance(jobName);
        regCenter.persistEphemeral("/" + jobName + "/sharding/0/running", OTHER_INSTANCE_ID);
        long startNanos = System.nanoTime();
        bootstrap.remove();
        assertTrue(getElapsedMillis(startNanos) >= 1000L);
        assertFalse(regCenter.isExisted("/" + jobName));
        assertTrue(JobRegistry.getInstance().isShutdown(jobName));
    }
    
    @Test
    void assertRemoveDoesNotWaitForRunningItemsOfOfflineInstances() {
        String jobName = "testRemoveIgnoreOfflineRunningItems";
        ScheduleJobBootstrap bootstrap = createIdleJob(jobName, 30000L);
        regCenter.persistEphemeral("/" + jobName + "/sharding/0/running", OTHER_INSTANCE_ID);
        long startNanos = System.nanoTime();
        bootstrap.remove();
        assertThat(getElapsedMillis(startNanos), lessThan(10000L));
        assertFalse(regCenter.isExisted("/" + jobName));
    }
    
    @Test
    void assertRemoveWaitsForOtherInstancesToShutDown() throws Exception {
        String jobName = "testRemoveWaitForOtherInstances";
        ScheduleJobBootstrap bootstrap = createIdleJob(jobName, 30000L);
        registerOtherInstance(jobName);
        final CompletableFuture<Void> removing = CompletableFuture.runAsync(bootstrap::remove);
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).pollInterval(10L, TimeUnit.MILLISECONDS)
                .until(() -> !regCenter.isExisted("/" + jobName + "/instances/" + OTHER_INSTANCE_ID));
        Thread.sleep(ShutdownListenerManager.SHUTDOWN_CONFIRMATION_DELAY_MILLISECONDS);
        assertTrue(regCenter.isExisted("/" + jobName + "/config"));
        removing.get(30L, TimeUnit.SECONDS);
        assertFalse(regCenter.isExisted("/" + jobName));
    }
    
    @Test
    void assertRemoveReturnsOnceRunningItemsFinished() throws InterruptedException {
        assertRemoveWhileItemsRunning("testRemoveWhileItemRunning", 1, true);
        assertRemoveWhileItemsRunning("testRemoveWhileItemsRunning", 2, true);
        assertRemoveWhileItemsRunning("testRemoveWhileItemsRunningWithoutMonitorExecution", 2, false);
    }
    
    private void assertRemoveWhileItemsRunning(final String jobName, final int shardingTotalCount, final boolean monitorExecution) throws InterruptedException {
        CountDownLatch started = new CountDownLatch(shardingTotalCount);
        AtomicInteger finishedCount = new AtomicInteger();
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
            started.countDown();
            sleepIgnoringInterrupts(2000L);
            finishedCount.incrementAndGet();
        }, JobConfiguration.newBuilder(jobName, shardingTotalCount).cron("0/1 * * * * ?").misfire(false).monitorExecution(monitorExecution).maxWaitMillis(30000L).build());
        bootstrap.schedule();
        assertTrue(started.await(30L, TimeUnit.SECONDS));
        long startNanos = System.nanoTime();
        bootstrap.remove();
        assertThat(finishedCount.get(), is(shardingTotalCount));
        assertThat(getElapsedMillis(startNanos), lessThan(15000L));
        assertFalse(regCenter.isExisted("/" + jobName));
    }
    
    @Test
    void assertRemoveDoesNotRunMisfiredItemsAgain() throws InterruptedException {
        String jobName = "testRemoveWithMisfiredItems";
        AtomicInteger executedCount = new AtomicInteger();
        CountDownLatch secondExecutionStarted = new CountDownLatch(1);
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
            if (2 == executedCount.incrementAndGet()) {
                secondExecutionStarted.countDown();
            }
            sleepSwallowingInterrupts(2500L);
        }, JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").maxWaitMillis(30000L).build());
        bootstrap.schedule();
        // The first execution misses fire times, which the second one is going to run after its own
        assertTrue(secondExecutionStarted.await(30L, TimeUnit.SECONDS));
        bootstrap.remove();
        assertThat(executedCount.get(), is(2));
        assertFalse(regCenter.isExisted("/" + jobName));
    }
    
    @Test
    void assertRemoveFromInsideJob() throws ExecutionException, InterruptedException, TimeoutException {
        String jobName = "testRemoveFromInsideJob";
        AtomicReference<ScheduleJobBootstrap> bootstrap = new AtomicReference<>();
        CompletableFuture<Boolean> interruptedAfterRemove = new CompletableFuture<>();
        bootstrap.set(new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
            bootstrap.get().remove();
            interruptedAfterRemove.complete(Thread.currentThread().isInterrupted());
        }, JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").maxWaitMillis(30000L).build()));
        bootstrap.get().schedule();
        assertTrue(interruptedAfterRemove.get(15L, TimeUnit.SECONDS));
        assertFalse(regCenter.isExisted("/" + jobName));
    }
    
    @Test
    void assertRemoveFromInsideJobWaitsForOtherLocalItems() throws ExecutionException, InterruptedException, TimeoutException {
        String jobName = "testRemoveFromInsideJobWithItems";
        AtomicReference<ScheduleJobBootstrap> bootstrap = new AtomicReference<>();
        CountDownLatch otherItemStarted = new CountDownLatch(1);
        AtomicBoolean otherItemFinished = new AtomicBoolean();
        CompletableFuture<Boolean> otherItemFinishedWhenRemoved = new CompletableFuture<>();
        bootstrap.set(new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
            if (1 == shardingContext.getShardingItem()) {
                otherItemStarted.countDown();
                sleepIgnoringInterrupts(2000L);
                otherItemFinished.set(true);
                return;
            }
            awaitUninterruptibly(otherItemStarted);
            bootstrap.get().remove();
            otherItemFinishedWhenRemoved.complete(otherItemFinished.get());
        }, JobConfiguration.newBuilder(jobName, 2).cron("0/1 * * * * ?").misfire(false).maxWaitMillis(30000L).build()));
        bootstrap.get().schedule();
        assertTrue(otherItemFinishedWhenRemoved.get(15L, TimeUnit.SECONDS));
        assertFalse(regCenter.isExisted("/" + jobName));
    }
    
    @Test
    void assertRemoveOnInterruptedThread() {
        String jobName = "testRemoveOnInterruptedThread";
        ScheduleJobBootstrap bootstrap = createIdleJob(jobName, 30000L);
        Thread.currentThread().interrupt();
        bootstrap.remove();
        assertTrue(Thread.interrupted());
        assertFalse(regCenter.isExisted("/" + jobName));
    }
    
    @Test
    void assertRemoveStopsWaitingWhenInterrupted() throws InterruptedException {
        String jobName = "testRemoveInterruptedWhileWaiting";
        ScheduleJobBootstrap bootstrap = createIdleJob(jobName, 30000L);
        registerOtherInstance(jobName);
        regCenter.persistEphemeral("/" + jobName + "/sharding/0/running", OTHER_INSTANCE_ID);
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread removing = new Thread(() -> {
            bootstrap.remove();
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        removing.start();
        // Interrupt the thread only once it is in the loop which waits for the running nodes, a fixed sleep is not enough on a slow machine.
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> Arrays.stream(removing.getStackTrace())
                .anyMatch(each -> "waitForRunningItemsFinished".equals(each.getMethodName())));
        removing.interrupt();
        removing.join(15000L);
        assertFalse(removing.isAlive());
        assertTrue(interrupted.get());
        assertFalse(regCenter.isExisted("/" + jobName));
    }
    
    @Test
    void assertRemoveFailsWhenRegistryCenterClosed() {
        String jobName = "testRemoveWithClosedRegistryCenter";
        ZookeeperRegistryCenter closedRegCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(testingServer.getConnectString(), "elasticjob-test"));
        closedRegCenter.init();
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(closedRegCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").build());
        bootstrap.schedule();
        bootstrap.shutdown();
        closedRegCenter.close();
        assertThrows(JobSystemException.class, bootstrap::remove);
        assertTrue(regCenter.isExisted("/" + jobName + "/config"));
    }
    
    @Test
    void assertRemoveAgainKeepsJobCreatedWithSameName() {
        String jobName = "testRemoveAgain";
        ScheduleJobBootstrap removedJob = createIdleJob(jobName, 30000L);
        removedJob.remove();
        ScheduleJobBootstrap newJob = createIdleJob(jobName, 30000L);
        try {
            removedJob.remove();
            assertTrue(regCenter.isExisted("/" + jobName + "/config"));
            assertFalse(JobRegistry.getInstance().isShutdown(jobName));
            Awaitility.await().during(ShutdownListenerManager.SHUTDOWN_CONFIRMATION_DELAY_MILLISECONDS + 1000L, TimeUnit.MILLISECONDS).atMost(10L, TimeUnit.SECONDS)
                    .until(() -> !JobRegistry.getInstance().isShutdown(jobName) && regCenter.isExisted("/" + jobName + "/config"));
        } finally {
            newJob.shutdown();
        }
    }
    
    @Test
    void assertReleaseResourcesWhenInstanceRemovedByOthers() {
        String jobName = "testReleaseResourcesWhenInstanceRemoved";
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").build());
        bootstrap.schedule();
        Object setUpFacade = ReflectionUtils.getFieldValue(ReflectionUtils.getFieldValue(bootstrap, "jobScheduler"), "setUpFacade");
        ReconcileService reconcileService = (ReconcileService) ReflectionUtils.getFieldValue(setUpFacade, "reconcileService");
        Object jobExecutor = ReflectionUtils.getFieldValue(ReflectionUtils.getFieldValue(bootstrap, "jobScheduler"), "jobExecutor");
        ExecutorService executorService = (ExecutorService) ReflectionUtils.getFieldValue(ReflectionUtils.getFieldValue(jobExecutor, "executorServiceReloader"), "executorService");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(reconcileService::isRunning);
        ZookeeperRegistryCenter otherRegCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(testingServer.getConnectString(), "elasticjob-test"));
        otherRegCenter.init();
        try {
            otherRegCenter.remove("/" + jobName + "/instances");
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> {
                assertTrue(JobRegistry.getInstance().isShutdown(jobName));
                assertFalse(reconcileService.isRunning());
                assertTrue(executorService.isShutdown());
            });
        } finally {
            otherRegCenter.close();
        }
    }
    
    @Test
    void assertReleaseResourcesWhenInstanceRemovedByOthersAndShutdownPluginFails() {
        String jobName = "testReleaseResourcesWhenShutdownPluginFails";
        CoordinatorRegistryCenter failingRegCenter = mock(CoordinatorRegistryCenter.class, AdditionalAnswers.delegatesTo(regCenter));
        // The registry center fails the plugin of the scheduler, which runs after the job is removed from the registry of this instance
        doAnswer(invocation -> {
            if (null == JobRegistry.getInstance().getJobScheduleController(jobName)) {
                throw new RegException(new IllegalStateException("Registry center failed."));
            }
            return regCenter.isExisted(invocation.getArgument(0));
        }).when(failingRegCenter).isExisted(startsWith("/" + jobName + "/instances/"));
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(failingRegCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").build());
        bootstrap.schedule();
        Object jobScheduler = ReflectionUtils.getFieldValue(bootstrap, "jobScheduler");
        ReconcileService reconcileService = (ReconcileService) ReflectionUtils.getFieldValue(ReflectionUtils.getFieldValue(jobScheduler, "setUpFacade"), "reconcileService");
        Object executorServiceReloader = ReflectionUtils.getFieldValue(ReflectionUtils.getFieldValue(jobScheduler, "jobExecutor"), "executorServiceReloader");
        ExecutorService executorService = (ExecutorService) ReflectionUtils.getFieldValue(executorServiceReloader, "executorService");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(reconcileService::isRunning);
        regCenter.remove("/" + jobName + "/instances");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> {
            assertFalse(reconcileService.isRunning());
            assertTrue(executorService.isShutdown());
            assertThat(JobRegistry.getInstance().getRegCenter(jobName), nullValue());
        });
    }
    
    @Test
    void assertPausedJobShutsDownWhenInstanceRemovedByOthers() {
        String jobName = "testShutdownPausedJob";
        ScheduleJobBootstrap bootstrap = createIdleJob(jobName, 30000L);
        try {
            bootstrap.pause();
            regCenter.remove("/" + jobName + "/instances");
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(jobName));
        } finally {
            bootstrap.shutdown();
        }
    }
    
    private ScheduleJobBootstrap createIdleJob(final String jobName, final long maxWaitMillis) {
        ScheduleJobBootstrap result = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").maxWaitMillis(maxWaitMillis).build());
        result.schedule();
        return result;
    }
    
    private void registerOtherInstance(final String jobName) {
        regCenter.persist("/" + jobName + "/servers/" + OTHER_SERVER_IP, "ENABLED");
        regCenter.persistEphemeral("/" + jobName + "/instances/" + OTHER_INSTANCE_ID, "jobInstanceId: " + OTHER_INSTANCE_ID + "\nserverIp: " + OTHER_SERVER_IP + "\n");
    }
    
    private static long getElapsedMillis(final long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }
    
    private static void sleepIgnoringInterrupts(final long millis) {
        long startNanos = System.nanoTime();
        boolean interrupted = false;
        while (getElapsedMillis(startNanos) < millis) {
            try {
                Thread.sleep(50L);
            } catch (final InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
    
    private static void sleepSwallowingInterrupts(final long millis) {
        sleepIgnoringInterrupts(millis);
        Thread.interrupted();
    }
    
    private static void awaitUninterruptibly(final CountDownLatch latch) {
        try {
            assertTrue(latch.await(10L, TimeUnit.SECONDS));
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
    
    @Test
    void assertConstructorFailedWithoutCronAndFixedRate() {
        assertThrows(IllegalArgumentException.class, () -> new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("testScheduleWithoutCronAndFixedRate", 1).build()));
    }
    
    @Test
    void assertScheduleWithFixedRate() throws SchedulerException {
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("testScheduleWithFixedRate", 1).fixedRateMillis(60_000L).build());
        try {
            bootstrap.schedule();
            Scheduler scheduler = getScheduler(bootstrap);
            assertTrue(scheduler.isStarted());
            SimpleTrigger actual = (SimpleTrigger) scheduler.getTrigger(TriggerKey.triggerKey("testScheduleWithFixedRate"));
            assertThat(actual.getRepeatInterval(), is(60_000L));
            assertThat(actual.getRepeatCount(), is(SimpleTrigger.REPEAT_INDEFINITELY));
            assertThat(actual.getStartTime().getTime() % 60_000L, is(0L));
        } finally {
            bootstrap.shutdown();
        }
    }
    
    @Test
    void assertScheduleWithFixedRateByAnnotation() throws SchedulerException {
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, new FixedRateAnnotationJob());
        try {
            bootstrap.schedule();
            SimpleTrigger actual = (SimpleTrigger) getScheduler(bootstrap).getTrigger(TriggerKey.triggerKey("testScheduleWithFixedRateByAnnotation"));
            assertThat(actual.getRepeatInterval(), is(90_000L));
        } finally {
            bootstrap.shutdown();
        }
    }
    
    @Test
    void assertScheduleWithCronStillUsesCronTrigger() throws SchedulerException {
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("testScheduleWithCron", 1).cron("0 0 0 1 1 ?").build());
        try {
            bootstrap.schedule();
            assertThat(getScheduler(bootstrap).getTrigger(TriggerKey.triggerKey("testScheduleWithCron")), instanceOf(CronTrigger.class));
        } finally {
            bootstrap.shutdown();
        }
    }
    
    @Test
    void assertScheduleAppliesCronChangedAfterConstruction() throws SchedulerException {
        String jobName = "testScheduleWithChangedCron";
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2098").build());
        try {
            String configPath = "/" + jobName + "/config";
            regCenter.update(configPath, regCenter.getDirectly(configPath).replace("2098", "2099"));
            bootstrap.schedule();
            CronTrigger actual = (CronTrigger) getScheduler(bootstrap).getTrigger(TriggerKey.triggerKey(jobName));
            assertThat(actual.getCronExpression(), is("0 0 0 1 1 ? 2099"));
        } finally {
            bootstrap.shutdown();
        }
    }
    
    private Scheduler getScheduler(final ScheduleJobBootstrap bootstrap) {
        JobScheduler jobScheduler = (JobScheduler) ReflectionUtils.getFieldValue(bootstrap, "jobScheduler");
        return (Scheduler) ReflectionUtils.getFieldValue(jobScheduler.getJobScheduleController(), "scheduler");
    }
    
    @ElasticJobConfiguration(jobName = "testScheduleWithFixedRateByAnnotation", shardingTotalCount = 1, fixedRateMillis = 90_000L)
    private static final class FixedRateAnnotationJob implements SimpleJob {
        
        @Override
        public void execute(final ShardingContext shardingContext) {
        }
    }
}
