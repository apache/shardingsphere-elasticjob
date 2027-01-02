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

import com.google.common.base.Splitter;
import com.google.common.io.Resources;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Iterator;

/**
 * Initializes the registry tables once, even when several instances start together.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class JdbcSchema {
    
    static void initialize(final Connection connection, final boolean autoCreateTables) throws SQLException, IOException {
        try (Statement statement = connection.createStatement()) {
            checkKeyOrdering(statement);
            checkEmptyValues(statement);
            if (autoCreateTables) {
                createTables(statement);
            }
            if (!hasVersion(statement)) {
                throw new SQLException("Missing JDBC registry schema version.");
            }
        }
    }
    
    private static void checkKeyOrdering(final Statement statement) throws SQLException {
        // Namespace equality and the range from 'path/' to 'path0' both require binary ordering.
        String sql = "SELECT SETTING_NAME FROM INFORMATION_SCHEMA.SETTINGS WHERE (SETTING_NAME = 'COLLATION' AND SETTING_VALUE <> 'OFF')"
                + " OR (SETTING_NAME = 'IGNORECASE' AND SETTING_VALUE = '1')";
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            if (resultSet.next()) {
                throw new SQLException("JDBC registry keys require binary ordering. Check H2 setting " + resultSet.getString(1));
            }
        }
    }
    
    private static void checkEmptyValues(final Statement statement) throws SQLException {
        // H2 in Oracle mode converts the empty values used by the kernel to NULL.
        try (ResultSet resultSet = statement.executeQuery("SELECT '' IS NULL")) {
            resultSet.next();
            if (resultSet.getBoolean(1)) {
                throw new SQLException("JDBC registry values require empty strings. H2 Oracle mode is unsupported.");
            }
        }
    }
    
    private static void createTables(final Statement statement) throws SQLException, IOException {
        String script = Resources.toString(Resources.getResource(JdbcSchema.class, "h2.sql"), StandardCharsets.UTF_8);
        Iterator<String> statements = Splitter.onPattern(";\\s*(?:\\n|$)").trimResults().omitEmptyStrings().split(script).iterator();
        // Check the version before touching the other tables. Publish it only after all the DDL has succeeded.
        statement.execute(statements.next());
        boolean initialized = hasVersion(statement);
        while (statements.hasNext()) {
            statement.execute(statements.next());
        }
        if (initialized) {
            return;
        }
        try {
            statement.executeUpdate("INSERT INTO elasticjob_reg_schema (id, version) VALUES (1, 1)");
        } catch (final SQLException ex) {
            if (!"23505".equals(ex.getSQLState())) {
                throw ex;
            }
            // Another initializer inserted the singleton first. The caller verifies its version.
        }
    }
    
    private static boolean hasVersion(final Statement statement) throws SQLException {
        try (ResultSet resultSet = statement.executeQuery("SELECT version FROM elasticjob_reg_schema")) {
            if (!resultSet.next()) {
                return false;
            }
            if (1 != resultSet.getInt(1) || resultSet.next()) {
                throw new SQLException("Unsupported JDBC registry schema version.");
            }
            return true;
        }
    }
}
