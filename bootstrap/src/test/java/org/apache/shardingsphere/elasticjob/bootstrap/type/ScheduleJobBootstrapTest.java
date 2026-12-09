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
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.reconcile.ReconcileService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.quartz.core.JobRunShell;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Slf4j
class ScheduleJobBootstrapTest {
    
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
    void assertRemoveWaitsForRunningItemsOfOtherInstances() throws Exception {
        String jobName = "testRemoveWaitForRunningItems";
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").maxWaitMillis(30000L).build());
        bootstrap.schedule();
        regCenter.persistEphemeral("/" + jobName + "/sharding/0/running", "otherInstance");
        CompletableFuture<Void> removing = CompletableFuture.runAsync(bootstrap::remove);
        Thread.sleep(1000L);
        assertFalse(removing.isDone());
        assertTrue(regCenter.isExisted("/" + jobName));
        regCenter.remove("/" + jobName + "/sharding/0/running");
        removing.get(10L, TimeUnit.SECONDS);
        assertFalse(regCenter.isExisted("/" + jobName));
    }
    
    @Test
    void assertRemoveGivesUpWaitingForRunningItemsAfterMaxWaitMillis() {
        String jobName = "testRemoveGiveUpWaiting";
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").maxWaitMillis(1000L).build());
        bootstrap.schedule();
        regCenter.persistEphemeral("/" + jobName + "/sharding/0/running", "otherInstance");
        long startNanos = System.nanoTime();
        bootstrap.remove();
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos) >= 1000L);
        assertFalse(regCenter.isExisted("/" + jobName));
        assertTrue(JobRegistry.getInstance().isShutdown(jobName));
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
}
