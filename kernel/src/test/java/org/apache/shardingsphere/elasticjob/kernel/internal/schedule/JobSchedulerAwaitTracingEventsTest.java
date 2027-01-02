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

import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.event.JobTracingEventBus;
import org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.config.TracingStorageConfigurationFixture;
import org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.listener.BlockingTracingListenerFixtureFactory;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobSchedulerAwaitTracingEventsTest {
    
    private final CountDownLatch started = new CountDownLatch(1);
    
    private final CountDownLatch release = new CountDownLatch(1);
    
    private final FooJob job = shardingContext -> {
        started.countDown();
        Uninterruptibles.awaitUninterruptibly(release, 30L, TimeUnit.SECONDS);
    };
    
    @Test
    void assertAwaitExecutionOfReplacedScheduler() throws InterruptedException, ExecutionException, TimeoutException {
        CoordinatorRegistryCenter regCenter = createRegistryCenter("await_replaced");
        JobScheduler replaced = new JobScheduler(regCenter, job, createJobConfiguration("await_replaced_job"));
        triggerOnceShardingIsNecessary(replaced, regCenter, "await_replaced_job");
        assertTrue(started.await(30L, TimeUnit.SECONDS));
        JobScheduler jobScheduler = new JobScheduler(regCenter, job, createJobConfiguration("await_replaced_job"));
        jobScheduler.shutdown();
        CompletableFuture<Void> actual = CompletableFuture.runAsync(() -> jobScheduler.awaitTracingEvents(30000L));
        try {
            assertThrows(TimeoutException.class, () -> actual.get(1L, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        actual.get(10L, TimeUnit.SECONDS);
    }
    
    // A context which a job closes is closed by a thread which the shutdown of that job has interrupted.
    @Test
    void assertAwaitExecutionWithInterruptedThread() throws InterruptedException, ExecutionException, TimeoutException {
        CoordinatorRegistryCenter regCenter = createRegistryCenter("await_interrupted");
        JobScheduler jobScheduler = new JobScheduler(regCenter, job, createJobConfiguration("await_interrupted_job"));
        triggerOnceShardingIsNecessary(jobScheduler, regCenter, "await_interrupted_job");
        assertTrue(started.await(30L, TimeUnit.SECONDS));
        jobScheduler.shutdown();
        CompletableFuture<Boolean> actual = CompletableFuture.supplyAsync(() -> {
            Thread.currentThread().interrupt();
            jobScheduler.awaitTracingEvents(30000L);
            return Thread.interrupted();
        });
        try {
            assertThrows(TimeoutException.class, () -> actual.get(1L, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        assertTrue(actual.get(10L, TimeUnit.SECONDS));
    }
    
    // Its failure is traced when it times out, so there is nothing to wait for.
    @Test
    void assertTimedOutShardingItemIsNotAwaited() throws InterruptedException, ExecutionException, TimeoutException {
        CountDownLatch timedOut = new CountDownLatch(1);
        FooJob stuckJob = shardingContext -> {
            while (0L != release.getCount()) {
                try {
                    release.await();
                } catch (final InterruptedException ignored) {
                    timedOut.countDown();
                }
            }
        };
        JobConfiguration jobConfig = createJobConfigurationBuilder("await_timed_out_job").executionTimeoutMillis(500L).build();
        CoordinatorRegistryCenter regCenter = createRegistryCenter("await_timed_out");
        JobScheduler jobScheduler = new JobScheduler(regCenter, stuckJob, withTracing(jobConfig));
        try {
            triggerOnceShardingIsNecessary(jobScheduler, regCenter, "await_timed_out_job");
            assertTrue(timedOut.await(30L, TimeUnit.SECONDS));
            jobScheduler.shutdown();
            CompletableFuture.runAsync(() -> jobScheduler.awaitTracingEvents(30000L)).get(10L, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
    }
    
    @Test
    void assertUntracedJobDoesNotAwaitEventsOfOtherJobs() throws InterruptedException, ExecutionException, TimeoutException {
        JobTracingEventBus otherJobEventBus = new JobTracingEventBus(TracingConfiguration.fromStorageConfiguration("BLOCK", new TracingStorageConfigurationFixture(null)));
        JobScheduler jobScheduler = new JobScheduler(createRegistryCenter("await_untraced"), job, JobConfiguration.newBuilder("await_untraced_job", 1).build());
        jobScheduler.shutdown();
        otherJobEventBus.post(new JobStatusTraceEvent("await_other_job", "task_id", "slave_id", ExecutionType.READY, "[0]", State.TASK_RUNNING, ""));
        try {
            CompletableFuture.runAsync(() -> jobScheduler.awaitTracingEvents(30000L)).get(10L, TimeUnit.SECONDS);
            assertTrue(JobTracingEventBus.hasPendingEvents());
        } finally {
            BlockingTracingListenerFixtureFactory.RELEASE.countDown();
        }
    }
    
    // A listener marks the sharding as necessary after the scheduler has started, and a job which is triggered before that gets no sharding item.
    private void triggerOnceShardingIsNecessary(final JobScheduler jobScheduler, final CoordinatorRegistryCenter regCenter, final String jobName) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(new ShardingService(regCenter, jobName)::isNeedSharding);
        jobScheduler.getJobScheduleController().triggerJob();
    }
    
    private CoordinatorRegistryCenter createRegistryCenter(final String namespace) {
        CoordinatorRegistryCenter result = new MemoryRegistryCenter(new MemoryConfiguration(namespace));
        result.init();
        return result;
    }
    
    private JobConfiguration createJobConfiguration(final String jobName) {
        return withTracing(createJobConfigurationBuilder(jobName).build());
    }
    
    private JobConfiguration.Builder createJobConfigurationBuilder(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1);
    }
    
    private JobConfiguration withTracing(final JobConfiguration result) {
        result.getExtraConfigurations().add(TracingConfiguration.fromStorageConfiguration("PRINT", new TracingStorageConfigurationFixture(null)));
        return result;
    }
}
