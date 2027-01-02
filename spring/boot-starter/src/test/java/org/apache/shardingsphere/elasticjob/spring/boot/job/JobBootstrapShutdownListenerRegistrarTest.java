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

package org.apache.shardingsphere.elasticjob.spring.boot.job;

import com.google.common.util.concurrent.Uninterruptibles;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.awaitility.Awaitility;
import org.h2.api.Trigger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.SimpleApplicationEventMulticaster;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class JobBootstrapShutdownListenerRegistrarTest {
    
    @ParameterizedTest
    @CsvSource({"spring.datasource,false", "elasticjob.tracing.data-source,false", "spring.datasource,true", "elasticjob.tracing.data-source,true"})
    void assertRegisterBeanDefinitionsWithRunningJobWhenContextCloses(final String dataSourcePrefix, final boolean exit,
                                                                      @TempDir final Path tempDir) throws IOException, InterruptedException, SQLException {
        String url = "jdbc:h2:file:" + tempDir.resolve("tracing").toAbsolutePath() + ";DB_CLOSE_ON_EXIT=FALSE";
        if (exit) {
            runInAnotherJvm(dataSourcePrefix, url, tempDir.resolve("output.txt"));
        } else {
            startJob(dataSourcePrefix, url).close();
        }
        assertEventsAreWritten(url);
    }
    
    // The web server shuts down gracefully in such a phase, and accepts requests until then.
    @Test
    void assertRegisterBeanDefinitionsWithLifecycleOfHigherPhase(@TempDir final Path tempDir) throws InterruptedException, SQLException {
        String url = "jdbc:h2:file:" + tempDir.resolve("tracing").toAbsolutePath() + ";DB_CLOSE_ON_EXIT=FALSE";
        ConfigurableApplicationContext context = startJob("spring.datasource", url);
        BlockingJob job = context.getBean(BlockingJob.class);
        WebServerLikeLifecycle webServer = context.getBean(WebServerLikeLifecycle.class);
        context.close();
        assertFalse(webServer.jobEndedBeforeStop);
        assertThat(job.ended.getCount(), is(0L));
        assertEventsAreWritten(url);
    }
    
    // Spring Framework 6.1 and later let a listener ask for the closing thread.
    @Test
    void assertRegisterBeanDefinitionsWithAsynchronousEventMulticaster(@TempDir final Path tempDir) throws InterruptedException, SQLException {
        assumeTrue(Arrays.stream(ApplicationListener.class.getMethods()).anyMatch(each -> "supportsAsyncExecution".equals(each.getName())));
        String url = "jdbc:h2:file:" + tempDir.resolve("tracing").toAbsolutePath() + ";DB_CLOSE_ON_EXIT=FALSE";
        startJob("spring.datasource", url, AsynchronousEventsApplication.class).close();
        assertEventsAreWritten(url);
    }
    
    private void assertEventsAreWritten(final String url) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, "sa", ""); Statement statement = connection.createStatement()) {
            assertThat(count(statement, "SELECT COUNT(*) FROM JOB_EXECUTION_LOG WHERE complete_time IS NOT NULL"), is(1));
            assertThat(count(statement, "SELECT COUNT(*) FROM JOB_STATUS_TRACE_LOG WHERE state = 'TASK_FINISHED'"), is(1));
        }
    }
    
    private void runInAnotherJvm(final String dataSourcePrefix, final String url, final Path output) throws IOException, InterruptedException {
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(java, "-cp", classpath, Child.class.getName(), dataSourcePrefix, url).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(60L, TimeUnit.SECONDS), "the JVM has not exited");
        } finally {
            process.destroyForcibly();
        }
        assertThat(new String(Files.readAllBytes(output)), process.exitValue(), is(0));
    }
    
    private static ConfigurableApplicationContext startJob(final String dataSourcePrefix, final String url) throws InterruptedException, SQLException {
        return startJob(dataSourcePrefix, url, Application.class);
    }
    
    private static ConfigurableApplicationContext startJob(final String dataSourcePrefix, final String url, final Class<?> application) throws InterruptedException, SQLException {
        String name = "closeJob" + Math.abs(url.hashCode());
        ConfigurableApplicationContext result = new SpringApplicationBuilder(application).web(WebApplicationType.NONE).run(
                "--elasticjob.reg-center.type=memory", "--elasticjob.reg-center.namespace=" + name, "--elasticjob.tracing.type=RDB",
                "--" + dataSourcePrefix + ".url=" + url, "--" + dataSourcePrefix + ".username=sa",
                "--elasticjob.jobs." + name + ".elastic-job-class=" + BlockingJob.class.getName(), "--elasticjob.jobs." + name + ".sharding-total-count=1",
                "--elasticjob.jobs." + name + ".job-bootstrap-bean-name=closeJobBootstrap");
        slowDownWrites(url);
        keepOneConnection((HikariDataSource) result.getBean(TracingConfiguration.class).getTracingStorageConfiguration().getStorage());
        BlockingJob job = result.getBean(BlockingJob.class);
        // A job which is triggered before a listener has marked the sharding as necessary gets no sharding item.
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(new ShardingService(result.getBean(CoordinatorRegistryCenter.class), name)::isNeedSharding);
        result.getBean("closeJobBootstrap", OneOffJobBootstrap.class).execute();
        assertTrue(job.started.await(30L, TimeUnit.SECONDS));
        return result;
    }
    
    // Of two events which are written at the same time, the second one takes its connection after the first one, so that it is lost if the data source is closed too early.
    private static void keepOneConnection(final HikariDataSource dataSource) {
        dataSource.setMaximumPoolSize(1);
        dataSource.setMinimumIdle(0);
        dataSource.getHikariPoolMXBean().softEvictConnections();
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
            startJob(args[0], args[1]);
            System.exit(0);
        }
        // CHECKSTYLE:ON
    }
    
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Application {
        
        @Bean
        BlockingJob blockingJob() {
            return new BlockingJob();
        }
        
        @Bean
        WebServerLikeLifecycle webServerLikeLifecycle(final BlockingJob job) {
            return new WebServerLikeLifecycle(job);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    @Import(Application.class)
    static class AsynchronousEventsApplication {
        
        // Each listener which may run on another thread runs late, after the lifecycle beans have been stopped.
        @Bean
        SimpleApplicationEventMulticaster applicationEventMulticaster() {
            SimpleApplicationEventMulticaster result = new SimpleApplicationEventMulticaster();
            result.setTaskExecutor(task -> new Thread(() -> {
                Uninterruptibles.sleepUninterruptibly(1L, TimeUnit.SECONDS);
                task.run();
            }).start());
            return result;
        }
    }
    
    static final class WebServerLikeLifecycle implements SmartLifecycle {
        
        private final BlockingJob job;
        
        private volatile boolean running;
        
        private volatile boolean jobEndedBeforeStop;
        
        WebServerLikeLifecycle(final BlockingJob job) {
            this.job = job;
        }
        
        @Override
        public void start() {
            running = true;
        }
        
        @Override
        public void stop() {
            running = false;
            jobEndedBeforeStop = 0L == job.ended.getCount();
        }
        
        @Override
        public boolean isRunning() {
            return running;
        }
        
        @Override
        public int getPhase() {
            return Integer.MAX_VALUE - 1024;
        }
    }
    
    static final class BlockingJob implements SimpleJob {
        
        private final CountDownLatch started = new CountDownLatch(1);
        
        private final CountDownLatch ended = new CountDownLatch(1);
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            started.countDown();
            // Goes on when it is interrupted, so that it is still running while the context closes.
            Uninterruptibles.sleepUninterruptibly(3L, TimeUnit.SECONDS);
            ended.countDown();
        }
    }
}
