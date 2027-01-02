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

import java.sql.SQLException;

/**
 * Tracing storage database type for SQLServer.
 */
public final class SQLServerTracingStorageDatabaseType implements TracingStorageDatabaseType {
    
    private static final int DUPLICATE_UNIQUE_INDEX_KEY_ERROR_CODE = 2601;
    
    @Override
    public String getType() {
        return "SQLServer";
    }
    
    @Override
    public String getDatabaseProductName() {
        return "Microsoft SQL Server";
    }
    
    @Override
    public boolean isTextLengthInBytes() {
        return true;
    }
    
    @Override
    public boolean isNationalCharacterStringRequired() {
        return true;
    }
    
    @Override
    public int getDuplicateRecordErrorCode() {
        return 2627;
    }
    
    @Override
    public boolean isDuplicateRecord(final SQLException ex) {
        return getDuplicateRecordErrorCode() == ex.getErrorCode() || DUPLICATE_UNIQUE_INDEX_KEY_ERROR_CODE == ex.getErrorCode();
    }
}
