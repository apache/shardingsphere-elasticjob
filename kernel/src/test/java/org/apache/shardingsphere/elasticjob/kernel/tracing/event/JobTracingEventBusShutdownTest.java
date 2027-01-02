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

import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.config.TracingStorageConfigurationFixture;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.hasItems;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobTracingEventBusShutdownTest {
    
    @ParameterizedTest
    @ValueSource(strings = {"exitWhileRunning", "exitAfterShutdown", "exitAfterAwaiting"})
    void assertEventsOfRunningJobAreDeliveredWhenJvmShutsDown(final String mode, @TempDir final Path tempDir) throws IOException, InterruptedException {
        assertThat(runInAnotherJvm(mode, tempDir.resolve("output.txt")), hasItems("execution completed", "TASK_FINISHED"));
    }
    
    // Waiting for such an execution takes 100 seconds or more, so that the JVM does not exit in time.
    @ParameterizedTest
    @ValueSource(strings = {"exitFromJob", "exitFromJobWhileAwaiting", "exitWithUntracedJob"})
    void assertJvmExitsWithoutWaitingForExecution(final String mode, @TempDir final Path tempDir) throws IOException, InterruptedException {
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
            if (args[0].startsWith("exitFromJob")) {
                AtomicReference<JobScheduler> jobScheduler = new AtomicReference<>();
                jobScheduler.set(new JobScheduler(regCenter, (FooJob) shardingContext -> {
                    jobScheduler.get().shutdown();
                    if ("exitFromJobWhileAwaiting".equals(args[0])) {
                        Runtime.getRuntime().addShutdownHook(new Thread(() -> jobScheduler.get().awaitTracingEvents(100000L)));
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
