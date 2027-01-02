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

package org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.impl;

import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.TracingStorageDatabaseType;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Tracing storage database type for PostgreSQL.
 */
public final class PostgreSQLTracingStorageDatabaseType implements TracingStorageDatabaseType {
    
    private static final String UNIQUE_VIOLATION_SQL_STATE = "23505";
    
    @Override
    public String getType() {
        return "PostgreSQL";
    }
    
    @Override
    public boolean isTextLengthInBytes(final Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery("SHOW server_encoding")) {
            return resultSet.next() && "SQL_ASCII".equals(resultSet.getString(1));
        }
    }
    
    @Override
    public boolean isNulCharacterSupported() {
        return false;
    }
    
    @Override
    public int getDuplicateRecordErrorCode() {
        return 0;
    }
    
    @Override
    public boolean isDuplicateRecord(final SQLException ex) {
        return UNIQUE_VIOLATION_SQL_STATE.equals(ex.getSQLState());
    }
}
