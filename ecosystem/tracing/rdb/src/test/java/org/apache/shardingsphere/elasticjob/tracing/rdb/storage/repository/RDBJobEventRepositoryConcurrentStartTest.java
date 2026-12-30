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
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Another job instance is simulated by running a DDL statement on a separate connection just before the repository runs it.
 */
class RDBJobEventRepositoryConcurrentStartTest {
    
    private final HikariDataSource hikariDataSource = new HikariDataSource();
    
    private final List<String> createdByOtherInstance = new ArrayList<>();
    
    @AfterEach
    void tearDown() {
        hikariDataSource.close();
    }
    
    @Test
    void assertTablesAreCreatedByAnotherInstanceMeanwhile() throws SQLException {
        assertStartWithConcurrentStatements("concurrent_tables", "CREATE TABLE");
        assertEquals(2, createdByOtherInstance.size());
    }
    
    @Test
    void assertIndexIsCreatedByAnotherInstanceMeanwhile() throws SQLException {
        assertStartWithConcurrentStatements("concurrent_index", "CREATE INDEX");
        assertEquals(1, createdByOtherInstance.size());
    }
    
    @Test
    void assertIndexFailureWithoutAnotherInstanceIsReported() {
        hikariDataSource.setJdbcUrl("jdbc:h2:mem:failed_index");
        hikariDataSource.setUsername("sa");
        DataSource dataSource = createProxy(DataSource.class, hikariDataSource, "CREATE INDEX", sql -> {
            throw new SQLException("no privilege");
        });
        assertThrows(SQLException.class, () -> RDBJobEventRepository.getInstance(dataSource));
    }
    
    private void assertStartWithConcurrentStatements(final String database, final String statementPrefix) throws SQLException {
        hikariDataSource.setJdbcUrl("jdbc:h2:mem:" + database);
        hikariDataSource.setUsername("sa");
        // PostgreSQL has no IF NOT EXISTS in its statements, so the statement which comes second fails.
        RDBJobEventRepository repository = RDBJobEventRepository.getInstance(createProxy(DataSource.class, hikariDataSource, statementPrefix, this::createByOtherInstance));
        assertTrue(repository.addJobStatusTraceEvent(new JobStatusTraceEvent("test_job", "fake_task_id", "fake_slave_id", ExecutionType.READY, "0", State.TASK_RUNNING, "")));
    }
    
    private <T> T createProxy(final Class<T> type, final T target, final String statementPrefix, final BeforeStatement beforeStatement) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if (DatabaseMetaData.class == type && "getDatabaseProductName".equals(method.getName())) {
                return "PostgreSQL";
            }
            if (Connection.class == type && "prepareStatement".equals(method.getName()) && ((String) args[0]).startsWith(statementPrefix)) {
                beforeStatement.accept((String) args[0]);
            }
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (final InvocationTargetException ex) {
                throw ex.getCause();
            }
            if (result instanceof Connection) {
                return createProxy(Connection.class, (Connection) result, statementPrefix, beforeStatement);
            }
            if (result instanceof DatabaseMetaData) {
                return createProxy(DatabaseMetaData.class, (DatabaseMetaData) result, statementPrefix, beforeStatement);
            }
            return result;
        }));
    }
    
    private void createByOtherInstance(final String sql) throws SQLException {
        if (createdByOtherInstance.contains(sql)) {
            return;
        }
        createdByOtherInstance.add(sql);
        try (Connection connection = hikariDataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
    
    private interface BeforeStatement {
        
        void accept(String sql) throws SQLException;
    }
}
