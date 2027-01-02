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

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;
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
        String result = transactions.write(connection -> {
            if (first == connection) {
                throw new SQLException("Conflict", sqlState, "HYT00".equals(sqlState) ? 50200 : 0);
            }
            return "done";
        });
        assertThat(result, is("done"));
        InOrder order = inOrder(first, second);
        order.verify(first).setAutoCommit(false);
        order.verify(first).rollback();
        order.verify(first).close();
        order.verify(second).setAutoCommit(false);
        order.verify(second).commit();
        order.verify(second).close();
    }
    
    @Test
    void assertReadDistinguishesConnectionFailuresFromOtherErrors() throws SQLException {
        SQLException other = new SQLException("Invalid query");
        when(pool.getConnection()).thenThrow(new SQLTransientConnectionException(), new SQLNonTransientConnectionException(), new SQLRecoverableException(), other);
        for (int i = 0; i < 3; i++) {
            RegException failure = assertThrows(RegException.class, () -> transactions.read(connection -> true));
            assertDoesNotThrow(() -> RegExceptionHandler.handleException(failure));
        }
        assertSame(other, assertThrows(RegException.class, () -> transactions.read(connection -> true)).getCause());
    }
    
    @Test
    void assertNonRetryableFailureRollsBackOnce() throws SQLException {
        Connection connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        SQLException failure = new SQLException("Invalid column", "42S22");
        RegException actual = assertThrows(RegException.class, () -> transactions.write(ignored -> {
            throw failure;
        }));
        assertSame(failure, actual.getCause());
        verify(connection).rollback();
        verify(pool).getConnection();
    }
    
    @Test
    void assertRetryStopsOnInterrupt() throws SQLException {
        Connection connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        try {
            RegException failure = assertThrows(RegException.class, () -> transactions.write(ignored -> {
                Thread.currentThread().interrupt();
                throw new SQLException("Deadlock", "40001");
            }));
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(failure.getCause() instanceof InterruptedException);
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
        RegException failure = assertThrows(RegException.class, () -> transactions.write(ignored -> true));
        assertDoesNotThrow(() -> RegExceptionHandler.handleException(failure));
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
        assertSame(failure, actual.getCause());
        verify(pool).getConnection();
        verify(connection).close();
    }
}
