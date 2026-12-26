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

import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.stubbing.Answer;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.impl.matchers.KeyMatcher;
import org.quartz.listeners.JobListenerSupport;

import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class OneOffJobBootstrapShutdownTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void init() {
        EMBED_TESTING_SERVER.start();
        ZookeeperConfiguration zkConfig = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), OneOffJobBootstrapShutdownTest.class.getSimpleName());
        zkRegCenter = new ZookeeperRegistryCenter(zkConfig);
        zkRegCenter.init();
    }
    
    @AfterAll
    static void tearDown() {
        zkRegCenter.close();
    }
    
    @Test
    void assertShutdownByOwnShardingItemWithExecutionTimeout() throws InterruptedException {
        String jobName = "test_one_off_job_shutdown_by_own_item_with_timeout";
        CountDownLatch shutdownReturned = new CountDownLatch(1);
        AtomicReference<Thread> itemThread = new AtomicReference<>();
        AtomicReference<OneOffJobBootstrap> bootstrap = new AtomicReference<>();
        Answer<Object> delegate = AdditionalAnswers.delegatesTo(zkRegCenter);
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class, invocation -> {
            // Slow down the registry center for the sharding item, so that the interruption of the scheduler thread arrives before the shutdown is finished.
            if (Thread.currentThread() == itemThread.get()) {
                Uninterruptibles.sleepUninterruptibly(100L, TimeUnit.MILLISECONDS);
            }
            return delegate.answer(invocation);
        });
        bootstrap.set(new OneOffJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
            if (0 == shardingContext.getShardingItem()) {
                itemThread.set(Thread.currentThread());
                bootstrap.get().shutdown();
                itemThread.set(null);
                shutdownReturned.countDown();
            }
        }, JobConfiguration.newBuilder(jobName, 2).executionTimeoutMillis(60_000L).build()));
        bootstrap.get().execute();
        assertTrue(shutdownReturned.await(60L, TimeUnit.SECONDS));
        assertThat(zkRegCenter.getChildrenKeys("/" + jobName + "/instances").size(), is(0));
        assertFalse(zkRegCenter.isExisted("/" + jobName + "/leader/election/instance"));
    }
    
    @Test
    void assertShutdownKeepsRunningNodesWhileShardingItemsAreStillExecuting() throws InterruptedException, SchedulerException {
        String jobName = "test_one_off_job_shutdown_with_items_still_executing";
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(release);
        }, JobConfiguration.newBuilder(jobName, 2).build());
        bootstrap.execute();
        assertTrue(started.await(30L, TimeUnit.SECONDS));
        CountDownLatch executionReturned = listenToExecutionReturned(jobName);
        bootstrap.shutdown();
        try {
            // The shutdown interrupts the execution, which returns while the sharding items are still executing, so the running nodes are final once it has returned.
            assertTrue(executionReturned.await(30L, TimeUnit.SECONDS));
            assertTrue(zkRegCenter.isExisted("/" + jobName + "/sharding/0/running"), "item 0 is still executing, its running node has to be kept");
        } finally {
            release.countDown();
        }
    }
    
    @Test
    void assertShutdownKeepsRunningNodesWhenConnectionIsReconnectedWhileShardingItemsAreStillExecuting() throws InterruptedException, SchedulerException {
        String jobName = "test_one_off_job_reconnected_with_items_still_executing";
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<ConnectionStateChangedEventListener> connectionStateListener = new AtomicReference<>();
        Answer<Object> delegate = AdditionalAnswers.delegatesTo(zkRegCenter);
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class, invocation -> {
            if ("addConnectionStateChangedEventListener".equals(invocation.getMethod().getName())) {
                connectionStateListener.set(invocation.getArgument(1));
            }
            // The listener restores the job before it returns, so that the running nodes are checked after the restoration.
            return "isReportingConnectionStatesOnCurrentThread".equals(invocation.getMethod().getName()) ? Boolean.FALSE : delegate.answer(invocation);
        });
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(release);
        }, JobConfiguration.newBuilder(jobName, 2).build());
        try {
            bootstrap.execute();
            assertTrue(started.await(30L, TimeUnit.SECONDS));
            assertNotNull(connectionStateListener.get());
            // The connection is restored while the sharding items are still executing, which must not clear their running nodes.
            connectionStateListener.get().onStateChanged(regCenter, ConnectionStateChangedEventListener.State.RECONNECTED);
            CountDownLatch executionReturned = listenToExecutionReturned(jobName);
            bootstrap.shutdown();
            // The shutdown interrupts the execution, which returns while the sharding items are still executing, so the running nodes are final once it has returned.
            assertTrue(executionReturned.await(30L, TimeUnit.SECONDS));
            assertTrue(zkRegCenter.isExisted("/" + jobName + "/sharding/0/running"), "item 0 is still executing, its running node has to be kept");
            assertTrue(zkRegCenter.isExisted("/" + jobName + "/sharding/1/running"), "item 1 is still executing, its running node has to be kept");
        } finally {
            release.countDown();
        }
    }
    
    @Test
    void assertShutdownWaitsForRestorationWhichIsWritingNodesOfJob() throws InterruptedException {
        String jobName = "test_one_off_job_shutdown_during_restoration";
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean slow = new AtomicBoolean();
        AtomicReference<ConnectionStateChangedEventListener> connectionStateListener = new AtomicReference<>();
        Answer<Object> delegate = AdditionalAnswers.delegatesTo(zkRegCenter);
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class, invocation -> {
            if ("addConnectionStateChangedEventListener".equals(invocation.getMethod().getName())) {
                connectionStateListener.set(invocation.getArgument(1));
            }
            // The restoration writes the instance node slowly, as by a call which is retried.
            if ("persistEphemeral".equals(invocation.getMethod().getName()) && invocation.<String>getArgument(0).contains("/instances/") && slow.compareAndSet(true, false)) {
                restoring.countDown();
                Uninterruptibles.awaitUninterruptibly(release);
            }
            return delegate.answer(invocation);
        });
        final OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).build());
        slow.set(true);
        connectionStateListener.get().onStateChanged(regCenter, ConnectionStateChangedEventListener.State.RECONNECTED);
        assertTrue(restoring.await(30L, TimeUnit.SECONDS));
        Thread shutdown = new Thread(bootstrap::shutdown);
        shutdown.start();
        shutdown.join(1000L);
        try {
            assertTrue(shutdown.isAlive(), "the shutdown has to wait for the restoration, which is still writing");
        } finally {
            release.countDown();
            shutdown.join(TimeUnit.SECONDS.toMillis(30L));
        }
        assertFalse(shutdown.isAlive());
        assertThat(zkRegCenter.getChildrenKeys("/" + jobName + "/instances").size(), is(0));
    }
    
    @Test
    void assertShutdownRemovesRunningNodeOfShardingItemWhichHasFinished() throws InterruptedException {
        String jobName = "test_one_off_job_shutdown_with_item_finished";
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Thread> blockedItemThread = new AtomicReference<>();
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
            // Sharding item 0 returns at once, but the execution still waits for sharding item 1, which is still executing when the job is shut down.
            if (1 == shardingContext.getShardingItem()) {
                blockedItemThread.set(Thread.currentThread());
                started.countDown();
                Uninterruptibles.awaitUninterruptibly(release);
            } else {
                started.countDown();
            }
        }, JobConfiguration.newBuilder(jobName, 2).build());
        try {
            bootstrap.execute();
            assertTrue(started.await(30L, TimeUnit.SECONDS));
            // Sharding item 0 has finished once no other thread than the one of sharding item 1 is processing sharding items.
            ElasticJobExecutor executor = getJobExecutor(bootstrap);
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> !executor.isProcessingItems(Collections.singletonList(blockedItemThread.get())));
            bootstrap.shutdown();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/0/running")));
            assertTrue(zkRegCenter.isExisted("/" + jobName + "/sharding/1/running"), "item 1 is still executing, its running node has to be kept");
        } finally {
            release.countDown();
        }
    }
    
    @Test
    void assertShutdownReleasesRunningNodeOfShardingItemWhichReturnsAfterShutdown() throws InterruptedException {
        String jobName = "test_one_off_job_shutdown_then_item_returns";
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
            started.countDown();
            if (1 == shardingContext.getShardingItem()) {
                Uninterruptibles.awaitUninterruptibly(release);
            }
        }, JobConfiguration.newBuilder(jobName, 2).build());
        try {
            bootstrap.execute();
            assertTrue(started.await(30L, TimeUnit.SECONDS));
            bootstrap.shutdown();
            // Sharding item 1 is still executing, so its running node is kept for the others.
            assertTrue(zkRegCenter.isExisted("/" + jobName + "/sharding/1/running"), "item 1 is still executing, its running node has to be kept");
            release.countDown();
            // Once it returns on this instance, nobody runs it any more on this instance, so its running node is released.
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/1/running")));
        } finally {
            release.countDown();
        }
    }
    
    @Test
    void assertShutdownKeepsRunningNodeOfQueuedShardingItemWhenFailoverIsEnabled() throws InterruptedException, SchedulerException {
        String jobName = "test_one_off_job_shutdown_with_queued_item_and_failover";
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(release);
        }, JobConfiguration.newBuilder(jobName, 2).failover(true).jobExecutorThreadPoolSizeProviderType("SINGLE_THREAD").build());
        bootstrap.execute();
        assertTrue(started.await(30L, TimeUnit.SECONDS));
        final CountDownLatch executionReturned = listenToExecutionReturned(jobName);
        // Sharding item 1 is queued behind sharding item 0, so the shutdown drops it without running it.
        bootstrap.shutdown();
        release.countDown();
        // The running node of sharding item 0 is removed once it returns, so the execution has finished with it by then.
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).untilAsserted(() -> assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/0/running")));
        // The execution decides the running node of sharding item 1 when it returns after the interruption, so wait for it to return before checking the node.
        assertTrue(executionReturned.await(30L, TimeUnit.SECONDS));
        assertTrue(zkRegCenter.isExisted("/" + jobName + "/sharding/1/running"), "ZooKeeper keeps the node of an item which has not started, so the failover of another instance can take it over");
    }
    
    @Test
    void assertShutdownReleasesRunningNodeOfQueuedShardingItemWhenFailoverIsDisabled() throws InterruptedException {
        String jobName = "test_one_off_job_shutdown_with_queued_item_without_failover";
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(release);
        }, JobConfiguration.newBuilder(jobName, 2).jobExecutorThreadPoolSizeProviderType("SINGLE_THREAD").build());
        bootstrap.execute();
        assertTrue(started.await(30L, TimeUnit.SECONDS));
        // Sharding item 1 is queued behind sharding item 0, so the shutdown drops it without running it.
        bootstrap.shutdown();
        release.countDown();
        // The running node of sharding item 0 is removed once the job has reported the completion of its sharding items, so the running node of sharding item 1 is final by then.
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).untilAsserted(() -> assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/0/running")));
        Awaitility.await().atMost(30L, TimeUnit.SECONDS)
                .untilAsserted(() -> assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/1/running"), "item 1 has not started, so its running node is released"));
    }
    
    @Test
    void assertInterruptionByJobDoesNotLeaveRunningNode() throws InterruptedException {
        String jobName = "test_one_off_job_interrupted_by_itself";
        CountDownLatch executed = new CountDownLatch(1);
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
            Thread.currentThread().interrupt();
            executed.countDown();
        }, JobConfiguration.newBuilder(jobName, 1).build());
        try {
            bootstrap.execute();
            assertTrue(executed.await(30L, TimeUnit.SECONDS));
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/0/running")));
        } finally {
            bootstrap.shutdown();
        }
    }
    
    // The latch counts down once the execution of the job has returned, which is the job thread finishing what it does after the shutdown.
    private static CountDownLatch listenToExecutionReturned(final String jobName) throws SchedulerException {
        CountDownLatch result = new CountDownLatch(1);
        Scheduler scheduler = (Scheduler) ReflectionUtils.getFieldValue(JobRegistry.getInstance().getJobScheduleController(jobName), "scheduler");
        scheduler.getListenerManager().addJobListener(new JobListenerSupport() {
            
            @Override
            public String getName() {
                return jobName + "_ExecutionReturnedListener";
            }
            
            @Override
            public void jobWasExecuted(final JobExecutionContext context, final JobExecutionException jobException) {
                result.countDown();
            }
        }, KeyMatcher.keyEquals(JobKey.jobKey(jobName)));
        return result;
    }
    
    private static ElasticJobExecutor getJobExecutor(final OneOffJobBootstrap bootstrap) {
        return (ElasticJobExecutor) ReflectionUtils.getFieldValue(ReflectionUtils.getFieldValue(bootstrap, "jobScheduler"), "jobExecutor");
    }
}
