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

import com.google.common.base.Preconditions;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.HikariPool.PoolInitializationException;
import lombok.Locked;
import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.reg.base.RegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.List;

/**
 * Persistent nodes of the JDBC registry center. Kept internal until session and watch support is available.
 */
@RequiredArgsConstructor
final class JdbcRegistryCenter implements RegistryCenter, AutoCloseable {
    
    private final JdbcConfiguration config;
    
    // Operations share the lifecycle lock so close cannot shut the pool down while a connection is in use.
    private HikariDataSource dataSource;
    
    private JdbcTransactions transactions;
    
    private JdbcNodeStore nodes;
    
    @Override
    @Locked.Write
    public void init() {
        if (null != dataSource) {
            return;
        }
        HikariConfig poolConfig = config.toPoolConfig();
        HikariDataSource pool;
        try {
            // Resolve the driver before HikariCP wraps a missing driver in a plain RuntimeException.
            DriverManager.getDriver(poolConfig.getJdbcUrl());
            pool = new HikariDataSource(poolConfig);
        } catch (final SQLException | PoolInitializationException ex) {
            throw new RegException(ex);
        }
        try {
            try (Connection connection = pool.getConnection()) {
                JdbcSchema.initialize(connection, config.isAutoCreateTables());
            }
            transactions = new JdbcTransactions(pool);
            nodes = new JdbcNodeStore(config.getNamespace());
            dataSource = pool;
        } catch (final SQLException | IOException ex) {
            throw new RegException(ex);
        } finally {
            if (null == dataSource) {
                pool.close();
            }
        }
    }
    
    @Override
    @Locked.Write
    public void close() {
        if (null != dataSource) {
            dataSource.close();
            dataSource = null;
        }
    }
    
    @Override
    public String get(final String key) {
        return getDirectly(key);
    }
    
    @Locked.Read
    String getDirectly(final String key) {
        checkKey(key);
        return null == dataSource ? null : transactions.read(connection -> nodes.get(connection, key));
    }
    
    private void checkKey(final String key) {
        Preconditions.checkArgument(key.length() <= 255, "Registry path exceeds 255 characters.");
    }
    
    @Override
    @Locked.Read
    public boolean isExisted(final String key) {
        checkKey(key);
        return null != dataSource && (isRoot(key) || transactions.read(connection -> nodes.exists(connection, key)));
    }
    
    private boolean isRoot(final String key) {
        return key.isEmpty() || "/".equals(key);
    }
    
    @Locked.Read
    List<String> getChildrenKeys(final String key) {
        checkKey(key);
        return null == dataSource ? Collections.emptyList() : transactions.read(connection -> nodes.children(connection, key));
    }
    
    int getNumChildren(final String key) {
        return getChildrenKeys(key).size();
    }
    
    @Override
    @Locked.Read
    public void persist(final String key, final String value) {
        checkKey(key);
        transactions.write(connection -> {
            if (0 == nodes.update(connection, key, value)) {
                nodes.insert(connection, key, value);
            }
            return null;
        });
    }
    
    @Override
    public void update(final String key, final String value) {
        persist(key, value);
    }
    
    @Override
    @Locked.Read
    public void remove(final String key) {
        checkKey(key);
        if (null != dataSource) {
            transactions.write(connection -> nodes.remove(connection, key));
        }
    }
    
    boolean compareAndSet(final String key, final String expectedValue, final String value) {
        checkKey(key);
        Preconditions.checkNotNull(value);
        return changeIfEquals(key, expectedValue, value);
    }
    
    @Locked.Read
    private boolean changeIfEquals(final String key, final String expectedValue, final String value) {
        if (null == dataSource) {
            return false;
        }
        try {
            return transactions.write(connection -> null == expectedValue ? nodes.insertIfAbsent(connection, key, value) : nodes.replace(connection, key, expectedValue, value));
        } catch (final RegException ex) {
            if (ex.getCause() instanceof JdbcTransactions.ConnectionFailure) {
                return false;
            }
            throw ex;
        }
    }
    
    boolean removeIfEquals(final String key, final String expectedValue) {
        checkKey(key);
        Preconditions.checkNotNull(expectedValue);
        return changeIfEquals(key, expectedValue, null);
    }
    
    @Locked.Read
    void executeInTransaction(final List<TransactionOperation> operations) {
        for (TransactionOperation each : operations) {
            checkKey(each.getKey());
        }
        transactions.write(connection -> {
            for (TransactionOperation each : operations) {
                if (!execute(connection, each)) {
                    throw new JdbcConflictException(each);
                }
            }
            return null;
        });
    }
    
    private boolean execute(final Connection connection, final TransactionOperation operation) throws SQLException {
        String key = operation.getKey();
        switch (operation.getType()) {
            case CHECK_EXISTS:
                // JobNodeStorage prepends a check of the virtual root to every transaction.
                return isRoot(key) || nodes.lock(connection, key);
            case ADD:
                return nodes.insertIfAbsent(connection, key, operation.getValue());
            case UPDATE:
                return 1 == nodes.update(connection, key, operation.getValue());
            case DELETE:
                if (!nodes.lock(connection, key)) {
                    return false;
                }
                nodes.remove(connection, key);
                return true;
            default:
                throw new UnsupportedOperationException(operation.getType().name());
        }
    }
    
    @Override
    @Locked.Read
    public long getRegistryCenterTime(final String key) {
        return transactions.read(connection -> {
            try (
                    Statement statement = connection.createStatement();
                    ResultSet resultSet = statement.executeQuery("SELECT CURRENT_TIMESTAMP(3)")) {
                resultSet.next();
                return resultSet.getTimestamp(1).getTime();
            }
        });
    }
}
