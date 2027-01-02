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

package org.apache.shardingsphere.elasticjob.spring.namespace.job.parser;

import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.spring.namespace.fixture.job.blocking.BlockingElasticJob;
import org.awaitility.Awaitility;
import org.h2.api.Trigger;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.support.ClassPathXmlApplicationContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobBeanDefinitionParserTest {
    
    private static final String URL_PROPERTY = "tracingContextClose.url";
    
    @ParameterizedTest
    @CsvSource({"job,oneOffBlockingJob,false", "scanner,blockingScannedJob,false", "job,oneOffBlockingJob,true", "scanner,blockingScannedJob,true"})
    void assertParseWithRunningJobWhenContextCloses(final String config, final String jobName, final boolean exit,
                                                    @TempDir final Path tempDir) throws IOException, InterruptedException, SQLException {
        String url = "jdbc:h2:file:" + tempDir.resolve("tracing").toAbsolutePath() + ";DB_CLOSE_ON_EXIT=FALSE";
        if (exit) {
            runInAnotherJvm(config, jobName, url, tempDir.resolve("output.txt"));
        } else {
            System.setProperty(URL_PROPERTY, url);
            try {
                startJob(config, jobName, url).close();
            } finally {
                System.clearProperty(URL_PROPERTY);
            }
        }
        try (Connection connection = DriverManager.getConnection(url, "sa", ""); Statement statement = connection.createStatement()) {
            assertThat(count(statement, "SELECT COUNT(*) FROM JOB_EXECUTION_LOG WHERE complete_time IS NOT NULL"), is(1));
            assertThat(count(statement, "SELECT COUNT(*) FROM JOB_STATUS_TRACE_LOG WHERE state = 'TASK_FINISHED'"), is(1));
        }
    }
    
    private void runInAnotherJvm(final String config, final String jobName, final String url, final Path output) throws IOException, InterruptedException {
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(java, "-D" + URL_PROPERTY + "=" + url, "-cp", classpath, Child.class.getName(), config, jobName)
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(60L, TimeUnit.SECONDS), "the JVM has not exited");
        } finally {
            process.destroyForcibly();
        }
        assertThat(new String(Files.readAllBytes(output)), process.exitValue(), is(0));
    }
    
    private static ClassPathXmlApplicationContext startJob(final String config, final String jobName, final String url) throws InterruptedException, SQLException {
        ClassPathXmlApplicationContext result = new ClassPathXmlApplicationContext("classpath:META-INF/tracing/contextClose-" + config + ".xml");
        slowDownWrites(url);
        BlockingElasticJob job = result.getBean(BlockingElasticJob.class);
        // A job which is triggered before a listener has marked the sharding as necessary gets no sharding item.
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(new ShardingService(result.getBean(CoordinatorRegistryCenter.class), jobName)::isNeedSharding);
        result.getBean(jobName, OneOffJobBootstrap.class).execute();
        assertTrue(job.getStarted().await(30L, TimeUnit.SECONDS));
        return result;
    }
    
    // Writes slowly, so that the events are only stored if the data source is closed after them, and not when they merely win the race against it.
    private static void slowDownWrites(final String url) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, "sa", ""); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER SLOW_EXECUTION_LOG BEFORE UPDATE ON JOB_EXECUTION_LOG FOR EACH ROW CALL '" + SlowWrite.class.getName() + "'");
            statement.execute("CREATE TRIGGER SLOW_STATUS_TRACE_LOG BEFORE INSERT ON JOB_STATUS_TRACE_LOG FOR EACH ROW CALL '" + SlowWrite.class.getName() + "'");
        }
    }
    
    private int count(final Statement statement, final String sql) throws SQLException {
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }
    
    public static final class SlowWrite implements Trigger {
        
        @Override
        public void fire(final Connection connection, final Object[] oldRow, final Object[] newRow) {
            Uninterruptibles.sleepUninterruptibly(500L, TimeUnit.MILLISECONDS);
        }
    }
    
    static final class Child {
        
        // CHECKSTYLE:OFF
        public static void main(final String[] args) throws InterruptedException, SQLException {
            startJob(args[0], args[1], System.getProperty(URL_PROPERTY)).registerShutdownHook();
            System.exit(0);
        }
        // CHECKSTYLE:ON
    }
}
