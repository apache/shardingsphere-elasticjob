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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Statements for the persistent nodes of one namespace. The caller owns the transaction.
 */
@RequiredArgsConstructor
final class JdbcNodeStore {
    
    private static final String KEY = " WHERE namespace = ? AND path = ?";
    
    private static final String UPDATE = "UPDATE elasticjob_reg_node SET node_value = ?, version = version + 1";
    
    private static final String DELETE = "DELETE FROM elasticjob_reg_node";
    
    private final String namespace;
    
    String get(final Connection connection, final String key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT node_value FROM elasticjob_reg_node" + KEY)) {
            bindKey(statement, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getString(1) : null;
            }
        }
    }
    
    boolean exists(final Connection connection, final String key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM elasticjob_reg_node" + KEY)) {
            bindKey(statement, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }
    
    List<String> children(final Connection connection, final String key) throws SQLException {
        String prefix = key.endsWith("/") ? key : key + "/";
        Set<String> result = new TreeSet<>(Comparator.reverseOrder());
        try (PreparedStatement statement = connection.prepareStatement("SELECT path FROM elasticjob_reg_node WHERE namespace = ? AND path >= ? AND path < ?")) {
            bindKey(statement, prefix);
            // '0' immediately follows '/' in binary order. '%' and '_' in paths are ordinary characters.
            statement.setString(3, prefix.substring(0, prefix.length() - 1) + "0");
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String relative = resultSet.getString(1).substring(prefix.length());
                    int slash = relative.indexOf('/');
                    if (!relative.isEmpty() && 0 != slash) {
                        result.add(-1 == slash ? relative : relative.substring(0, slash));
                    }
                }
            }
        }
        return new ArrayList<>(result);
    }
    
    void insert(final Connection connection, final String key, final String value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO elasticjob_reg_node (namespace, path, node_value, version) VALUES (?, ?, ?, 0)")) {
            bindKey(statement, key);
            statement.setString(3, value);
            statement.executeUpdate();
        }
    }
    
    boolean insertIfAbsent(final Connection connection, final String key, final String value) throws SQLException {
        try {
            insert(connection, key, value);
            return true;
        } catch (final SQLException ex) {
            if ("23505".equals(ex.getSQLState())) {
                return false;
            }
            throw ex;
        }
    }
    
    int update(final Connection connection, final String key, final String value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(UPDATE + KEY)) {
            statement.setString(1, value);
            statement.setString(2, namespace);
            statement.setString(3, key);
            return statement.executeUpdate();
        }
    }
    
    boolean lock(final Connection connection, final String key) throws SQLException {
        // Hold the checked row until commit, including after the statement is closed.
        try (PreparedStatement statement = connection.prepareStatement("UPDATE elasticjob_reg_node SET lock_seq = lock_seq + 1" + KEY)) {
            bindKey(statement, key);
            return 1 == statement.executeUpdate();
        }
    }
    
    boolean replace(final Connection connection, final String key, final String expectedValue, final String value) throws SQLException {
        long version;
        try (PreparedStatement statement = connection.prepareStatement("SELECT version, node_value FROM elasticjob_reg_node" + KEY)) {
            bindKey(statement, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next() || !expectedValue.equals(resultSet.getString(2))) {
                    return false;
                }
                version = resultSet.getLong(1);
            }
        }
        // Recheck the value as well, since deleting and recreating a node can reuse its version.
        String sql = null == value ? DELETE : UPDATE;
        try (PreparedStatement statement = connection.prepareStatement(sql + KEY + " AND version = ? AND node_value = ?")) {
            int index = 1;
            if (null != value) {
                statement.setString(index++, value);
            }
            statement.setString(index++, namespace);
            statement.setString(index++, key);
            statement.setLong(index++, version);
            statement.setString(index, expectedValue);
            return 1 == statement.executeUpdate();
        }
    }
    
    int delete(final Connection connection, final String key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DELETE + KEY)) {
            bindKey(statement, key);
            return statement.executeUpdate();
        }
    }
    
    int remove(final Connection connection, final String key) throws SQLException {
        if (key.isEmpty() || "/".equals(key)) {
            try (PreparedStatement statement = connection.prepareStatement(DELETE + " WHERE namespace = ?")) {
                statement.setString(1, namespace);
                return statement.executeUpdate();
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(DELETE + " WHERE namespace = ? AND (path = ? OR (path >= ? AND path < ?))")) {
            bindKey(statement, key);
            String parent = key.endsWith("/") ? key.substring(0, key.length() - 1) : key;
            statement.setString(3, parent + "/");
            statement.setString(4, parent + "0");
            return statement.executeUpdate();
        }
    }
    
    private void bindKey(final PreparedStatement statement, final String key) throws SQLException {
        statement.setString(1, namespace);
        statement.setString(2, key);
    }
}
