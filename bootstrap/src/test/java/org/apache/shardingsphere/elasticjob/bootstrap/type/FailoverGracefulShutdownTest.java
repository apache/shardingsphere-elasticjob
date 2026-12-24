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
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

class FailoverGracefulShutdownTest {
    
    private static final String JOB_NAME = "test_failover_graceful_shutdown";
    
    @Test
    void assertShardingItemIsNotTakenOverWhileItIsExecutedByTheInstanceWhichShutsDown() throws Exception {
        Path dir = Files.createTempDirectory("failover-graceful-shutdown");
        EmbedTestingServer server = new EmbedTestingServer();
        server.start();
        Process survivor = null;
        Process victim = null;
        try {
            survivor = spawn("survivor", server.getConnectionString(), dir);
            victim = spawn("victim", server.getConnectionString(), dir);
            awaitCondition(dir, "both instances to execute the job", () -> hasEvent(dir, "victim", "pass") && hasEvent(dir, "survivor", "pass"));
            Files.createFile(dir.resolve("block"));
            awaitCondition(dir, "the victim to start a sharding item", () -> hasEvent(dir, "victim", "start"));
            final String item = readEvents(dir).stream().filter(each -> each.startsWith("victim ") && phaseOf(each).equals("start")).findFirst().map(each -> each.split(" ")[1]).get();
            Files.createFile(dir.resolve("shutdown-victim"));
            awaitCondition(dir, "the victim to shut down", () -> hasEvent(dir, "victim", "shutdown"));
            // The victim keeps executing the sharding item after it has shut down, so the survivor must not take it over.
            Uninterruptibles.sleepUninterruptibly(10L, TimeUnit.SECONDS);
            assertFalse(hasItemEvent(dir, "survivor", item, "run"), () -> "the survivor took over the sharding item which the instance which shuts down is still executing. " + describe(dir));
            assertFalse(hasItemEvent(dir, "victim", item, "end"), () -> "the victim returned before the check. " + describe(dir));
            // The session of the victim ends while it still executes the sharding item, as when the instance crashes after it has shut down, and then the survivor takes the item over.
            Files.createFile(dir.resolve("close-victim"));
            awaitCondition(dir, "the survivor to take the sharding item over", () -> hasItemEvent(dir, "survivor", item, "run"));
        } finally {
            Files.createFile(dir.resolve("release"));
            stop(survivor);
            stop(victim);
            deleteRecursively(dir);
        }
    }
    
    private static void deleteRecursively(final Path dir) throws IOException {
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(each -> each.toFile().delete());
        }
    }
    
    private static Process spawn(final String role, final String connectionString, final Path dir) throws IOException {
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        return new ProcessBuilder(java, "-cp", classpath,
                FailoverGracefulShutdownTest.class.getName() + "$Child", role, connectionString, dir.toString()).redirectErrorStream(true).redirectOutput(dir.resolve(role + ".out").toFile()).start();
    }
    
    private static void stop(final Process process) throws InterruptedException {
        if (null != process && !process.waitFor(30L, TimeUnit.SECONDS)) {
            process.destroyForcibly();
        }
    }
    
    private static String phaseOf(final String line) {
        return line.split(" ")[2];
    }
    
    private static boolean hasEvent(final Path dir, final String role, final String phase) {
        return readEvents(dir).stream().anyMatch(each -> each.startsWith(role + " ") && phaseOf(each).equals(phase));
    }
    
    private static boolean hasItemEvent(final Path dir, final String role, final String item, final String phase) {
        return readEvents(dir).contains(role + " " + item + " " + phase);
    }
    
    private static void awaitCondition(final Path dir, final String description, final Callable<Boolean> condition) {
        try {
            Awaitility.await().atMost(120L, TimeUnit.SECONDS).until(condition);
        } catch (final ConditionTimeoutException ex) {
            fail("Timed out waiting for " + description + ". " + describe(dir), ex);
        }
    }
    
    // The directory is deleted at the end of the test, so what happened is part of the message of a failure.
    private static String describe(final Path dir) {
        StringBuilder result = new StringBuilder("Events: ").append(readEvents(dir));
        for (String each : Arrays.asList("survivor", "victim")) {
            result.append(System.lineSeparator()).append("Last lines of the output of the ").append(each).append(": ").append(tail(dir.resolve(each + ".out"), 30));
        }
        return result.toString();
    }
    
    private static String tail(final Path file, final int count) {
        try {
            List<String> lines = Files.exists(file) ? Files.readAllLines(file, StandardCharsets.UTF_8) : Collections.emptyList();
            return System.lineSeparator() + String.join(System.lineSeparator(), lines.subList(Math.max(0, lines.size() - count), lines.size()));
        } catch (final IOException ex) {
            return "not readable, " + ex;
        }
    }
    
    private static List<String> readEvents(final Path dir) {
        Path file = dir.resolve("events.log");
        try {
            return Files.exists(file) ? Files.readAllLines(file, StandardCharsets.UTF_8) : Collections.emptyList();
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
    
    private static synchronized void log(final Path dir, final String line) {
        try {
            Files.write(dir.resolve("events.log"), (line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
    
    static final class Child {
        
        // CHECKSTYLE:OFF
        public static void main(final String[] args) {
            String role = args[0];
            Path dir = Paths.get(args[2]);
            ZookeeperRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(args[1], "failover_graceful_shutdown_ns"));
            regCenter.init();
            JobConfiguration jobConfig = JobConfiguration.newBuilder(JOB_NAME, 2).cron("0/1 * * * * ?").failover(true).build();
            ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> runItem(role, shardingContext.getShardingItem(), dir), jobConfig);
            bootstrap.schedule();
            boolean shutDown = false;
            boolean closed = false;
            while (!Files.exists(dir.resolve("release"))) {
                if (!shutDown && Files.exists(dir.resolve("shutdown-" + role))) {
                    bootstrap.shutdown();
                    log(dir, role + " - shutdown");
                    shutDown = true;
                }
                if (shutDown && !closed && Files.exists(dir.resolve("close-" + role))) {
                    regCenter.close();
                    closed = true;
                }
                Uninterruptibles.sleepUninterruptibly(50L, TimeUnit.MILLISECONDS);
            }
            System.exit(0);
        }
        // CHECKSTYLE:ON
        
        private static void runItem(final String role, final int item, final Path dir) {
            if (!Files.exists(dir.resolve("block"))) {
                log(dir, role + " " + item + " pass");
                return;
            }
            if (!"victim".equals(role)) {
                log(dir, role + " " + item + " run");
                return;
            }
            log(dir, role + " " + item + " start");
            while (!Files.exists(dir.resolve("release"))) {
                Uninterruptibles.sleepUninterruptibly(50L, TimeUnit.MILLISECONDS);
            }
            log(dir, role + " " + item + " end");
        }
    }
}
