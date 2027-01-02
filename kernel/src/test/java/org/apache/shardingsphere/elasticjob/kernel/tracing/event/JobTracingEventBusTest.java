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

package org.apache.shardingsphere.elasticjob.kernel.tracing.event;

import com.google.common.eventbus.EventBus;
import com.google.common.util.concurrent.Uninterruptibles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.config.TracingStorageConfigurationFixture;
import org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.config.TracingStorageFixture;
import org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.listener.BlockingTracingListenerFixtureFactory;
import org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.listener.TracingListenerFixture;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.spi.tracing.listener.TracingListener;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collection;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.hasItems;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class JobTracingEventBusTest {
    
    @Mock
    private TracingStorageFixture tracingStorage;
    
    @Mock
    private EventBus eventBus;
    
    private JobTracingEventBus jobTracingEventBus;
    
    @Test
    void assertRegisterWithoutTracingStorageConfiguration() {
        jobTracingEventBus = new JobTracingEventBus(new TracingConfiguration<>("TEST", null));
        assertFalse((Boolean) ReflectionUtils.getFieldValue(jobTracingEventBus, "isRegistered"));
    }
    
    @Test
    void assertPost() {
        jobTracingEventBus = new JobTracingEventBus(new TracingConfiguration<>("TEST", tracingStorage));
        assertTrue((Boolean) ReflectionUtils.getFieldValue(jobTracingEventBus, "isRegistered"));
        jobTracingEventBus.post(new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_event_bus_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0));
        Awaitility.await().pollDelay(100L, TimeUnit.MILLISECONDS).until(TracingListenerFixture::isExecutionEventCalled);
        verify(tracingStorage).call();
    }
    
    @Test
    void assertDeduplicateTracingConfigurationsByType() {
        TracingConfiguration<TracingStorageFixture> first = new TracingConfiguration<>("TEST", tracingStorage);
        TracingConfiguration<TracingStorageFixture> second = new TracingConfiguration<>("TEST", tracingStorage);
        jobTracingEventBus = new JobTracingEventBus(Arrays.asList(first, second));
        assertTrue((Boolean) ReflectionUtils.getFieldValue(jobTracingEventBus, "isRegistered"));
        jobTracingEventBus.post(new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_event_bus_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0));
        Awaitility.await().pollDelay(100L, TimeUnit.MILLISECONDS).until(TracingListenerFixture::isExecutionEventCalled);
        verify(tracingStorage, times(1)).call();
    }
    
    @Test
    void assertRuntimeEventsAreOnlyEnabledForListenersWhichConsumeThem() {
        assertFalse(new JobTracingEventBus().isRuntimeEventsEnabled());
        assertTrue(new JobTracingEventBus(new TracingConfiguration<>("TEST", tracingStorage)).isEnabled());
        assertFalse(new JobTracingEventBus(new TracingConfiguration<>("TEST", tracingStorage)).isRuntimeEventsEnabled());
        assertTrue(new JobTracingEventBus(new TracingConfiguration<>("TEST_RUNTIME", tracingStorage)).isRuntimeEventsEnabled());
        assertTrue(new JobTracingEventBus(java.util.Arrays.asList(new TracingConfiguration<>("TEST", tracingStorage),
                new TracingConfiguration<>("TEST_RUNTIME", tracingStorage))).isRuntimeEventsEnabled());
    }
    
    @Test
    void assertPostWithoutListener() {
        jobTracingEventBus = new JobTracingEventBus();
        assertFalse((Boolean) ReflectionUtils.getFieldValue(jobTracingEventBus, "isRegistered"));
        ReflectionUtils.setFieldValue(jobTracingEventBus, "eventBus", eventBus);
        jobTracingEventBus.post(new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_event_bus_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0));
        verify(eventBus, times(0)).post(ArgumentMatchers.<JobEvent>any());
    }
    
    @Test
    void assertIsEnabled() {
        assertFalse(new JobTracingEventBus().isEnabled());
        assertTrue(new JobTracingEventBus(new TracingConfiguration<>("TEST", tracingStorage)).isEnabled());
        assertFalse(new JobTracingEventBus(new TracingConfiguration<>("TEST", null)).isEnabled());
    }
    
    @Test
    void assertHasPendingEvents() {
        jobTracingEventBus = new JobTracingEventBus(new TracingConfiguration<>("BLOCK", tracingStorage));
        jobTracingEventBus.post(new JobStatusTraceEvent("pending_job", "task_id", "slave_id", ExecutionType.READY, "[0]", State.TASK_RUNNING, ""));
        try {
            assertTrue(JobTracingEventBus.hasPendingEvents("pending_job"));
            assertFalse(JobTracingEventBus.hasPendingEvents("other_job"));
        } finally {
            BlockingTracingListenerFixtureFactory.RELEASE.get().countDown();
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> !JobTracingEventBus.hasPendingEvents("pending_job"));
            BlockingTracingListenerFixtureFactory.RELEASE.set(new CountDownLatch(1));
        }
    }
    
    @SuppressWarnings("unchecked")
    @Test
    void assertCloseListenersEvenIfOneFails() {
        jobTracingEventBus = new JobTracingEventBus();
        TracingListener failing = mock(TracingListener.class);
        doThrow(new IllegalStateException("close failure")).when(failing).close();
        TracingListener listener = mock(TracingListener.class);
        Collection<TracingListener> listeners = (Collection<TracingListener>) ReflectionUtils.getFieldValue(jobTracingEventBus, "listeners");
        listeners.add(failing);
        listeners.add(listener);
        jobTracingEventBus.close();
        verify(listener).close();
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"exitWhileRunning", "exitAfterShutdown", "exitAfterAwaiting"})
    void assertPostWithRunningJobWhenJvmShutsDown(final String mode, @TempDir final Path tempDir) throws IOException, InterruptedException {
        assertThat(runInAnotherJvm(mode, tempDir.resolve("output.txt")), hasItems("execution completed", "TASK_FINISHED"));
    }
    
    // Waiting for such an execution takes 100 seconds or more, so that the JVM does not exit in time.
    @ParameterizedTest
    @ValueSource(strings = {"exitFromJob", "exitFromJobWhileAwaiting", "exitFromThreadOfJob", "exitFromInterruptedJob", "exitWithUntracedJob"})
    void assertPostWithExitingJvm(final String mode, @TempDir final Path tempDir) throws IOException, InterruptedException {
        runInAnotherJvm(mode, tempDir.resolve("output.txt"));
    }
    
    private List<String> runInAnotherJvm(final String mode, final Path output) throws IOException, InterruptedException {
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(java, "-cp", classpath, Child.class.getName(), mode).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(60L, TimeUnit.SECONDS), "the JVM has not exited");
        } finally {
            process.destroyForcibly();
        }
        List<String> result = Files.readAllLines(output, StandardCharsets.UTF_8);
        assertThat(String.join(System.lineSeparator(), result), process.exitValue(), is(0));
        return result;
    }
    
    static final class Child {
        
        // CHECKSTYLE:OFF
        public static void main(final String[] args) throws InterruptedException {
            CoordinatorRegistryCenter regCenter = new MemoryRegistryCenter(new MemoryConfiguration("tracing_shutdown"));
            regCenter.init();
            JobConfiguration tracedJobConfig = JobConfiguration.newBuilder("traced_job", 1).build();
            // Without a storage, as the job configuration is stored in YAML.
            tracedJobConfig.getExtraConfigurations().add(TracingConfiguration.fromStorageConfiguration("PRINT", new TracingStorageConfigurationFixture(null)));
            CountDownLatch jobStarted = new CountDownLatch(1);
            if ("exitFromInterruptedJob".equals(args[0])) {
                JobScheduler jobScheduler = new JobScheduler(regCenter, (FooJob) shardingContext -> {
                    jobStarted.countDown();
                    try {
                        TimeUnit.SECONDS.sleep(100L);
                    } catch (final InterruptedException ignored) {
                        System.exit(0);
                    }
                }, tracedJobConfig);
                triggerOnceShardingIsNecessary(jobScheduler, regCenter, "traced_job");
                jobStarted.await();
                jobScheduler.shutdown();
                return;
            }
            if (args[0].startsWith("exitFrom")) {
                AtomicReference<JobScheduler> jobScheduler = new AtomicReference<>();
                jobScheduler.set(new JobScheduler(regCenter, (FooJob) shardingContext -> {
                    jobScheduler.get().shutdown();
                    if ("exitFromJobWhileAwaiting".equals(args[0])) {
                        Runtime.getRuntime().addShutdownHook(new Thread(() -> jobScheduler.get().awaitTracingEvents(100000L)));
                    }
                    if ("exitFromThreadOfJob".equals(args[0])) {
                        Thread thread = new Thread(() -> System.exit(0));
                        thread.start();
                        Uninterruptibles.joinUninterruptibly(thread);
                    }
                    System.exit(0);
                }, tracedJobConfig));
                triggerOnceShardingIsNecessary(jobScheduler.get(), regCenter, "traced_job");
                return;
            }
            boolean untraced = "exitWithUntracedJob".equals(args[0]);
            if (untraced) {
                // A traced job of the same JVM, which is not running.
                new JobScheduler(regCenter, (FooJob) shardingContext -> {
                }, tracedJobConfig).shutdown();
            }
            FooJob job = shardingContext -> {
                jobStarted.countDown();
                Uninterruptibles.sleepUninterruptibly(untraced ? 100L : 3L, TimeUnit.SECONDS);
            };
            JobScheduler jobScheduler = new JobScheduler(regCenter, job, untraced ? JobConfiguration.newBuilder("untraced_job", 1).build() : tracedJobConfig);
            triggerOnceShardingIsNecessary(jobScheduler, regCenter, untraced ? "untraced_job" : "traced_job");
            jobStarted.await();
            // The shutdown of the application interrupts the execution without waiting for it, and removes the shutdown hook of the scheduler.
            if (!"exitWhileRunning".equals(args[0])) {
                jobScheduler.shutdown();
            }
            if ("exitAfterAwaiting".equals(args[0])) {
                jobScheduler.awaitTracingEvents(100000L);
            }
            System.exit(0);
        }
        // CHECKSTYLE:ON
        
        // A listener marks the sharding as necessary after the scheduler has started, and a job which is triggered before that gets no sharding item.
        private static void triggerOnceShardingIsNecessary(final JobScheduler jobScheduler, final CoordinatorRegistryCenter regCenter, final String jobName) {
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(new ShardingService(regCenter, jobName)::isNeedSharding);
            jobScheduler.getJobScheduleController().triggerJob();
        }
    }
}
