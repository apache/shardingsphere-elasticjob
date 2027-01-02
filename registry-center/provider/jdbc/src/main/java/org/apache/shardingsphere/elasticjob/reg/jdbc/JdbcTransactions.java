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

import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Runs a write on one connection, retrying transient statement failures on a fresh connection.
 */
@RequiredArgsConstructor
final class JdbcTransactions {
    
    private static final int MAX_RETRIES = 8;
    
    private final DataSource dataSource;
    
    <T> T read(final Operation<T> operation) {
        try (Connection connection = dataSource.getConnection()) {
            return operation.execute(connection);
        } catch (final SQLException ex) {
            throw translate(ex);
        }
    }
    
    private RegException translate(final SQLException cause) {
        if (cause instanceof SQLTransientConnectionException || cause instanceof SQLNonTransientConnectionException || cause instanceof SQLRecoverableException
                || null != cause.getSQLState() && cause.getSQLState().startsWith("08")) {
            return new RegException(new ConnectionFailure(cause));
        }
        return new RegException(cause);
    }
    
    <T> T write(final Operation<T> operation) {
        for (int attempt = 0;; attempt++) {
            if (attempt > 0) {
                backOff();
            }
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                T result;
                try {
                    result = operation.execute(connection);
                } catch (final JdbcConflictException ex) {
                    rollback(connection, ex);
                    throw ex;
                } catch (final SQLException ex) {
                    rollback(connection, ex);
                    if (attempt >= MAX_RETRIES || !isRetryable(ex)) {
                        throw ex;
                    }
                    continue;
                }
                // A failed commit has an unknown outcome. Never replay it.
                connection.commit();
                return result;
            } catch (final SQLException ex) {
                throw translate(ex);
            }
        }
    }
    
    private void backOff() {
        try {
            TimeUnit.MILLISECONDS.sleep(ThreadLocalRandom.current().nextLong(5L, 51L));
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RegException(ex);
        }
    }
    
    private void rollback(final Connection connection, final Exception cause) {
        try {
            connection.rollback();
        } catch (final SQLException ex) {
            // HikariCP may already have evicted the connection on an H2 lock timeout.
            cause.addSuppressed(ex);
        }
    }
    
    private boolean isRetryable(final SQLException cause) {
        // H2 deadlock, lock timeout or a concurrent insert between the UPDATE and INSERT of persist.
        return "40001".equals(cause.getSQLState()) || 50200 == cause.getErrorCode() || "23505".equals(cause.getSQLState());
    }
    
    @FunctionalInterface
    interface Operation<T> {
        
        T execute(Connection connection) throws SQLException;
    }
    
    // Only the registry center's own connection failures may be ignored, never arbitrary SQL exceptions.
    static final class ConnectionFailure extends Exception {
        
        private static final long serialVersionUID = 1L;
        
        private ConnectionFailure(final SQLException cause) {
            super(cause);
        }
    }
}
