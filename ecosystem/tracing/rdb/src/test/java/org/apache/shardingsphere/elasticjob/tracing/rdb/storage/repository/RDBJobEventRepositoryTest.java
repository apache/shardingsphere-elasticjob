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

package org.apache.shardingsphere.elasticjob.tracing.rdb.storage.repository;

import com.zaxxer.hikari.HikariDataSource;
import org.apache.shardingsphere.elasticjob.kernel.internal.context.TaskContext.MetaInfo;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RDBJobEventRepositoryTest {
    
    private static final String LONGEST_IPV6_TEXT = "ffff:ffff:ffff:ffff:ffff:ffff:255.255.255.255";
    
    private static final int CONCURRENT_EXECUTION_COUNT = 1000;
    
    private final Collection<SQLException> thrownSQLExceptions = new CopyOnWriteArrayList<>();
    
    private RDBJobEventRepository repository;
    
    private HikariDataSource dataSource;
    
    @BeforeEach
    void setup() throws SQLException {
        dataSource = createDataSource();
        repository = RDBJobEventRepository.getInstance(recordSQLExceptions(dataSource, DataSource.class));
    }
    
    private HikariDataSource createDataSource() {
        HikariDataSource result = new HikariDataSource();
        result.setDriverClassName(org.h2.Driver.class.getName());
        result.setJdbcUrl("jdbc:h2:mem:job_event_storage");
        result.setUsername("sa");
        result.setPassword("");
        return result;
    }
    
    private <T> T recordSQLExceptions(final T target, final Class<T> targetType) {
        return targetType.cast(Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{targetType}, (proxy, method, args) -> {
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (final InvocationTargetException ex) {
                if (ex.getCause() instanceof SQLException) {
                    thrownSQLExceptions.add((SQLException) ex.getCause());
                }
                throw ex.getCause();
            }
            if (result instanceof Connection) {
                return recordSQLExceptions((Connection) result, Connection.class);
            }
            return result instanceof PreparedStatement ? recordSQLExceptions((PreparedStatement) result, PreparedStatement.class) : result;
        }));
    }
    
    @AfterEach
    void tearDown() {
        dataSource.close();
    }
    
    @Test
    void assertAddJobExecutionEvent() {
        assertTrue(repository.addJobExecutionEvent(new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0)));
    }
    
    @Test
    void assertAddJobExecutionEventWithIpv6() {
        assertThat(LONGEST_IPV6_TEXT.length(), is(45));
        assertTrue(repository.addJobExecutionEvent(new JobExecutionEvent("localhost", "2001:db8::1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0)));
        assertTrue(repository.addJobExecutionEvent(new JobExecutionEvent("localhost", LONGEST_IPV6_TEXT, "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0)));
    }
    
    @Test
    void assertAddJobStatusTraceEventWithIpv6() {
        assertTrue(repository.addJobStatusTraceEvent(new JobStatusTraceEvent("test_job", "fake_task_id", "2001:db8::1", ExecutionType.READY, "0", State.TASK_RUNNING, "message is empty.")));
        assertTrue(repository.addJobStatusTraceEvent(new JobStatusTraceEvent("test_job", "fake_task_id", LONGEST_IPV6_TEXT, ExecutionType.READY, "0", State.TASK_RUNNING, "message is empty.")));
    }
    
    @Test
    void assertAddJobStatusTraceEvent() {
        assertTrue(repository.addJobStatusTraceEvent(
                new JobStatusTraceEvent("test_job", "fake_task_id", "fake_slave_id", ExecutionType.READY, "0", State.TASK_RUNNING, "message is empty.")));
    }
    
    @Test
    void assertAddJobStatusTraceEventExactlyOnce() throws SQLException {
        JobStatusTraceEvent event = new JobStatusTraceEvent("test_job", "exactly_once_task", "fake_slave_id", ExecutionType.READY, "0", State.TASK_RUNNING, "message is empty.");
        assertTrue(repository.addJobStatusTraceEvent(event));
        assertTrue(repository.addJobStatusTraceEvent(event));
        assertThat(findStatusTraceRowCount(event.getId()), is(1));
    }
    
    @Test
    void assertAddJobStatusTraceEventConcurrentlyExactlyOnce() throws InterruptedException, ExecutionException, SQLException {
        JobStatusTraceEvent event = new JobStatusTraceEvent("test_job", "concurrent_exactly_once_task", "fake_slave_id", ExecutionType.READY,
                "0", State.TASK_RUNNING, "message is empty.");
        List<Callable<Boolean>> tasks = Arrays.asList(() -> repository.addJobStatusTraceEvent(event), () -> repository.addJobStatusTraceEvent(event));
        for (Future<Boolean> each : invokeConcurrently(tasks)) {
            assertTrue(each.get());
        }
        assertThat(findStatusTraceRowCount(event.getId()), is(1));
    }
    
    private int findStatusTraceRowCount(final String eventId) throws SQLException {
        try (
                Connection connection = dataSource.getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement("SELECT COUNT(*) FROM JOB_STATUS_TRACE_LOG WHERE id = ?")) {
            preparedStatement.setString(1, eventId);
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                resultSet.next();
                return resultSet.getInt(1);
            }
        }
    }
    
    @Test
    void assertAddJobEventsWithLargeNumberOfConsecutiveShardingItems() {
        List<Integer> shardingItems = IntStream.range(0, 1000).boxed().collect(Collectors.toList());
        String taskId = String.join("@-@", new MetaInfo("test_job", shardingItems).toString(), ExecutionType.READY.name(), "192.168.100.100@-@1234567");
        assertTrue(repository.addJobExecutionEvent(new JobExecutionEvent("localhost", "192.168.100.100", taskId, "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 999)));
        JobStatusTraceEvent jobStatusTraceEvent = new JobStatusTraceEvent(
                "test_job", taskId, "192.168.100.100", ExecutionType.READY, MetaInfo.formatShardingItems(shardingItems), State.TASK_STAGING, "Job 'test_job' execute begin.");
        jobStatusTraceEvent.setOriginalTaskId(taskId);
        assertTrue(repository.addJobStatusTraceEvent(jobStatusTraceEvent));
    }
    
    @Test
    void assertAddJobStatusTraceEventWithTaskIdAsDefaultOriginalTaskId() throws SQLException {
        assertTrue(repository.addJobStatusTraceEvent(
                new JobStatusTraceEvent("test_job", "default_original_task_id_test", "fake_slave_id", ExecutionType.READY, "0", State.TASK_STAGING, "message is empty.")));
        assertTrue(repository.addJobStatusTraceEvent(
                new JobStatusTraceEvent("test_job", "default_original_task_id_test", "fake_slave_id", ExecutionType.READY, "0", State.TASK_RUNNING, "message is empty.")));
        assertThat(findOriginalTaskIds("default_original_task_id_test"), is(Collections.nCopies(2, "default_original_task_id_test")));
    }
    
    @Test
    void assertAddJobStatusTraceEventWithOriginalTaskId() throws SQLException {
        JobStatusTraceEvent stagingEvent = new JobStatusTraceEvent("test_job", "original_task_id_test", "fake_slave_id", ExecutionType.READY, "0", State.TASK_STAGING, "message is empty.");
        stagingEvent.setOriginalTaskId("fake_original_task_id");
        assertTrue(repository.addJobStatusTraceEvent(stagingEvent));
        JobStatusTraceEvent runningEvent = new JobStatusTraceEvent("test_job", "original_task_id_test", "fake_slave_id", ExecutionType.READY, "0", State.TASK_RUNNING, "message is empty.");
        runningEvent.setOriginalTaskId("fake_original_task_id");
        assertTrue(repository.addJobStatusTraceEvent(runningEvent));
        assertThat(findOriginalTaskIds("original_task_id_test"), is(Collections.nCopies(2, "fake_original_task_id")));
    }
    
    private List<String> findOriginalTaskIds(final String taskId) throws SQLException {
        List<String> result = new LinkedList<>();
        try (
                Connection connection = dataSource.getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement("SELECT original_task_id FROM JOB_STATUS_TRACE_LOG WHERE task_id = ?")) {
            preparedStatement.setString(1, taskId);
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                while (resultSet.next()) {
                    result.add(resultSet.getString(1));
                }
            }
        }
        return result;
    }
    
    @Test
    void assertUpdateJobExecutionEventWhenSuccess() throws SQLException {
        JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        assertTrue(repository.addJobExecutionEvent(startEvent));
        JobExecutionEvent successEvent = startEvent.executionSuccess();
        assertTrue(repository.addJobExecutionEvent(successEvent));
        assertJobExecutionLog(successEvent);
    }
    
    private void assertJobExecutionLog(final JobExecutionEvent expected) throws SQLException {
        try (
                Connection connection = dataSource.getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement("SELECT * FROM JOB_EXECUTION_LOG WHERE id = ?")) {
            preparedStatement.setString(1, expected.getId());
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                assertTrue(resultSet.next());
                assertThat(resultSet.getString("job_name"), is(expected.getJobName()));
                assertThat(resultSet.getString("task_id"), is(expected.getTaskId()));
                assertThat(resultSet.getString("hostname"), is(expected.getHostname()));
                assertThat(resultSet.getString("ip"), is(expected.getIp()));
                assertThat(resultSet.getInt("sharding_item"), is(expected.getShardingItem()));
                assertThat(resultSet.getString("execution_source"), is(expected.getSource().name()));
                assertThat(resultSet.getString("failure_cause"), is(expected.getFailureCause()));
                assertThat(resultSet.getBoolean("is_success"), is(expected.isSuccess()));
                assertThat(resultSet.getTimestamp("start_time"), is(new Timestamp(expected.getStartTime().getTime())));
                assertThat(resultSet.getTimestamp("complete_time"), is(new Timestamp(expected.getCompleteTime().getTime())));
            }
        }
    }
    
    @Test
    void assertUpdateJobExecutionEventWhenFailure() throws SQLException {
        JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        assertTrue(repository.addJobExecutionEvent(startEvent));
        JobExecutionEvent failureEvent = startEvent.executionFailure("java.lang.RuntimeException: failure");
        assertTrue(repository.addJobExecutionEvent(failureEvent));
        assertThat(failureEvent.getFailureCause(), is("java.lang.RuntimeException: failure"));
        assertNotNull(failureEvent.getCompleteTime());
        assertJobExecutionLog(failureEvent);
    }
    
    @Test
    void assertUpdateJobExecutionEventWhenSuccessAndConflict() throws SQLException {
        JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        JobExecutionEvent successEvent = startEvent.executionSuccess();
        assertTrue(repository.addJobExecutionEvent(successEvent));
        assertTrue(repository.addJobExecutionEvent(startEvent));
        assertNoSQLExceptionThrown();
        assertJobExecutionLog(successEvent);
    }
    
    private void assertNoSQLExceptionThrown() {
        assertTrue(thrownSQLExceptions.isEmpty(),
                () -> String.format("%d SQL exceptions thrown when accessing database, the first one is: %s", thrownSQLExceptions.size(), thrownSQLExceptions.iterator().next()));
    }
    
    @Test
    void assertUpdateJobExecutionEventWhenFailureAndConflict() throws SQLException {
        JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        JobExecutionEvent failureEvent = startEvent.executionFailure("java.lang.RuntimeException: failure");
        assertTrue(repository.addJobExecutionEvent(failureEvent));
        assertThat(failureEvent.getFailureCause(), is("java.lang.RuntimeException: failure"));
        assertTrue(repository.addJobExecutionEvent(startEvent));
        assertNoSQLExceptionThrown();
        assertJobExecutionLog(failureEvent);
    }
    
    @Test
    void assertAddJobExecutionEventWhenStartEventConflictsWithExistingRecord() throws SQLException {
        JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        JobExecutionEvent successEvent = startEvent.executionSuccess();
        try (HikariDataSource anotherDataSource = createDataSource()) {
            assertTrue(RDBJobEventRepository.getInstance(anotherDataSource).addJobExecutionEvent(successEvent));
        }
        assertTrue(repository.addJobExecutionEvent(startEvent));
        assertJobExecutionLog(successEvent);
    }
    
    @Test
    void assertAddJobExecutionEventConcurrentlyInRandomOrder() throws InterruptedException, ExecutionException, SQLException {
        List<JobExecutionEvent> completeEvents = new ArrayList<>(CONCURRENT_EXECUTION_COUNT);
        List<Callable<Boolean>> tasks = new ArrayList<>(CONCURRENT_EXECUTION_COUNT * 2);
        for (int i = 0; i < CONCURRENT_EXECUTION_COUNT; i++) {
            JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id_" + i, "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, i);
            JobExecutionEvent completeEvent = 0 == i % 2 ? startEvent.executionSuccess() : startEvent.executionFailure("java.lang.RuntimeException: failure_" + i);
            completeEvents.add(completeEvent);
            List<Callable<Boolean>> eventTasks = Arrays.asList(() -> repository.addJobExecutionEvent(startEvent), () -> repository.addJobExecutionEvent(completeEvent));
            Collections.shuffle(eventTasks);
            tasks.addAll(eventTasks);
        }
        List<Future<Boolean>> actualResults = invokeConcurrently(tasks);
        assertNoSQLExceptionThrown();
        for (Future<Boolean> each : actualResults) {
            assertTrue(each.get());
        }
        for (JobExecutionEvent each : completeEvents) {
            assertJobExecutionLog(each);
        }
    }
    
    private List<Future<Boolean>> invokeConcurrently(final List<Callable<Boolean>> tasks) throws InterruptedException {
        ExecutorService executorService = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors() * 2);
        try {
            return executorService.invokeAll(tasks);
        } finally {
            executorService.shutdown();
        }
    }
    
    @Test
    void assertAddJobExecutionEventWhenInsertFailsOnPostgreSQL() throws SQLException {
        PreparedStatement preparedStatement = mock(PreparedStatement.class);
        when(preparedStatement.execute()).thenThrow(new SQLException("ERROR: value too long for type character varying(255)", "22001", 0));
        JobExecutionEvent successEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0).executionSuccess();
        assertFalse(RDBJobEventRepository.getInstance(mockPostgreSQLDataSource(preparedStatement)).addJobExecutionEvent(successEvent));
        verify(preparedStatement).executeUpdate();
        verify(preparedStatement).execute();
    }
    
    private DataSource mockPostgreSQLDataSource(final PreparedStatement preparedStatement) throws SQLException {
        return mockDataSource("PostgreSQL", preparedStatement);
    }
    
    private DataSource mockDataSource(final String databaseProductName, final PreparedStatement preparedStatement) throws SQLException {
        return mockDataSource(databaseProductName, preparedStatement, "UTF8");
    }
    
    private DataSource mockDataSource(final String databaseProductName, final PreparedStatement preparedStatement, final String serverEncoding) throws SQLException {
        Connection connection = mock(Connection.class, RETURNS_DEEP_STUBS);
        when(connection.getMetaData().getDatabaseProductName()).thenReturn(databaseProductName);
        if ("PostgreSQL".equals(databaseProductName)) {
            ResultSet resultSet = connection.createStatement().executeQuery("SHOW server_encoding");
            when(resultSet.next()).thenReturn(true);
            when(resultSet.getString(1)).thenReturn(serverEncoding);
        }
        when(connection.getMetaData().getTables(any(), any(), any(), any()).next()).thenReturn(true);
        when(connection.prepareStatement(anyString())).thenReturn(preparedStatement);
        DataSource result = mock(DataSource.class);
        when(result.getConnection()).thenReturn(connection);
        return result;
    }
    
    @Test
    void assertAddJobExecutionEventWhenInsertConflictsOnPostgreSQL() throws SQLException {
        PreparedStatement preparedStatement = mock(PreparedStatement.class);
        when(preparedStatement.executeUpdate()).thenReturn(0, 1);
        when(preparedStatement.execute()).thenThrow(new SQLException("ERROR: duplicate key value violates unique constraint \"job_execution_log_pkey\"", "23505", 0));
        JobExecutionEvent successEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0).executionSuccess();
        assertTrue(RDBJobEventRepository.getInstance(mockPostgreSQLDataSource(preparedStatement)).addJobExecutionEvent(successEvent));
        verify(preparedStatement, times(2)).executeUpdate();
        verify(preparedStatement).execute();
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"Oracle", "DB2/LINUXX8664", "Microsoft SQL Server", "GaussDB"})
    void assertTruncateMessageByBytes(final String databaseProductName) throws SQLException {
        assertThat(addMessage(databaseProductName, String.join("", Collections.nCopies(4000, "中"))).length(), is(1333));
        // A character of four bytes which does not fit is left out as a whole, not cut between its two chars.
        assertThat(addMessage(databaseProductName, "a" + String.join("", Collections.nCopies(1000, "😀"))), is("a" + String.join("", Collections.nCopies(999, "😀"))));
    }
    
    @Test
    void assertTruncateMessageByCharacters() throws SQLException {
        String message = String.join("", Collections.nCopies(4000, "中"));
        assertThat(addMessage("PostgreSQL", message + "文"), is(message));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"SQL_ASCII", "UTF8", "LATIN1"})
    void assertPostgreSQLTruncationByServerEncoding(final String serverEncoding) throws SQLException {
        String message = String.join("", Collections.nCopies(1500, "中"));
        String expected = "SQL_ASCII".equals(serverEncoding) ? message.substring(0, 1333) : message;
        PreparedStatement preparedStatement = mock(PreparedStatement.class);
        RDBJobEventRepository storage = RDBJobEventRepository.getInstance(mockDataSource("PostgreSQL", preparedStatement, serverEncoding));
        JobStatusTraceEvent statusEvent = new JobStatusTraceEvent("test_job", "fake_task_id", "fake_slave_id", ExecutionType.READY, "0", State.TASK_ERROR, message);
        assertTrue(storage.addJobStatusTraceEvent(statusEvent));
        verify(preparedStatement).setString(9, expected);
        JobExecutionEvent failureEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0)
                .executionFailure(message);
        assertTrue(storage.addJobExecutionEvent(failureEvent));
        verify(preparedStatement, times(2)).setString(3, expected);
        verify(preparedStatement).setString(8, expected);
    }
    
    private String addMessage(final String databaseProductName, final String message) throws SQLException {
        PreparedStatement preparedStatement = mock(PreparedStatement.class);
        JobStatusTraceEvent event = new JobStatusTraceEvent("test_job", "fake_task_id", "fake_slave_id", ExecutionType.READY, "0", State.TASK_ERROR, message);
        assertTrue(RDBJobEventRepository.getInstance(mockDataSource(databaseProductName, preparedStatement)).addJobStatusTraceEvent(event));
        ArgumentCaptor<String> actual = ArgumentCaptor.forClass(String.class);
        if ("Microsoft SQL Server".equals(databaseProductName)) {
            verify(preparedStatement).setNString(eq(9), actual.capture());
        } else {
            verify(preparedStatement).setString(eq(9), actual.capture());
        }
        return actual.getValue();
    }
    
    @Test
    void assertUpdateJobExecutionEventWhenFailureAndMessageExceed() {
        JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        assertTrue(repository.addJobExecutionEvent(startEvent));
        StringBuilder failureMsg = new StringBuilder();
        for (int i = 0; i < 600; i++) {
            failureMsg.append(i);
        }
        JobExecutionEvent failEvent = startEvent.executionFailure("java.lang.RuntimeException: failure" + failureMsg);
        assertTrue(repository.addJobExecutionEvent(failEvent));
        assertThat(failEvent.getFailureCause(), startsWith("java.lang.RuntimeException: failure"));
    }
    
    @Test
    void assertFindJobExecutionEvent() {
        repository.addJobExecutionEvent(new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0));
    }
}
