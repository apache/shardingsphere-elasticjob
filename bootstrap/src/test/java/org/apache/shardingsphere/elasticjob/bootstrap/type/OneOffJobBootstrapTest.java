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

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.common.util.concurrent.Uninterruptibles;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.error.handler.normal.LogJobErrorHandler;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.event.JobTracingEventBus;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.storage.TracingStorageConfiguration;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.infra.spi.exception.ServiceProviderNotFoundException;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    void assertConfigFailedWithFixedRate() {
        assertThrows(IllegalArgumentException.class, () -> new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("test_one_off_job_execute_with_config_fixed_rate", SHARDING_TOTAL_COUNT).fixedRateMillis(500L).build()));
    }
    
    @Test
    void assertConfigFailedWithCronForJobType() {
        assertThrows(IllegalArgumentException.class, () -> new OneOffJobBootstrap(zkRegCenter, "SCRIPT",
                JobConfiguration.newBuilder("test_one_off_job_type_with_config_cron", SHARDING_TOTAL_COUNT).cron("0/5 * * * * ?").build()));
    }
    
    @Test
    void assertConfigFailedWithFixedRateForJobType() {
        assertThrows(IllegalArgumentException.class, () -> new OneOffJobBootstrap(zkRegCenter, "SCRIPT",
                JobConfiguration.newBuilder("test_one_off_job_type_with_config_fixed_rate", SHARDING_TOTAL_COUNT).fixedRateMillis(500L).build()));
    }
    
    @Test
    void assertAnnotationConfigFailedWithCron() {
        assertThrows(IllegalArgumentException.class, () -> new OneOffJobBootstrap(zkRegCenter, new CronAnnotationJob()));
    }
    
    @Test
    void assertAnnotationConfigFailedWithFixedRate() {
        assertThrows(IllegalArgumentException.class, () -> new OneOffJobBootstrap(zkRegCenter, new FixedRateAnnotationJob()));
    }
    
    @Test
    void assertAnnotationConfigWithoutCronAndFixedRate() {
        OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(zkRegCenter, new OneOffAnnotationJob());
        assertThat(((JobScheduler) ReflectionUtils.getFieldValue(oneOffJobBootstrap, "jobScheduler")).getJobConfig().getJobName(), is("test_one_off_job_annotation"));
        oneOffJobBootstrap.shutdown();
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
    void assertExecuteWithMultipleJobErrorHandlers() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(LogJobErrorHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
            throw new IllegalStateException("job failed");
        }, JobConfiguration.newBuilder("test_one_off_job_multiple_error_handlers", 1).jobErrorHandlerType("THROW,LOG").build());
        try {
            oneOffJobBootstrap.execute();
            Awaitility.await().atMost(1L, TimeUnit.MINUTES).ignoreExceptions().until(() -> !appender.list.isEmpty());
            assertThat(appender.list.get(0).getFormattedMessage(), is("Job 'test_one_off_job_multiple_error_handlers' exception occur in job processing"));
        } finally {
            logger.detachAppender(appender);
            oneOffJobBootstrap.shutdown();
        }
    }
    
    @Test
    void assertConfigFailedWithDuplicatedJobErrorHandlerTypes() {
        assertThrows(IllegalArgumentException.class, () -> new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("test_one_off_job_duplicated_error_handlers", SHARDING_TOTAL_COUNT).jobErrorHandlerType("LOG,THROW,log").build()));
    }
    
    @Test
    void assertConfigFailedWithUnknownJobErrorHandlerType() {
        assertThrows(ServiceProviderNotFoundException.class, () -> new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("test_one_off_job_unknown_error_handler", SHARDING_TOTAL_COUNT).jobErrorHandlerType("LOG,NOT_EXISTED").build()));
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
    void assertAwaitTracingEventsWithReplacedScheduler() throws InterruptedException, ExecutionException, TimeoutException {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SimpleJob job = createBlockingJob(started, release);
        CoordinatorRegistryCenter regCenter = createMemoryRegistryCenter("await_replaced");
        JobConfiguration jobConfig = createTracedJobConfiguration(JobConfiguration.newBuilder("await_replaced_job", 1).build(), new CountDownLatch(0));
        OneOffJobBootstrap replaced = new OneOffJobBootstrap(regCenter, job, jobConfig);
        executeOnceShardingIsNecessary(replaced, regCenter, "await_replaced_job");
        assertTrue(started.await(30L, TimeUnit.SECONDS));
        OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(regCenter, job, jobConfig);
        oneOffJobBootstrap.shutdown();
        CompletableFuture<Void> actual = CompletableFuture.runAsync(() -> oneOffJobBootstrap.awaitTracingEvents(30000L));
        try {
            assertThrows(TimeoutException.class, () -> actual.get(1L, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            replaced.shutdown();
        }
        actual.get(10L, TimeUnit.SECONDS);
    }
    
    // A context which a job closes is closed by a thread which the shutdown of that job has interrupted.
    @Test
    void assertAwaitTracingEventsWithInterruptedThread() throws InterruptedException, ExecutionException, TimeoutException {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CoordinatorRegistryCenter regCenter = createMemoryRegistryCenter("await_interrupted");
        OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(regCenter, createBlockingJob(started, release),
                createTracedJobConfiguration(JobConfiguration.newBuilder("await_interrupted_job", 1).build(), new CountDownLatch(0)));
        executeOnceShardingIsNecessary(oneOffJobBootstrap, regCenter, "await_interrupted_job");
        assertTrue(started.await(30L, TimeUnit.SECONDS));
        oneOffJobBootstrap.shutdown();
        CompletableFuture<Boolean> actual = CompletableFuture.supplyAsync(() -> {
            Thread.currentThread().interrupt();
            oneOffJobBootstrap.awaitTracingEvents(30000L);
            return Thread.interrupted();
        });
        try {
            assertThrows(TimeoutException.class, () -> actual.get(1L, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        assertTrue(actual.get(10L, TimeUnit.SECONDS));
    }
    
    // The failure of the sharding item is traced when it times out, so there is nothing to wait for.
    @Test
    void assertAwaitTracingEventsWithTimedOutShardingItem() throws InterruptedException, ExecutionException, TimeoutException {
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CoordinatorRegistryCenter regCenter = createMemoryRegistryCenter("await_timed_out");
        OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(regCenter, createStuckJob(new CountDownLatch(1), interrupted, release),
                createTracedJobConfiguration(JobConfiguration.newBuilder("await_timed_out_job", 1).executionTimeoutMillis(500L).build(), new CountDownLatch(0)));
        try {
            executeOnceShardingIsNecessary(oneOffJobBootstrap, regCenter, "await_timed_out_job");
            assertTrue(interrupted.await(30L, TimeUnit.SECONDS));
            oneOffJobBootstrap.shutdown();
            CompletableFuture.runAsync(() -> oneOffJobBootstrap.awaitTracingEvents(30000L)).get(10L, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
    }
    
    // The failure of the sharding item is traced when it is cancelled, as the thread which waits for it is interrupted by the shutdown.
    @Test
    void assertAwaitTracingEventsWithCancelledShardingItem() throws InterruptedException, ExecutionException, TimeoutException {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CoordinatorRegistryCenter regCenter = createMemoryRegistryCenter("await_cancelled");
        OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(regCenter, createStuckJob(started, new CountDownLatch(1), release),
                createTracedJobConfiguration(JobConfiguration.newBuilder("await_cancelled_job", 1).executionTimeoutMillis(60000L).build(), new CountDownLatch(0)));
        try {
            executeOnceShardingIsNecessary(oneOffJobBootstrap, regCenter, "await_cancelled_job");
            assertTrue(started.await(30L, TimeUnit.SECONDS));
            oneOffJobBootstrap.shutdown();
            CompletableFuture.runAsync(() -> oneOffJobBootstrap.awaitTracingEvents(30000L)).get(10L, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
    }
    
    @Test
    void assertAwaitTracingEventsWithPendingEventsOfOtherJob() throws InterruptedException, ExecutionException, TimeoutException {
        CountDownLatch written = new CountDownLatch(1);
        OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(createMemoryRegistryCenter("await_other"), (SimpleJob) shardingContext -> {
        }, createTracedJobConfiguration(JobConfiguration.newBuilder("await_idle_job", 1).build(), written));
        oneOffJobBootstrap.shutdown();
        postStatusTraceEvent("await_busy_job", written);
        try {
            CompletableFuture.runAsync(() -> oneOffJobBootstrap.awaitTracingEvents(30000L)).get(10L, TimeUnit.SECONDS);
        } finally {
            written.countDown();
        }
    }
    
    @Test
    void assertAwaitTracingEventsWithPendingEventsOfJob() throws InterruptedException, ExecutionException, TimeoutException {
        CountDownLatch written = new CountDownLatch(1);
        OneOffJobBootstrap oneOffJobBootstrap = new OneOffJobBootstrap(createMemoryRegistryCenter("await_pending"), (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder("await_pending_job", 1).build());
        oneOffJobBootstrap.shutdown();
        postStatusTraceEvent("await_pending_job", written);
        CompletableFuture<Void> actual = CompletableFuture.runAsync(() -> oneOffJobBootstrap.awaitTracingEvents(30000L));
        try {
            assertThrows(TimeoutException.class, () -> actual.get(1L, TimeUnit.SECONDS));
        } finally {
            written.countDown();
        }
        actual.get(10L, TimeUnit.SECONDS);
    }
    
    private SimpleJob createBlockingJob(final CountDownLatch started, final CountDownLatch release) {
        return shardingContext -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(release, 30L, TimeUnit.SECONDS);
        };
    }
    
    private SimpleJob createStuckJob(final CountDownLatch started, final CountDownLatch interrupted, final CountDownLatch release) {
        return shardingContext -> {
            started.countDown();
            while (0L != release.getCount()) {
                try {
                    release.await();
                } catch (final InterruptedException ignored) {
                    interrupted.countDown();
                }
            }
        };
    }
    
    private CoordinatorRegistryCenter createMemoryRegistryCenter(final String namespace) {
        CoordinatorRegistryCenter result = new MemoryRegistryCenter(new MemoryConfiguration(namespace));
        result.init();
        return result;
    }
    
    private JobConfiguration createTracedJobConfiguration(final JobConfiguration result, final CountDownLatch written) {
        result.getExtraConfigurations().add(createTracingConfiguration(written));
        return result;
    }
    
    private TracingConfiguration<CountDownLatch> createTracingConfiguration(final CountDownLatch written) {
        return TracingConfiguration.fromStorageConfiguration("LATCH", new TracingStorageConfiguration<CountDownLatch>() {
            
            @Override
            public CountDownLatch getStorage() {
                return written;
            }
            
            @Override
            public boolean isPersistent() {
                return false;
            }
        });
    }
    
    // A listener marks the sharding as necessary after the scheduler has started, and a job which is triggered before that gets no sharding item.
    private void executeOnceShardingIsNecessary(final OneOffJobBootstrap oneOffJobBootstrap, final CoordinatorRegistryCenter regCenter, final String jobName) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(new ShardingService(regCenter, jobName)::isNeedSharding);
        oneOffJobBootstrap.execute();
    }
    
    private void postStatusTraceEvent(final String jobName, final CountDownLatch written) {
        new JobTracingEventBus(createTracingConfiguration(written)).post(new JobStatusTraceEvent(jobName, "task_id", "slave_id", ExecutionType.READY, "[0]", State.TASK_RUNNING, ""));
    }
    
    private Scheduler getScheduler(final OneOffJobBootstrap oneOffJobBootstrap) {
        JobScheduler jobScheduler = (JobScheduler) ReflectionUtils.getFieldValue(oneOffJobBootstrap, "jobScheduler");
        return (Scheduler) ReflectionUtils.getFieldValue(jobScheduler.getJobScheduleController(), "scheduler");
    }
    
    private void blockUtilFinish(final OneOffJobBootstrap oneOffJobBootstrap, final AtomicInteger counter) {
        Scheduler scheduler = getScheduler(oneOffJobBootstrap);
        Awaitility.await().pollDelay(100L, TimeUnit.MILLISECONDS).until(() -> 0 != counter.get() && scheduler.getCurrentlyExecutingJobs().isEmpty());
    }
    
    @ElasticJobConfiguration(jobName = "test_one_off_job_annotation_with_cron", shardingTotalCount = SHARDING_TOTAL_COUNT, cron = "0/5 * * * * ?")
    private static final class CronAnnotationJob implements SimpleJob {
        
        @Override
        public void execute(final ShardingContext shardingContext) {
        }
    }
    
    @ElasticJobConfiguration(jobName = "test_one_off_job_annotation_with_fixed_rate", shardingTotalCount = SHARDING_TOTAL_COUNT, fixedRateMillis = 500L)
    private static final class FixedRateAnnotationJob implements SimpleJob {
        
        @Override
        public void execute(final ShardingContext shardingContext) {
        }
    }
    
    @ElasticJobConfiguration(jobName = "test_one_off_job_annotation", shardingTotalCount = SHARDING_TOTAL_COUNT)
    private static final class OneOffAnnotationJob implements SimpleJob {
        
        @Override
        public void execute(final ShardingContext shardingContext) {
        }
    }
}
