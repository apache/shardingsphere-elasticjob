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

package org.apache.shardingsphere.elasticjob.reg.jdbc;

import com.zaxxer.hikari.HikariDataSource;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.exception.RegExceptionHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.sameInstance;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.isA;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JdbcTransactionsTest {
    
    private final DataSource pool = mock(DataSource.class);
    
    private final JdbcTransactions transactions = new JdbcTransactions(pool);
    
    @ParameterizedTest
    @ValueSource(strings = {"40001", "23505", "HYT00"})
    void assertRetryStartsAfterRollbackAndRelease(final String sqlState) throws SQLException {
        Connection first = mock(Connection.class);
        Connection second = mock(Connection.class);
        when(pool.getConnection()).thenReturn(first, second);
        String actual = transactions.write(connection -> {
            if (first == connection) {
                throw new SQLException("Conflict", sqlState, "HYT00".equals(sqlState) ? 50200 : 0);
            }
            return "done";
        });
        assertThat(actual, is("done"));
        InOrder order = inOrder(first, second);
        order.verify(first).setAutoCommit(false);
        order.verify(first).rollback();
        order.verify(first).close();
        order.verify(second).setAutoCommit(false);
        order.verify(second).commit();
        order.verify(second).close();
    }
    
    @Test
    void assertWriteWithLockTimeoutOnPooledConnection() throws Exception {
        JdbcConfiguration config = new JdbcConfiguration("jdbc:h2:mem:" + UUID.randomUUID(), "test");
        config.setSessionTimeoutMilliseconds(3000L);
        try (
                HikariDataSource dataSource = new HikariDataSource(config.toPoolConfig());
                Connection blocker = dataSource.getConnection()) {
            JdbcSchema.initialize(blocker, true);
            JdbcNodeStore nodes = new JdbcNodeStore(config.getNamespace());
            nodes.insert(blocker, "/job", "old");
            blocker.setAutoCommit(false);
            assertTrue(nodes.lock(blocker, "/job"));
            JdbcTransactions pooled = new JdbcTransactions(dataSource);
            AtomicInteger actualAttempts = new AtomicInteger();
            int actual = pooled.write(connection -> {
                actualAttempts.incrementAndGet();
                try {
                    return nodes.update(connection, "/job", "new");
                } catch (final SQLException ex) {
                    // Release the row only after the first attempt has timed out.
                    assertThat(ex.getErrorCode(), is(50200));
                    blocker.rollback();
                    throw ex;
                }
            });
            assertThat(actualAttempts.get(), is(2));
            assertThat(actual, is(1));
            assertThat(nodes.get(blocker, "/job"), is("new"));
        }
    }
    
    @Test
    void assertWriteWithRollbackFailurePreservesOriginalError() throws SQLException {
        Connection connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        SQLException failure = new SQLException("Invalid column", "42S22");
        SQLException rollbackFailure = new SQLException("Connection is closed");
        doThrow(rollbackFailure).when(connection).rollback();
        RegException actual = assertThrows(RegException.class, () -> transactions.write(ignored -> {
            throw failure;
        }));
        assertThat(actual.getCause(), sameInstance(failure));
        assertThat(failure.getSuppressed().length, is(1));
        assertThat(failure.getSuppressed()[0], sameInstance(rollbackFailure));
        verify(pool).getConnection();
    }
    
    @Test
    void assertReadDistinguishesConnectionFailuresFromOtherErrors() throws SQLException {
        SQLException other = new SQLException("Invalid query");
        when(pool.getConnection()).thenThrow(new SQLTransientConnectionException(), new SQLNonTransientConnectionException(), new SQLRecoverableException(), other);
        for (int i = 0; i < 3; i++) {
            RegException actual = assertThrows(RegException.class, () -> transactions.read(connection -> true));
            assertDoesNotThrow(() -> RegExceptionHandler.handleException(actual));
        }
        RegException actual = assertThrows(RegException.class, () -> transactions.read(connection -> true));
        assertThat(actual.getCause(), sameInstance(other));
    }
    
    @Test
    void assertNonRetryableFailureRollsBackOnce() throws SQLException {
        Connection connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        SQLException failure = new SQLException("Invalid column", "42S22");
        RegException actual = assertThrows(RegException.class, () -> transactions.write(ignored -> {
            throw failure;
        }));
        assertThat(actual.getCause(), sameInstance(failure));
        verify(connection).rollback();
        verify(pool).getConnection();
    }
    
    @Test
    void assertRetryStopsOnInterrupt() throws SQLException {
        Connection connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        try {
            RegException actual = assertThrows(RegException.class, () -> transactions.write(ignored -> {
                Thread.currentThread().interrupt();
                throw new SQLException("Deadlock", "40001");
            }));
            assertTrue(Thread.currentThread().isInterrupted());
            assertThat(actual.getCause(), isA(InterruptedException.class));
        } finally {
            Thread.interrupted();
        }
        verify(connection).rollback();
        verify(pool).getConnection();
    }
    
    @Test
    void assertKernelIgnoresOnlyRegistryConflictsAndConnectionLoss() throws SQLException {
        Connection connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        doThrow(new SQLException("Connection lost", "08006")).when(connection).commit();
        RegException actual = assertThrows(RegException.class, () -> transactions.write(ignored -> true));
        assertDoesNotThrow(() -> RegExceptionHandler.handleException(actual));
        assertDoesNotThrow(() -> RegExceptionHandler.handleException(new JdbcConflictException(TransactionOperation.opDelete("/missing"))));
        assertThrows(RegException.class, () -> RegExceptionHandler.handleException(new SQLException("Unrelated database failure", "08006")));
        verify(pool).getConnection();
    }
    
    @Test
    void assertFailedCommitIsNotRetriedEvenWithRetryableSqlState() throws SQLException {
        Connection connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        SQLException failure = new SQLException("Commit failed", "40001");
        doThrow(failure).when(connection).commit();
        RegException actual = assertThrows(RegException.class, () -> transactions.write(ignored -> true));
        assertThat(actual.getCause(), sameInstance(failure));
        verify(pool).getConnection();
        verify(connection).close();
    }
}
