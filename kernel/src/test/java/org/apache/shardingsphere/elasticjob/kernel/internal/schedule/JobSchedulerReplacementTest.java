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
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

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
}
