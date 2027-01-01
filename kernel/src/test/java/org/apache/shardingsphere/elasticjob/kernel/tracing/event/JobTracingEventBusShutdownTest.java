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
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.config.TracingStorageConfigurationFixture;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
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

import static org.hamcrest.CoreMatchers.hasItems;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobTracingEventBusShutdownTest {
    
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void assertEventsOfRunningJobAreDeliveredWhenJvmShutsDown(final boolean shutdownBeforeExit, @TempDir final Path tempDir) throws IOException, InterruptedException {
        Path output = tempDir.resolve("output.txt");
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(java, "-cp", classpath, Child.class.getName(), String.valueOf(shutdownBeforeExit))
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(60L, TimeUnit.SECONDS), "the JVM has not exited");
        } finally {
            process.destroyForcibly();
        }
        List<String> actual = Files.readAllLines(output, StandardCharsets.UTF_8);
        assertThat(actual, hasItems("execution completed", "TASK_FINISHED"));
    }
    
    static final class Child {
        
        // CHECKSTYLE:OFF
        public static void main(final String[] args) throws InterruptedException {
            CountDownLatch jobStarted = new CountDownLatch(1);
            FooJob job = shardingContext -> {
                jobStarted.countDown();
                Uninterruptibles.sleepUninterruptibly(3L, TimeUnit.SECONDS);
            };
            CoordinatorRegistryCenter regCenter = new MemoryRegistryCenter(new MemoryConfiguration("tracing_shutdown"));
            regCenter.init();
            JobConfiguration jobConfig = JobConfiguration.newBuilder("tracing_shutdown_job", 1).build();
            // Without a storage, as the job configuration is stored in YAML.
            jobConfig.getExtraConfigurations().add(TracingConfiguration.fromStorageConfiguration("PRINT", new TracingStorageConfigurationFixture(null)));
            JobScheduler jobScheduler = new JobScheduler(regCenter, job, jobConfig);
            jobScheduler.getJobScheduleController().triggerJob();
            jobStarted.await();
            // The shutdown of the application interrupts the execution without waiting for it, and removes the shutdown hook of the scheduler.
            if (Boolean.parseBoolean(args[0])) {
                jobScheduler.shutdown();
            }
            System.exit(0);
        }
        // CHECKSTYLE:ON
    }
}
