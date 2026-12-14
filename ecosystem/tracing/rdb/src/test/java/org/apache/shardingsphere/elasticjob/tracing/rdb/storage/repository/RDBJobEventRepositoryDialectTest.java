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
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent.ExecutionSource;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.TracingStorageDatabaseType;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.impl.DB2TracingStorageDatabaseType;
import org.apache.shardingsphere.infra.spi.ShardingSphereServiceLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Run the SQL of the Oracle and DB2 dialects on H2 in its compatibility modes.
 *
 * <p>H2 reports its own product name in any compatibility mode, so it is replaced by the one of the database to be simulated.</p>
 */
class RDBJobEventRepositoryDialectTest {
    
    private static final String ORACLE_TABLE_WITH_NOT_NULL_ORIGINAL_TASK_ID = "CREATE TABLE JOB_STATUS_TRACE_LOG (id VARCHAR(40) NOT NULL, job_name VARCHAR(100) NOT NULL, "
            + "original_task_id VARCHAR(255) NOT NULL, task_id VARCHAR(255) NOT NULL, slave_id VARCHAR(50) NOT NULL, execution_type VARCHAR(20) NOT NULL, "
            + "sharding_item VARCHAR(100) NOT NULL, state VARCHAR(20) NOT NULL, message VARCHAR(4000) NULL, creation_time TIMESTAMP NULL, PRIMARY KEY (id))";
    
    private static final String MYSQL_TABLE_WITHOUT_STATUS_ID_UNIQUE = "CREATE TABLE JOB_STATUS_TRACE_LOG (auto_id INT NOT NULL AUTO_INCREMENT, id VARCHAR(40) NOT NULL, "
            + "job_name VARCHAR(100) NOT NULL, original_task_id VARCHAR(255) NOT NULL, task_id VARCHAR(255) NOT NULL, slave_id VARCHAR(50) NOT NULL, "
            + "execution_type VARCHAR(20) NOT NULL, sharding_item VARCHAR(100) NOT NULL, state VARCHAR(20) NOT NULL, message VARCHAR(4000) NULL, "
            + "creation_time TIMESTAMP NULL, PRIMARY KEY (auto_id))";
    
    private final List<String> preparedSQLs = new ArrayList<>();
    
    private HikariDataSource hikariDataSource;
    
    private DataSource dataSource;
    
    @AfterEach
    void tearDown() {
        hikariDataSource.close();
    }
    
    @Test
    void assertOracleCreateTablesAndIndexes() throws SQLException {
        setUpDataSource("jdbc:h2:mem:oracle_create;MODE=Oracle", "Oracle");
        RDBJobEventRepository.getInstance(dataSource);
        assertTrue(existsIndex("JOB_STATUS_TRACE_LOG", "TASK_ID_STATE_INDEX"));
        assertTrue(isNullableColumn("JOB_STATUS_TRACE_LOG", "ORIGINAL_TASK_ID"));
    }
    
    @Test
    void assertOracleAddJobExecutionEvent() throws SQLException {
        setUpDataSource("jdbc:h2:mem:oracle_execution;MODE=Oracle", "Oracle");
        RDBJobEventRepository repository = RDBJobEventRepository.getInstance(dataSource);
        JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", ExecutionSource.NORMAL_TRIGGER, 0);
        assertTrue(repository.addJobExecutionEvent(startEvent));
        assertTrue(repository.addJobExecutionEvent(startEvent.executionSuccess()));
    }
    
    @Test
    void assertOracleAddJobStatusTraceEvent() throws SQLException {
        setUpDataSource("jdbc:h2:mem:oracle_status;MODE=Oracle", "Oracle");
        assertAddJobStatusTraceEvent(RDBJobEventRepository.getInstance(dataSource));
    }
    
    @Test
    void assertOracleAddJobStatusTraceEventWithoutShardingItems() throws SQLException {
        setUpDataSource("jdbc:h2:mem:oracle_no_sharding_items;MODE=Oracle", "Oracle");
        RDBJobEventRepository repository = RDBJobEventRepository.getInstance(dataSource);
        assertTrue(repository.addJobStatusTraceEvent(new JobStatusTraceEvent("test_job", "fake_task_id", "fake_slave_id", ExecutionType.READY, "", State.TASK_FINISHED, "message is empty.")));
    }
    
    @Test
    void assertOracleAddJobStatusTraceEventToTableWithNotNullOriginalTaskId() throws SQLException {
        setUpDataSource("jdbc:h2:mem:oracle_existing_table;MODE=Oracle", "Oracle");
        try (Connection connection = hikariDataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(ORACLE_TABLE_WITH_NOT_NULL_ORIGINAL_TASK_ID);
        }
        assertAddJobStatusTraceEvent(RDBJobEventRepository.getInstance(dataSource));
    }
    
    @Test
    void assertMySQLCreateStatusTableWithUniqueId() throws SQLException {
        setUpDataSource("jdbc:h2:mem:mysql_create_status;MODE=MySQL", "MySQL");
        RDBJobEventRepository.getInstance(dataSource);
        assertTrue(existsUniqueIndex("JOB_STATUS_TRACE_LOG", "ID"));
    }
    
    @Test
    void assertMySQLExistingStatusTableIsMigratedAndDeduplicated() throws SQLException {
        setUpDataSource("jdbc:h2:mem:mysql_existing_status;MODE=MySQL", "MySQL");
        try (Connection connection = hikariDataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(MYSQL_TABLE_WITHOUT_STATUS_ID_UNIQUE);
            statement.execute("INSERT INTO JOB_STATUS_TRACE_LOG (id, job_name, original_task_id, task_id, slave_id, execution_type, sharding_item, state, message, creation_time) "
                    + "VALUES ('duplicate_status_id', 'test_job', 'fake_task_id', 'fake_task_id', 'fake_slave_id', 'READY', '[0]', 'TASK_RUNNING', 'message', CURRENT_TIMESTAMP)");
            statement.execute("INSERT INTO JOB_STATUS_TRACE_LOG (id, job_name, original_task_id, task_id, slave_id, execution_type, sharding_item, state, message, creation_time) "
                    + "VALUES ('duplicate_status_id', 'test_job', 'fake_task_id', 'fake_task_id', 'fake_slave_id', 'READY', '[0]', 'TASK_RUNNING', 'message', CURRENT_TIMESTAMP)");
        }
        RDBJobEventRepository.getInstance(dataSource);
        assertTrue(existsUniqueIndex("JOB_STATUS_TRACE_LOG", "ID"));
        try (
                Connection connection = hikariDataSource.getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement("SELECT COUNT(*) FROM JOB_STATUS_TRACE_LOG WHERE id = 'duplicate_status_id'");
                ResultSet resultSet = preparedStatement.executeQuery()) {
            resultSet.next();
            assertThat(resultSet.getInt(1), is(1));
        }
    }
    
    @Test
    void assertMySQLConcurrentStatusTableMigration() throws SQLException, InterruptedException, ExecutionException {
        setUpDataSource("jdbc:h2:mem:mysql_concurrent_migration;DB_CLOSE_DELAY=-1;MODE=MySQL", "MySQL");
        try (Connection connection = hikariDataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(MYSQL_TABLE_WITHOUT_STATUS_ID_UNIQUE);
        }
        HikariDataSource secondDataSource = new HikariDataSource();
        secondDataSource.setDriverClassName(org.h2.Driver.class.getName());
        secondDataSource.setJdbcUrl("jdbc:h2:mem:mysql_concurrent_migration;DB_CLOSE_DELAY=-1;MODE=MySQL");
        secondDataSource.setUsername("sa");
        secondDataSource.setPassword("");
        DataSource secondProxy = createProxy(DataSource.class, secondDataSource, "MySQL");
        ExecutorService executorService = Executors.newFixedThreadPool(2);
        try {
            Future<RDBJobEventRepository> first = executorService.submit(() -> RDBJobEventRepository.getInstance(dataSource));
            Future<RDBJobEventRepository> second = executorService.submit(() -> RDBJobEventRepository.getInstance(secondProxy));
            assertTrue(null != first.get());
            assertTrue(null != second.get());
            assertTrue(existsUniqueIndex("JOB_STATUS_TRACE_LOG", "ID"));
        } finally {
            executorService.shutdownNow();
            secondDataSource.close();
        }
    }
    
    @Test
    void assertDB2OnLinuxUseDB2Dialect() throws SQLException {
        setUpDataSource("jdbc:h2:mem:db2_linux;MODE=DB2", "DB2/LINUXX8664");
        RDBJobEventRepository repository = RDBJobEventRepository.getInstance(dataSource);
        assertThat(ReflectionUtils.getFieldValue(repository, "tracingStorageDatabaseType"), instanceOf(DB2TracingStorageDatabaseType.class));
    }
    
    @Test
    void assertTypeOfExactProductNameTakesPrecedenceOverDB2Family() throws SQLException {
        TracingStorageDatabaseType exactType = mock(TracingStorageDatabaseType.class);
        when(exactType.getDatabaseProductName()).thenReturn("DB2/LINUXX8664");
        when(exactType.getType()).thenReturn("DB2");
        setUpDataSource("jdbc:h2:mem:db2_exact;MODE=DB2", "DB2/LINUXX8664");
        try (MockedStatic<ShardingSphereServiceLoader> serviceLoader = mockStatic(ShardingSphereServiceLoader.class)) {
            serviceLoader.when(() -> ShardingSphereServiceLoader.getServiceInstances(TracingStorageDatabaseType.class))
                    .thenReturn(Arrays.asList(new DB2TracingStorageDatabaseType(), exactType));
            assertThat(ReflectionUtils.getFieldValue(RDBJobEventRepository.getInstance(dataSource), "tracingStorageDatabaseType"), is(exactType));
        }
    }
    
    @Test
    void assertDB2CreateTablesAndIndexes() throws SQLException {
        setUpDataSource("jdbc:h2:mem:db2_create;MODE=DB2", "DB2");
        RDBJobEventRepository.getInstance(dataSource);
        assertTrue(existsIndex("JOB_STATUS_TRACE_LOG", "TASK_ID_STATE_INDEX"));
    }
    
    @Test
    void assertDB2AddJobExecutionEvent() throws SQLException {
        setUpDataSource("jdbc:h2:mem:db2_execution;MODE=DB2", "DB2");
        RDBJobEventRepository repository = RDBJobEventRepository.getInstance(dataSource);
        JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", ExecutionSource.NORMAL_TRIGGER, 0);
        assertTrue(repository.addJobExecutionEvent(startEvent));
        assertTrue(repository.addJobExecutionEvent(startEvent.executionSuccess()));
    }
    
    @Test
    void assertDB2AddJobStatusTraceEvent() throws SQLException {
        setUpDataSource("jdbc:h2:mem:db2_status;MODE=DB2", "DB2");
        assertAddJobStatusTraceEvent(RDBJobEventRepository.getInstance(dataSource));
    }
    
    private void assertAddJobStatusTraceEvent(final RDBJobEventRepository repository) throws SQLException {
        assertTrue(repository.addJobStatusTraceEvent(createJobStatusTraceEvent(State.TASK_STAGING)));
        assertTrue(repository.addJobStatusTraceEvent(createJobStatusTraceEvent(State.TASK_RUNNING)));
        assertTrue(repository.addJobStatusTraceEvent(createJobStatusTraceEvent(State.TASK_FINISHED)));
        assertThat(queryOriginalTaskIds(), is(Collections.nCopies(3, "fake_task_id")));
        assertThat(preparedSQLs.stream().filter(each -> each.toUpperCase().startsWith("SELECT")).count(), is(0L));
    }
    
    private JobStatusTraceEvent createJobStatusTraceEvent(final State state) {
        return new JobStatusTraceEvent("test_job", "fake_task_id", "fake_slave_id", ExecutionType.READY, "[0]", state, "message is empty.");
    }
    
    private List<String> queryOriginalTaskIds() throws SQLException {
        List<String> result = new ArrayList<>();
        try (
                Connection connection = hikariDataSource.getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement("SELECT original_task_id FROM JOB_STATUS_TRACE_LOG WHERE task_id = ?")) {
            preparedStatement.setString(1, "fake_task_id");
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                while (resultSet.next()) {
                    result.add(resultSet.getString(1));
                }
            }
        }
        return result;
    }
    
    private boolean existsUniqueIndex(final String tableName, final String columnName) throws SQLException {
        try (Connection connection = hikariDataSource.getConnection(); ResultSet resultSet = connection.getMetaData().getIndexInfo(connection.getCatalog(), null, tableName, false, false)) {
            while (resultSet.next()) {
                if (columnName.equalsIgnoreCase(resultSet.getString("COLUMN_NAME")) && !resultSet.getBoolean("NON_UNIQUE")) {
                    return true;
                }
            }
        }
        return false;
    }
    
    private boolean existsIndex(final String tableName, final String indexName) throws SQLException {
        try (Connection connection = hikariDataSource.getConnection(); ResultSet resultSet = connection.getMetaData().getIndexInfo(connection.getCatalog(), null, tableName, false, false)) {
            while (resultSet.next()) {
                if (indexName.equals(resultSet.getString("INDEX_NAME"))) {
                    return true;
                }
            }
        }
        return false;
    }
    
    private boolean isNullableColumn(final String tableName, final String columnName) throws SQLException {
        try (Connection connection = hikariDataSource.getConnection(); ResultSet resultSet = connection.getMetaData().getColumns(connection.getCatalog(), null, tableName, columnName)) {
            assertTrue(resultSet.next());
            return DatabaseMetaData.columnNullable == resultSet.getInt("NULLABLE");
        }
    }
    
    private void setUpDataSource(final String jdbcUrl, final String databaseProductName) {
        hikariDataSource = new HikariDataSource();
        hikariDataSource.setDriverClassName(org.h2.Driver.class.getName());
        hikariDataSource.setJdbcUrl(jdbcUrl);
        hikariDataSource.setUsername("sa");
        hikariDataSource.setPassword("");
        dataSource = createProxy(DataSource.class, hikariDataSource, databaseProductName);
    }
    
    private <T> T createProxy(final Class<T> type, final T target, final String databaseProductName) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if (DatabaseMetaData.class == type && "getDatabaseProductName".equals(method.getName())) {
                return databaseProductName;
            }
            if (Connection.class == type && "prepareStatement".equals(method.getName())) {
                preparedSQLs.add((String) args[0]);
            }
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (final InvocationTargetException ex) {
                throw ex.getCause();
            }
            if (result instanceof Connection) {
                return createProxy(Connection.class, (Connection) result, databaseProductName);
            }
            if (result instanceof DatabaseMetaData) {
                return createProxy(DatabaseMetaData.class, (DatabaseMetaData) result, databaseProductName);
            }
            return result;
        }));
    }
}
