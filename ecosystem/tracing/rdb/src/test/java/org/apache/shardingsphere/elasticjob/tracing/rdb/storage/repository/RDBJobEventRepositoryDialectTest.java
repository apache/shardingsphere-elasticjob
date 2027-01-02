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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.event.JobTracingEventBus;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent.ExecutionSource;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.elasticjob.spi.tracing.storage.TracingStorageConfiguration;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.TracingStorageDatabaseType;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.impl.DB2TracingStorageDatabaseType;
import org.apache.shardingsphere.infra.spi.ShardingSphereServiceLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.reflect.UndeclaredThrowableException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Run the SQL of the dialects of other databases on H2 in its compatibility modes.
 *
 * <p>H2 reports its own product name in any compatibility mode, so it is replaced by the one of the database to be simulated.</p>
 */
@Isolated
class RDBJobEventRepositoryDialectTest {
    
    private static final String ORACLE_TABLE_WITH_NOT_NULL_ORIGINAL_TASK_ID = "CREATE TABLE JOB_STATUS_TRACE_LOG (id VARCHAR(40) NOT NULL, job_name VARCHAR(100) NOT NULL, "
            + "original_task_id VARCHAR(255) NOT NULL, task_id VARCHAR(255) NOT NULL, slave_id VARCHAR(50) NOT NULL, execution_type VARCHAR(20) NOT NULL, "
            + "sharding_item VARCHAR(100) NOT NULL, state VARCHAR(20) NOT NULL, message VARCHAR(4000) NULL, creation_time TIMESTAMP NULL, PRIMARY KEY (id))";
    
    private static final String MYSQL_TABLE_WITHOUT_STATUS_ID_UNIQUE = "CREATE TABLE JOB_STATUS_TRACE_LOG (auto_id INT NOT NULL AUTO_INCREMENT, id VARCHAR(40) NOT NULL, "
            + "job_name VARCHAR(100) NOT NULL, original_task_id VARCHAR(255) NOT NULL, task_id VARCHAR(255) NOT NULL, slave_id VARCHAR(50) NOT NULL, "
            + "execution_type VARCHAR(20) NOT NULL, sharding_item VARCHAR(100) NOT NULL, state VARCHAR(20) NOT NULL, message VARCHAR(4000) NULL, "
            + "creation_time TIMESTAMP NULL, PRIMARY KEY (auto_id))";
    
    private final List<String> preparedSQLs = new ArrayList<>();
    
    private final List<String> stringParameters = new ArrayList<>();
    
    private final List<String> nationalStringParameters = new ArrayList<>();
    
    private Throwable nationalStringFailure;
    
    private BeforePreparedStatement beforePrepareStatement;
    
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
    
    @ParameterizedTest
    @MethodSource("mySQLStatusTableMigrationFailures")
    void assertMySQLStatusTableMigrationFailureKeepsTracingEnabled(final String name, final String statementPrefix, final SQLException failure) throws SQLException {
        setUpDataSource("jdbc:h2:mem:mysql_migration_" + name + ";MODE=MySQL", "MySQL");
        try (Connection connection = hikariDataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(MYSQL_TABLE_WITHOUT_STATUS_ID_UNIQUE);
        }
        beforePrepareStatement = sql -> {
            if (sql.startsWith(statementPrefix)) {
                throw failure;
            }
        };
        List<ILoggingEvent> warnings = collectWarnings(() -> {
            JobTracingEventBus eventBus = new JobTracingEventBus(new TracingConfiguration<>("RDB", (TracingStorageConfiguration<DataSource>) () -> dataSource));
            try {
                assertTrue(eventBus.isEnabled());
            } finally {
                eventBus.close();
            }
        });
        assertThat(warnings.size(), is(1));
        assertTrue(warnings.get(0).getFormattedMessage().contains("JOB_STATUS_TRACE_LOG"));
        assertThat(warnings.get(0).getThrowableProxy().getMessage(), is(failure.getMessage()));
        assertFalse(existsUniqueIndex("JOB_STATUS_TRACE_LOG", "ID"));
        assertThat(preparedSQLs.stream().filter(each -> each.startsWith(statementPrefix)).count(), is(1L));
        RDBJobEventRepository repository = RDBJobEventRepository.getInstance(dataSource);
        assertThat(preparedSQLs.stream().filter(each -> each.startsWith(statementPrefix)).count(), is(1L));
        assertTrue(repository.addJobStatusTraceEvent(createJobStatusTraceEvent(State.TASK_RUNNING)));
        JobExecutionEvent startEvent = createJobExecutionEvent();
        assertTrue(repository.addJobExecutionEvent(startEvent));
        assertTrue(repository.addJobExecutionEvent(startEvent.executionSuccess()));
        assertThat(countRows("SELECT COUNT(*) FROM JOB_STATUS_TRACE_LOG"), is(1));
        assertThat(countRows("SELECT COUNT(*) FROM JOB_EXECUTION_LOG"), is(1));
    }
    
    private static Stream<Arguments> mySQLStatusTableMigrationFailures() {
        return Stream.of(
                Arguments.of("alter_denied", "ALTER TABLE JOB_STATUS_TRACE_LOG", new SQLException("ALTER command denied to user 'app'@'%' for table 'JOB_STATUS_TRACE_LOG'", "42000", 1142)),
                Arguments.of("select_denied", "SELECT id FROM JOB_STATUS_TRACE_LOG", new SQLException("SELECT command denied to user 'app'@'%' for table 'JOB_STATUS_TRACE_LOG'", "42000", 1142)));
    }
    
    @Test
    void assertMySQLStatusTableMigrationTransientRetriesExhaustedKeepsTracingEnabled() throws SQLException {
        setUpDataSource("jdbc:h2:mem:mysql_migration_retries_exhausted;MODE=MySQL", "MySQL");
        try (Connection connection = hikariDataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(MYSQL_TABLE_WITHOUT_STATUS_ID_UNIQUE);
        }
        SQLException failure = new SQLException("Duplicate entry for key 'JOB_STATUS_TRACE_LOG_ID_UNIQUE'", "23000", 1062);
        beforePrepareStatement = sql -> {
            if (sql.startsWith("ALTER TABLE JOB_STATUS_TRACE_LOG")) {
                throw failure;
            }
        };
        List<RDBJobEventRepository> repositories = new ArrayList<>();
        List<ILoggingEvent> warnings = collectWarnings(() -> {
            try {
                repositories.add(RDBJobEventRepository.getInstance(dataSource));
            } catch (final SQLException ex) {
                throw new IllegalStateException(ex);
            }
        });
        assertThat(repositories.size(), is(1));
        assertThat(preparedSQLs.stream().filter(each -> each.startsWith("ALTER TABLE JOB_STATUS_TRACE_LOG")).count(), is(5L));
        assertThat(warnings.size(), is(1));
        assertTrue(warnings.get(0).getFormattedMessage().contains("JOB_STATUS_TRACE_LOG"));
        assertThat(warnings.get(0).getThrowableProxy().getMessage(), is(failure.getMessage()));
        assertFalse(existsUniqueIndex("JOB_STATUS_TRACE_LOG", "ID"));
        assertTrue(repositories.get(0).addJobStatusTraceEvent(createJobStatusTraceEvent(State.TASK_RUNNING)));
        assertThat(countRows("SELECT COUNT(*) FROM JOB_STATUS_TRACE_LOG"), is(1));
    }
    
    @Test
    void assertMySQLStatusTableMigrationCompletedConcurrentlyOnLastAttemptSkipsWarning() throws SQLException {
        setUpDataSource("jdbc:h2:mem:mysql_migration_last_attempt;MODE=MySQL", "MySQL");
        try (Connection connection = hikariDataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(MYSQL_TABLE_WITHOUT_STATUS_ID_UNIQUE);
        }
        AtomicInteger alterAttempts = new AtomicInteger();
        beforePrepareStatement = sql -> {
            if (!sql.startsWith("ALTER TABLE JOB_STATUS_TRACE_LOG")) {
                return;
            }
            if (alterAttempts.incrementAndGet() < 5) {
                throw new SQLException("Duplicate entry for key 'JOB_STATUS_TRACE_LOG_ID_UNIQUE'", "23000", 1062);
            }
            try (Connection connection = hikariDataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
        };
        List<RDBJobEventRepository> repositories = new ArrayList<>();
        List<ILoggingEvent> warnings = collectWarnings(() -> {
            try {
                repositories.add(RDBJobEventRepository.getInstance(dataSource));
            } catch (final SQLException ex) {
                throw new IllegalStateException(ex);
            }
        });
        assertThat(repositories.size(), is(1));
        assertThat(preparedSQLs.stream().filter(each -> each.startsWith("ALTER TABLE JOB_STATUS_TRACE_LOG")).count(), is(5L));
        assertTrue(warnings.isEmpty());
        assertTrue(existsUniqueIndex("JOB_STATUS_TRACE_LOG", "ID"));
        assertTrue(repositories.get(0).addJobStatusTraceEvent(createJobStatusTraceEvent(State.TASK_RUNNING)));
        assertThat(countRows("SELECT COUNT(*) FROM JOB_STATUS_TRACE_LOG"), is(1));
    }
    
    private List<ILoggingEvent> collectWarnings(final Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(RDBJobEventRepository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
        return appender.list.stream().filter(each -> Level.WARN == each.getLevel()).collect(Collectors.toList());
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
    void assertPostgreSQLReplaceNulCharacter() throws SQLException {
        setUpDataSource("jdbc:h2:mem:postgresql_nul_character;MODE=PostgreSQL", "PostgreSQL");
        assertStoredFailureTexts("Nul character not allowed: a?b.csv");
    }
    
    @Test
    void assertOracleKeepNulCharacter() throws SQLException {
        setUpDataSource("jdbc:h2:mem:oracle_nul_character;MODE=Oracle", "Oracle");
        assertStoredFailureTexts("Nul character not allowed: a\0b.csv");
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
    
    @Test
    @ResourceLock(Resources.LOCALE)
    void assertPostgreSQLSecondStartWithEnglishLocale() throws SQLException {
        assertPostgreSQLSecondStartWithLocale(Locale.ENGLISH, "postgresql_locale_en");
    }
    
    @Test
    @ResourceLock(Resources.LOCALE)
    void assertPostgreSQLSecondStartWithTurkishLocale() throws SQLException {
        assertPostgreSQLSecondStartWithLocale(new Locale("tr", "TR"), "postgresql_locale_tr");
    }
    
    @Test
    @ResourceLock(Resources.LOCALE)
    void assertPostgreSQLSecondStartWithAzerbaijaniLocale() throws SQLException {
        assertPostgreSQLSecondStartWithLocale(new Locale("az", "AZ"), "postgresql_locale_az");
    }
    
    @Test
    @ResourceLock(Resources.LOCALE)
    void assertPostgreSQLTaskIdIndexCheckWithTurkishLocale() throws SQLException, ReflectiveOperationException {
        assertPostgreSQLTaskIdIndexCheckWithLocale(new Locale("tr", "TR"), "postgresql_task_index_tr");
    }
    
    @Test
    @ResourceLock(Resources.LOCALE)
    void assertPostgreSQLTaskIdIndexCheckWithAzerbaijaniLocale() throws SQLException, ReflectiveOperationException {
        assertPostgreSQLTaskIdIndexCheckWithLocale(new Locale("az", "AZ"), "postgresql_task_index_az");
    }
    
    @Test
    void assertSQLServerBindUnicodeColumnsAsNationalStrings() throws SQLException {
        setUpDataSource("jdbc:h2:mem:sqlserver_national_string;MODE=MSSQLServer", "Microsoft SQL Server");
        addEventsOfEveryStatement(RDBJobEventRepository.getInstance(dataSource));
        List<String> unicodeValues = Arrays.asList("job_name_value", "task_id_value", "original_task_id_value", "hostname_value", "failure_cause_value", "message_value");
        assertThat(new HashSet<>(nationalStringParameters), is(new HashSet<>(unicodeValues)));
        assertTrue(Collections.disjoint(stringParameters, unicodeValues));
    }
    
    @ParameterizedTest
    @MethodSource("nationalStringFailures")
    void assertSQLServerWithDriverWithoutNationalString(final String name, final Throwable failure) throws SQLException {
        nationalStringFailure = failure;
        setUpDataSource("jdbc:h2:mem:sqlserver_without_" + name + ";MODE=MSSQLServer", "Microsoft SQL Server");
        addEventsOfEveryStatement(RDBJobEventRepository.getInstance(dataSource));
        assertThat(countRows("SELECT COUNT(*) FROM JOB_EXECUTION_LOG WHERE job_name = 'job_name_value' AND task_id = 'task_id_value' AND hostname = 'hostname_value'"), is(4));
        assertThat(countRows("SELECT COUNT(*) FROM JOB_EXECUTION_LOG WHERE failure_cause = 'failure_cause_value'"), is(2));
        assertThat(countRows("SELECT COUNT(*) FROM JOB_STATUS_TRACE_LOG WHERE original_task_id = 'original_task_id_value' AND message = 'message_value'"), is(1));
    }
    
    private static Stream<Arguments> nationalStringFailures() {
        return Stream.of(
                Arguments.of("not_implemented", new AbstractMethodError()),
                Arguments.of("not_supported", new SQLFeatureNotSupportedException()),
                // Druid reports the error of the driver this way.
                Arguments.of("wrapped_in_sql_exception", new SQLException("Error", new AbstractMethodError())),
                // A dynamic proxy which invokes the driver by reflection reports it this way.
                Arguments.of("wrapped_by_proxy", new UndeclaredThrowableException(new InvocationTargetException(new AbstractMethodError()))),
                Arguments.of("wrapped_in_runtime_exception", new IllegalStateException(new AbstractMethodError())));
    }
    
    @Test
    void assertOracleBindStringsWithoutNationalCharacterSet() throws SQLException {
        setUpDataSource("jdbc:h2:mem:oracle_national_string;MODE=Oracle", "Oracle");
        addEventsOfEveryStatement(RDBJobEventRepository.getInstance(dataSource));
        assertThat(nationalStringParameters, is(Collections.emptyList()));
    }
    
    private void addEventsOfEveryStatement(final RDBJobEventRepository repository) {
        JobExecutionEvent success = createJobExecutionEvent();
        assertTrue(repository.addJobExecutionEvent(success));
        assertTrue(repository.addJobExecutionEvent(success.executionSuccess()));
        JobExecutionEvent failure = createJobExecutionEvent();
        assertTrue(repository.addJobExecutionEvent(failure));
        assertTrue(repository.addJobExecutionEvent(failure.executionFailure("failure_cause_value")));
        assertTrue(repository.addJobExecutionEvent(createJobExecutionEvent().executionSuccess()));
        assertTrue(repository.addJobExecutionEvent(createJobExecutionEvent().executionFailure("failure_cause_value")));
        assertTrue(repository.addJobStatusTraceEvent(new JobStatusTraceEvent(UUID.randomUUID().toString(), "job_name_value", "original_task_id_value", "task_id_value",
                "fake_slave_id", ExecutionType.READY, "0", State.TASK_FINISHED, "message_value", new Date())));
    }
    
    private JobExecutionEvent createJobExecutionEvent() {
        return new JobExecutionEvent("hostname_value", "127.0.0.1", "task_id_value", "job_name_value", ExecutionSource.NORMAL_TRIGGER, 0);
    }
    
    private void assertPostgreSQLSecondStartWithLocale(final Locale locale, final String databaseName) throws SQLException {
        String jdbcUrl = "jdbc:h2:mem:" + databaseName + ";DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Locale originalLocale = Locale.getDefault();
        setUpDataSource(jdbcUrl, "PostgreSQL");
        HikariDataSource secondDataSource = createHikariDataSource(jdbcUrl);
        try {
            Locale.setDefault(locale);
            RDBJobEventRepository firstRepository = RDBJobEventRepository.getInstance(dataSource);
            preparedSQLs.clear();
            DataSource secondProxy = createProxy(DataSource.class, secondDataSource, "PostgreSQL");
            RDBJobEventRepository secondRepository = RDBJobEventRepository.getInstance(secondProxy);
            assertThat(secondRepository, is(not(firstRepository)));
            assertThat(preparedSQLs.stream().filter(this::isCreateTableOrIndexSQL).count(), is(0L));
            assertTrue(existsIndex("job_status_trace_log", "task_id_state_index"));
            JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", ExecutionSource.NORMAL_TRIGGER, 0);
            assertTrue(secondRepository.addJobExecutionEvent(startEvent));
            assertTrue(secondRepository.addJobStatusTraceEvent(createJobStatusTraceEvent(State.TASK_RUNNING)));
            assertThat(countRows("SELECT COUNT(*) FROM job_execution_log"), is(1));
            assertThat(countRows("SELECT COUNT(*) FROM job_status_trace_log"), is(1));
        } finally {
            Locale.setDefault(originalLocale);
            secondDataSource.close();
        }
    }
    
    private void assertPostgreSQLTaskIdIndexCheckWithLocale(final Locale locale, final String databaseName) throws SQLException, ReflectiveOperationException {
        String jdbcUrl = "jdbc:h2:mem:" + databaseName + ";DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Locale originalLocale = Locale.getDefault();
        setUpDataSource(jdbcUrl, "PostgreSQL");
        try {
            Locale.setDefault(locale);
            RDBJobEventRepository repository = RDBJobEventRepository.getInstance(dataSource);
            preparedSQLs.clear();
            Method method = RDBJobEventRepository.class.getDeclaredMethod("createTaskIdIndexIfNeeded", Connection.class);
            method.setAccessible(true);
            try (Connection connection = dataSource.getConnection()) {
                method.invoke(repository, connection);
            } catch (final InvocationTargetException ex) {
                if (ex.getCause() instanceof SQLException) {
                    throw (SQLException) ex.getCause();
                }
                throw ex;
            }
            assertThat(preparedSQLs.stream().filter(this::isCreateIndexSQL).count(), is(0L));
        } finally {
            Locale.setDefault(originalLocale);
        }
    }
    
    private boolean isCreateTableOrIndexSQL(final String sql) {
        String upperCaseSQL = sql.trim().toUpperCase(Locale.ROOT);
        return upperCaseSQL.startsWith("CREATE TABLE") || isCreateIndexSQL(upperCaseSQL);
    }
    
    private boolean isCreateIndexSQL(final String sql) {
        String upperCaseSQL = sql.trim().toUpperCase(Locale.ROOT);
        return upperCaseSQL.startsWith("CREATE INDEX") || upperCaseSQL.startsWith("CREATE UNIQUE INDEX");
    }
    
    private int countRows(final String sql) throws SQLException {
        try (
                Connection connection = hikariDataSource.getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement(sql);
                ResultSet resultSet = preparedStatement.executeQuery()) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }
    
    private HikariDataSource createHikariDataSource(final String jdbcUrl) {
        HikariDataSource result = new HikariDataSource();
        result.setDriverClassName(org.h2.Driver.class.getName());
        result.setJdbcUrl(jdbcUrl);
        result.setUsername("sa");
        result.setPassword("");
        return result;
    }
    
    private void assertAddJobStatusTraceEvent(final RDBJobEventRepository repository) throws SQLException {
        assertTrue(repository.addJobStatusTraceEvent(createJobStatusTraceEvent(State.TASK_STAGING)));
        assertTrue(repository.addJobStatusTraceEvent(createJobStatusTraceEvent(State.TASK_RUNNING)));
        assertTrue(repository.addJobStatusTraceEvent(createJobStatusTraceEvent(State.TASK_FINISHED)));
        assertThat(queryOriginalTaskIds(), is(Collections.nCopies(3, "fake_task_id")));
        assertThat(preparedSQLs.stream().filter(each -> each.toUpperCase().startsWith("SELECT")).count(), is(0L));
    }
    
    private void assertStoredFailureTexts(final String expected) throws SQLException {
        String text = "Nul character not allowed: a\0b.csv";
        RDBJobEventRepository repository = RDBJobEventRepository.getInstance(dataSource);
        JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", ExecutionSource.NORMAL_TRIGGER, 0);
        assertTrue(repository.addJobExecutionEvent(startEvent));
        assertTrue(repository.addJobExecutionEvent(startEvent.executionFailure(text)));
        assertTrue(repository.addJobStatusTraceEvent(new JobStatusTraceEvent("test_job", "fake_task_id", "fake_slave_id", ExecutionType.READY, "0", State.TASK_ERROR, text)));
        assertThat(queryText("SELECT failure_cause FROM JOB_EXECUTION_LOG"), is(expected));
        JobExecutionEvent eventWithoutStart = new JobExecutionEvent("localhost", "127.0.0.1", "other_task_id", "test_job", ExecutionSource.NORMAL_TRIGGER, 0);
        assertTrue(repository.addJobExecutionEvent(eventWithoutStart.executionFailure(text)));
        assertThat(queryText("SELECT failure_cause FROM JOB_EXECUTION_LOG WHERE task_id = 'other_task_id'"), is(expected));
        assertThat(queryText("SELECT message FROM JOB_STATUS_TRACE_LOG"), is(expected));
    }
    
    private String queryText(final String sql) throws SQLException {
        try (Connection connection = hikariDataSource.getConnection(); Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery(sql)) {
            assertTrue(resultSet.next());
            return resultSet.getString(1);
        }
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
                String sql = (String) args[0];
                preparedSQLs.add(sql);
                if (null != beforePrepareStatement) {
                    beforePrepareStatement.accept(sql);
                }
            }
            if (PreparedStatement.class == type && "setString".equals(method.getName()) && "PostgreSQL".equals(databaseProductName) && null != args[1] && ((String) args[1]).indexOf('\0') >= 0) {
                throw new SQLException("invalid byte sequence for encoding \"UTF8\": 0x00");
            }
            if (PreparedStatement.class == type && "setString".equals(method.getName())) {
                stringParameters.add((String) args[1]);
            }
            if (PreparedStatement.class == type && "setNString".equals(method.getName())) {
                if (null != nationalStringFailure) {
                    throw nationalStringFailure;
                }
                nationalStringParameters.add((String) args[1]);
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
            if (result instanceof PreparedStatement) {
                return createProxy(PreparedStatement.class, (PreparedStatement) result, databaseProductName);
            }
            if (result instanceof DatabaseMetaData) {
                return createProxy(DatabaseMetaData.class, (DatabaseMetaData) result, databaseProductName);
            }
            return result;
        }));
    }
    
    private interface BeforePreparedStatement {
        
        void accept(String sql) throws SQLException;
    }
}
