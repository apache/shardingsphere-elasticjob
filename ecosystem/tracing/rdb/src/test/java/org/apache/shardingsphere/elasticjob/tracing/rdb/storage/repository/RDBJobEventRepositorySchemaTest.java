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
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RDBJobEventRepositorySchemaTest {
    
    private final List<HikariDataSource> dataSources = new ArrayList<>();
    
    @AfterEach
    void tearDown() {
        dataSources.forEach(HikariDataSource::close);
    }
    
    @Test
    void assertTablesAndIndexesAreCreatedInTheSchemaOfTheDataSource() throws SQLException {
        String url = "jdbc:h2:mem:own_schema;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS %1$s\\;SET SCHEMA %1$s";
        RDBJobEventRepository.getInstance(createDataSource(String.format(url, "APP1")));
        HikariDataSource secondDataSource = createDataSource(String.format(url, "APP2"));
        assertAddJobStatusTraceEvent(RDBJobEventRepository.getInstance(secondDataSource));
        assertEquals(1, count(secondDataSource, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES WHERE TABLE_SCHEMA = 'APP2' AND INDEX_NAME = 'TASK_ID_STATE_INDEX'"));
    }
    
    @Test
    void assertTablesWhichAreReachedThroughTheSchemaSearchPathAreUsed() throws SQLException {
        String url = "jdbc:h2:mem:search_path;DB_CLOSE_DELAY=-1";
        RDBJobEventRepository.getInstance(createDataSource(url));
        HikariDataSource secondDataSource = createDataSource(url + ";INIT=CREATE SCHEMA IF NOT EXISTS APP\\;SET SCHEMA APP\\;SET SCHEMA_SEARCH_PATH APP,PUBLIC");
        assertAddJobStatusTraceEvent(RDBJobEventRepository.getInstance(secondDataSource));
        assertEquals(0, count(secondDataSource, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'APP'"));
    }
    
    @Test
    void assertTablesAreCreatedWhenTheSchemaOnlyHasTablesOfAnotherCase() throws SQLException {
        String url = "jdbc:h2:mem:other_case;DB_CLOSE_DELAY=-1";
        RDBJobEventRepository.getInstance(createDataSource(url + ";INIT=CREATE SCHEMA IF NOT EXISTS APP1\\;SET SCHEMA APP1"));
        execute(createDataSource(url), "CREATE TABLE \"job_status_trace_log\" (id INT)");
        // H2 reports a table which only differs in case with the SQL state 42S03.
        assertAddJobStatusTraceEvent(RDBJobEventRepository.getInstance(createDataSource(url + ";INIT=SET SCHEMA PUBLIC")));
    }
    
    @Test
    void assertMigrationOnlyConsidersTheCurrentSchema() throws SQLException {
        String url = "jdbc:h2:mem:migration_schema;DB_CLOSE_DELAY=-1;MODE=MySQL";
        HikariDataSource otherDataSource = createDataSource(url);
        execute(otherDataSource, "CREATE SCHEMA OTHER");
        // The table of another schema has a unique index on the ID, which the table of the current schema does not have yet.
        execute(otherDataSource, "CREATE TABLE OTHER.JOB_STATUS_TRACE_LOG (id VARCHAR(40) UNIQUE)");
        HikariDataSource dataSource = createDataSource(url);
        execute(dataSource, "CREATE TABLE JOB_STATUS_TRACE_LOG (id VARCHAR(40) NOT NULL, job_name VARCHAR(100), original_task_id VARCHAR(1000), task_id VARCHAR(1000), "
                + "slave_id VARCHAR(50), execution_type VARCHAR(20), sharding_item VARCHAR(255), state VARCHAR(20), message VARCHAR(4000), creation_time TIMESTAMP)");
        assertAddJobStatusTraceEvent(RDBJobEventRepository.getInstance(asMySQL(DataSource.class, dataSource)));
        assertEquals(1, count(dataSource, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = 'JOB_STATUS_TRACE_LOG'"));
    }
    
    @Test
    void assertDriverWithoutSchemaSupport() throws SQLException {
        String url = "jdbc:h2:mem:no_schema_support;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS %1$s\\;SET SCHEMA %1$s";
        RDBJobEventRepository.getInstance(createDataSource(String.format(url, "APP1")));
        assertAddJobStatusTraceEvent(RDBJobEventRepository.getInstance(withoutSchemaSupport(DataSource.class, createDataSource(String.format(url, "APP2")))));
    }
    
    // Behaves like jTDS, which only implements JDBC 3.0.
    private <T> T withoutSchemaSupport(final Class<T> type, final T target) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if ("getSchema".equals(method.getName())) {
                throw new AbstractMethodError();
            }
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (final InvocationTargetException ex) {
                throw ex.getCause();
            }
            return result instanceof Connection ? withoutSchemaSupport(Connection.class, (Connection) result) : result;
        }));
    }
    
    @Test
    void assertIndexIsFoundWhenTheSchemaNameDiffersInCase() throws SQLException {
        HikariDataSource dataSource = createDataSource("jdbc:h2:mem:schema_case;DB_CLOSE_DELAY=-1;MODE=MySQL");
        execute(dataSource, "CREATE TABLE JOB_STATUS_TRACE_LOG (id VARCHAR(40) NOT NULL UNIQUE, job_name VARCHAR(100), original_task_id VARCHAR(1000), task_id VARCHAR(1000), "
                + "slave_id VARCHAR(50), execution_type VARCHAR(20), sharding_item VARCHAR(255), state VARCHAR(20), message VARCHAR(4000), creation_time TIMESTAMP)");
        // MySQL Connector/J with `databaseTerm=SCHEMA` returns the database name as written in the URL.
        assertAddJobStatusTraceEvent(RDBJobEventRepository.getInstance(asMySQL(DataSource.class, dataSource)));
        assertEquals(1, count(dataSource, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS WHERE TABLE_NAME = 'JOB_STATUS_TRACE_LOG' AND CONSTRAINT_TYPE = 'UNIQUE'"));
    }
    
    private <T> T asMySQL(final Class<T> type, final T target) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if ("getDatabaseProductName".equals(method.getName())) {
                return "MySQL";
            }
            if ("getSchema".equals(method.getName())) {
                return "public";
            }
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (final InvocationTargetException ex) {
                throw ex.getCause();
            }
            if (result instanceof Connection) {
                return asMySQL(Connection.class, (Connection) result);
            }
            return result instanceof DatabaseMetaData ? asMySQL(DatabaseMetaData.class, (DatabaseMetaData) result) : result;
        }));
    }
    
    private void execute(final HikariDataSource dataSource, final String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
    
    private void assertAddJobStatusTraceEvent(final RDBJobEventRepository repository) {
        assertTrue(repository.addJobStatusTraceEvent(new JobStatusTraceEvent("test_job", "fake_task_id", "fake_slave_id", ExecutionType.READY, "0", State.TASK_RUNNING, "")));
    }
    
    private int count(final HikariDataSource dataSource, final String sql) throws SQLException {
        try (
                Connection connection = dataSource.getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement(sql);
                ResultSet resultSet = preparedStatement.executeQuery()) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }
    
    private HikariDataSource createDataSource(final String url) {
        HikariDataSource result = new HikariDataSource();
        result.setJdbcUrl(url);
        result.setUsername("sa");
        dataSources.add(result);
        return result;
    }
}
