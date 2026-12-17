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

package org.apache.shardingsphere.elasticjob.test.natived.it.staticd;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.curator.CuratorZookeeperClient;
import org.apache.curator.retry.ExponentialBackoffRetry;
import org.apache.curator.test.TestingServer;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.dataflow.props.DataflowJobProperties;
import org.apache.shardingsphere.elasticjob.http.props.HttpJobProperties;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.event.JobTracingEventBus;
import org.apache.shardingsphere.elasticjob.tracing.micrometer.config.MicrometerTracingStorageConfiguration;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutorEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobFailoverEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobMisfireEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobShardingEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStateEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.script.props.ScriptJobProperties;
import org.apache.shardingsphere.elasticjob.test.natived.commons.http.LocalHttpServer;
import org.apache.shardingsphere.elasticjob.test.natived.commons.job.dataflow.JavaDataflowJob;
import org.apache.shardingsphere.elasticjob.test.natived.commons.job.simple.JavaSimpleJob;
import org.apache.shardingsphere.elasticjob.test.natived.commons.tracing.TracingAssertions;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledInNativeImage;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@EnabledInNativeImage
class JavaTest {
    
    private static TestingServer testingServer;
    
    private static CoordinatorRegistryCenter regCenter;
    
    private static TracingConfiguration<DataSource> tracingConfig;
    
    private static DataSource tracingDataSource;
    
    @BeforeAll
    static void beforeAll() throws Exception {
        testingServer = new TestingServer();
        try (
                CuratorZookeeperClient client = new CuratorZookeeperClient(testingServer.getConnectString(),
                        60 * 1000, 500, null,
                        new ExponentialBackoffRetry(500, 3, 500 * 3))) {
            client.start();
            Awaitility.await().atMost(Duration.ofMillis(500 * 60)).ignoreExceptions().until(client::isConnected);
        }
        regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(testingServer.getConnectString(), "elasticjob-test-native-java"));
        regCenter.init();
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.h2.Driver");
        config.setJdbcUrl("jdbc:h2:mem:job_event_storage");
        config.setUsername("sa");
        config.setPassword("");
        tracingDataSource = new HikariDataSource(config);
        tracingConfig = new TracingConfiguration<>("RDB", tracingDataSource);
        LocalHttpServer.start();
    }
    
    @AfterAll
    static void afterAll() throws IOException {
        LocalHttpServer.stop();
        regCenter.close();
        testingServer.close();
    }
    
    @Test
    void testMicrometerTracingConfigurationInNativeImage() {
        MeterRegistry meterRegistry = new SimpleMeterRegistry();
        TracingConfiguration<MeterRegistry> micrometerConfig = TracingConfiguration.fromStorageConfiguration(
                "MICROMETER", new MicrometerTracingStorageConfiguration(meterRegistry));
        JobTracingEventBus eventBus = new JobTracingEventBus(micrometerConfig);
        eventBus.post(new JobStatusTraceEvent("test_native_job", "test_native_task", "host", ExecutionType.READY,
                "0", JobStatusTraceEvent.State.TASK_STAGING, "staging"));
        eventBus.post(new JobStatusTraceEvent("test_native_job", "test_native_task", "host", ExecutionType.READY,
                "0", JobStatusTraceEvent.State.TASK_RUNNING, "running"));
        eventBus.post(new JobStatusTraceEvent("test_native_job", "test_native_task", "host", ExecutionType.READY,
                "0", JobStatusTraceEvent.State.TASK_FINISHED, "finished"));
        JobExecutionEvent executionEvent = new JobExecutionEvent("host", "127.0.0.1", "test_native_task", "test_native_job",
                JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        executionEvent.setCompleteTime(new Date(executionEvent.getStartTime().getTime() + 100L));
        executionEvent.setSuccess(true);
        eventBus.post(executionEvent);
        eventBus.post(new JobExecutorEvent("test_native_job", 1, 2, 0, 0));
        eventBus.post(new JobMisfireEvent("test_native_job"));
        eventBus.post(new JobFailoverEvent("test_native_job", 1));
        eventBus.post(new JobShardingEvent("test_native_job", 2, true));
        eventBus.post(new JobStateEvent("test_native_job", 3, false));
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> {
            Counter executionCounter = meterRegistry.find("elasticjob.job.executions").tag("job.name", "test_native_job").counter();
            Counter finishedCounter = meterRegistry.find("elasticjob.job.status").tag("job.name", "test_native_job")
                    .tag("state", "TASK_FINISHED").counter();
            Gauge activeGauge = meterRegistry.find("elasticjob.job.executor.active").tag("job.name", "test_native_job").gauge();
            Gauge instancesGauge = meterRegistry.find("elasticjob.job.instances").tag("job.name", "test_native_job").gauge();
            Counter misfireCounter = meterRegistry.find("elasticjob.job.misfire").tag("job.name", "test_native_job").counter();
            Counter failoverCounter = meterRegistry.find("elasticjob.job.failover").tag("job.name", "test_native_job").counter();
            Gauge shardingItemsGauge = meterRegistry.find("elasticjob.job.sharding.items").tag("job.name", "test_native_job").gauge();
            return null != executionCounter && null != finishedCounter && null != activeGauge && null != instancesGauge && null != misfireCounter
                    && null != failoverCounter && null != shardingItemsGauge;
        });
        Counter executionCounter = meterRegistry.find("elasticjob.job.executions").tag("job.name", "test_native_job").counter();
        Counter finishedCounter = meterRegistry.find("elasticjob.job.status").tag("job.name", "test_native_job")
                .tag("state", "TASK_FINISHED").counter();
        Gauge activeGauge = meterRegistry.find("elasticjob.job.executor.active").tag("job.name", "test_native_job").gauge();
        assertNotNull(executionCounter);
        assertNotNull(finishedCounter);
        assertNotNull(activeGauge);
        assertEquals(1.0D, executionCounter.count());
        assertEquals(1.0D, finishedCounter.count());
        assertEquals(1.0D, activeGauge.value());
        assertEquals(1.0D, meterRegistry.get("elasticjob.job.misfire").tag("job.name", "test_native_job").counter().count());
        assertEquals(1.0D, meterRegistry.get("elasticjob.job.failover").tag("job.name", "test_native_job").counter().count());
        assertEquals(1.0D, meterRegistry.get("elasticjob.job.sharding").tag("job.name", "test_native_job").counter().count());
        assertEquals(2.0D, meterRegistry.get("elasticjob.job.sharding.items").tag("job.name", "test_native_job").gauge().value());
        assertEquals(3.0D, meterRegistry.get("elasticjob.job.instances").tag("job.name", "test_native_job").gauge().value());
        assertEquals(0.0D, meterRegistry.get("elasticjob.job.paused").tag("job.name", "test_native_job").gauge().value());
        assertDoesNotThrow(() -> micrometerConfig.getTracingStorageConfiguration().getStorage());
    }
    
    @Test
    void testHttpJob() {
        ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(regCenter, "HTTP",
                JobConfiguration.newBuilder("testJavaHttpJob", 3)
                        .setProperty(HttpJobProperties.URI_KEY, LocalHttpServer.jobUri("testJavaHttpJob"))
                        .setProperty(HttpJobProperties.METHOD_KEY, "GET")
                        .cron("0/5 * * * * ?")
                        .shardingItemParameters("0=Norddorf,1=Bordeaux,2=Somerset")
                        .addExtraConfigurations(tracingConfig)
                        .build());
        assertDoesNotThrow(jobBootstrap::schedule);
        try {
            LocalHttpServer.awaitRequest("testJavaHttpJob");
            TracingAssertions.awaitSuccessfulExecution(tracingDataSource, "testJavaHttpJob");
        } finally {
            jobBootstrap.shutdown();
        }
    }
    
    @Test
    void testSimpleJob() {
        ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(regCenter, new JavaSimpleJob(),
                JobConfiguration.newBuilder("testJavaSimpleJob", 3)
                        .cron("0/5 * * * * ?")
                        .shardingItemParameters("0=Norddorf,1=Bordeaux,2=Somerset")
                        .addExtraConfigurations(tracingConfig)
                        .build());
        assertDoesNotThrow(() -> {
            jobBootstrap.schedule();
            jobBootstrap.shutdown();
        });
    }
    
    @Test
    void testDataflowJob() {
        ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(regCenter, new JavaDataflowJob(),
                JobConfiguration.newBuilder("testJavaDataflowElasticJob", 3)
                        .cron("0/5 * * * * ?")
                        .shardingItemParameters("0=Norddorf,1=Bordeaux,2=Somerset")
                        .setProperty(DataflowJobProperties.STREAM_PROCESS_KEY, Boolean.TRUE.toString())
                        .addExtraConfigurations(tracingConfig)
                        .build());
        assertDoesNotThrow(() -> {
            jobBootstrap.schedule();
            jobBootstrap.shutdown();
        });
    }
    
    @Test
    void testOneOffJob() {
        OneOffJobBootstrap jobBootstrap = new OneOffJobBootstrap(regCenter, new JavaSimpleJob(),
                JobConfiguration.newBuilder("testJavaOneOffSimpleJob", 3)
                        .shardingItemParameters("0=Norddorf,1=Bordeaux,2=Somerset")
                        .addExtraConfigurations(tracingConfig)
                        .build());
        assertDoesNotThrow(() -> {
            jobBootstrap.execute();
            jobBootstrap.shutdown();
        });
    }
    
    @Test
    @EnabledOnOs(OS.LINUX)
    void testScriptJob() {
        ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(regCenter, "SCRIPT",
                JobConfiguration.newBuilder("scriptElasticJob", 3)
                        .cron("0/5 * * * * ?")
                        .setProperty(ScriptJobProperties.SCRIPT_KEY, Paths.get("src/test/resources/test-native/sh/demo.sh").toString())
                        .addExtraConfigurations(tracingConfig)
                        .build());
        assertDoesNotThrow(jobBootstrap::schedule);
        try {
            TracingAssertions.awaitSuccessfulExecution(tracingDataSource, "scriptElasticJob");
        } finally {
            jobBootstrap.shutdown();
        }
    }
}
