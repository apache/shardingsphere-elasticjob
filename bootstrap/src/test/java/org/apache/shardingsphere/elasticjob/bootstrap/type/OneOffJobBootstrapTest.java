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
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class OneOffJobBootstrapTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static final int SHARDING_TOTAL_COUNT = 3;
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void init() {
        EMBED_TESTING_SERVER.start();
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), OneOffJobBootstrapTest.class.getSimpleName());
        zkRegCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
        zkRegCenter.init();
    }
    
    @AfterAll
    static void tearDown() {
        zkRegCenter.close();
    }
    
    @Test
    void assertConfigFailedWithCron() {
        assertThrows(IllegalArgumentException.class, () -> new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("test_one_off_job_execute_with_config_cron", SHARDING_TOTAL_COUNT).cron("0/5 * * * * ?").build()));
    }
    
    @Test
    void assertExecute() {
        AtomicInteger counter = new AtomicInteger(0);
        final OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(zkRegCenter,
                (SimpleJob) shardingContext -> counter.incrementAndGet(), JobConfiguration.newBuilder("test_one_off_job_execute", SHARDING_TOTAL_COUNT).build());
        oneOffJobBootstrap.execute();
        blockUtilFinish(oneOffJobBootstrap, counter);
        assertThat(counter.get(), is(SHARDING_TOTAL_COUNT));
        ((JobScheduler) ReflectionUtils.getFieldValue(oneOffJobBootstrap, "jobScheduler")).shutdown();
    }
    
    @Test
    void assertShutdown() throws SchedulerException {
        OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("test_one_off_job_shutdown", SHARDING_TOTAL_COUNT).build());
        oneOffJobBootstrap.shutdown();
        assertTrue(getScheduler(oneOffJobBootstrap).isShutdown());
    }
    
    @Test
    void assertRemove() throws SchedulerException {
        AtomicInteger counter = new AtomicInteger(0);
        String jobName = "test_one_off_job_remove";
        OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(zkRegCenter,
                (SimpleJob) shardingContext -> counter.incrementAndGet(), JobConfiguration.newBuilder(jobName, SHARDING_TOTAL_COUNT).build());
        oneOffJobBootstrap.execute();
        blockUtilFinish(oneOffJobBootstrap, counter);
        assertThat(counter.get(), is(SHARDING_TOTAL_COUNT));
        assertTrue(zkRegCenter.isExisted("/" + jobName));
        oneOffJobBootstrap.remove();
        assertTrue(getScheduler(oneOffJobBootstrap).isShutdown());
        assertTrue(JobRegistry.getInstance().isShutdown(jobName));
        assertFalse(zkRegCenter.isExisted("/" + jobName));
        oneOffJobBootstrap.execute();
        Awaitility.await().during(2L, TimeUnit.SECONDS).atMost(5L, TimeUnit.SECONDS).untilAsserted(() -> {
            assertThat(counter.get(), is(SHARDING_TOTAL_COUNT));
            assertFalse(zkRegCenter.isExisted("/" + jobName));
        });
    }
    
    @Test
    void assertShutdownByOwnShardingItemWithExecutionTimeout() throws InterruptedException {
        String jobName = "test_one_off_job_shutdown_by_own_item_with_timeout";
        CountDownLatch shutdownReturned = new CountDownLatch(1);
        AtomicReference<Thread> itemThread = new AtomicReference<>();
        AtomicReference<OneOffJobBootstrap> bootstrap = new AtomicReference<>();
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class, invocation -> {
            // Slow down the registry center for the sharding item, so that the interruption of the scheduler thread arrives before the shutdown is finished.
            if (Thread.currentThread() == itemThread.get()) {
                Uninterruptibles.sleepUninterruptibly(100L, TimeUnit.MILLISECONDS);
            }
            return invocation.getMethod().invoke(zkRegCenter, invocation.getArguments());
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
    void assertShutdownClearsRunningNodeWithExecutionTimeout() throws InterruptedException {
        String jobName = "test_one_off_job_shutdown_with_timeout";
        CountDownLatch started = new CountDownLatch(1);
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
            started.countDown();
            try {
                Thread.sleep(60_000L);
            } catch (final InterruptedException ex) {
                throw new IllegalStateException(ex);
            }
        }, JobConfiguration.newBuilder(jobName, 1).executionTimeoutMillis(60_000L).failover(true).build());
        bootstrap.execute();
        assertTrue(started.await(30L, TimeUnit.SECONDS));
        bootstrap.shutdown();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/0/running")));
    }
    
    @Test
    void assertShutdownClearsRunningNodesOfSeveralShardingItems() throws InterruptedException {
        String jobName = "test_one_off_job_shutdown_with_several_items";
        CountDownLatch started = new CountDownLatch(2);
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
            started.countDown();
            Uninterruptibles.sleepUninterruptibly(1L, TimeUnit.SECONDS);
        }, JobConfiguration.newBuilder(jobName, 2).failover(true).build());
        bootstrap.execute();
        assertTrue(started.await(30L, TimeUnit.SECONDS));
        bootstrap.shutdown();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> {
            assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/0/running"));
            assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/1/running"));
        });
    }
    
    private Scheduler getScheduler(final OneOffJobBootstrap oneOffJobBootstrap) {
        JobScheduler jobScheduler = (JobScheduler) ReflectionUtils.getFieldValue(oneOffJobBootstrap, "jobScheduler");
        return (Scheduler) ReflectionUtils.getFieldValue(jobScheduler.getJobScheduleController(), "scheduler");
    }
    
    private void blockUtilFinish(final OneOffJobBootstrap oneOffJobBootstrap, final AtomicInteger counter) {
        Scheduler scheduler = getScheduler(oneOffJobBootstrap);
        Awaitility.await().pollDelay(100L, TimeUnit.MILLISECONDS).until(() -> 0 != counter.get() && scheduler.getCurrentlyExecutingJobs().isEmpty());
    }
}
