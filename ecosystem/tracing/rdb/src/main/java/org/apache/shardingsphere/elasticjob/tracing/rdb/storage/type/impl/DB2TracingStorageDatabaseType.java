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

/**
 * Tracing storage database type for DB2.
 */
public final class DB2TracingStorageDatabaseType implements TracingStorageDatabaseType {
    
    @Override
    public String getType() {
        return "DB2";
    }
    
    @Override
    public boolean matches(final String databaseProductName) {
        // The product name of Db2 on Linux, UNIX and Windows is `DB2/` followed by the platform, such as `DB2/LINUXX8664`
        return null != databaseProductName && databaseProductName.regionMatches(true, 0, getDatabaseProductName(), 0, getDatabaseProductName().length());
    }
    
    @Override
    public boolean isTextLengthInBytes() {
        return true;
    }
    
    @Override
    public int getDuplicateRecordErrorCode() {
        return -803;
    }
}
