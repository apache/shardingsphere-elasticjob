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
import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.error.handler.normal.LogJobErrorHandler;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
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
