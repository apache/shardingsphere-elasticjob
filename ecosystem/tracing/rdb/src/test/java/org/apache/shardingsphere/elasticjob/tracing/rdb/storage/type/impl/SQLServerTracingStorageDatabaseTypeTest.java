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
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SQLServerTracingStorageDatabaseTypeTest {
    
    private final TracingStorageDatabaseType databaseType = TypedSPILoader.getService(TracingStorageDatabaseType.class, "SQLServer");
    
    @Test
    void assertIsDuplicateRecordWithDuplicatePrimaryKey() {
        assertTrue(databaseType.isDuplicateRecord(new SQLException("Violation of PRIMARY KEY constraint. Cannot insert duplicate key in object 'dbo.JOB_EXECUTION_LOG'.", "23000", 2627)));
    }
    
    @Test
    void assertIsDuplicateRecordWithDuplicateUniqueIndexKey() {
        assertTrue(databaseType.isDuplicateRecord(new SQLException("Cannot insert duplicate key row in object 'dbo.JOB_EXECUTION_LOG' with unique index 'foo_index'.", "23000", 2601)));
    }
    
    @Test
    void assertIsDuplicateRecordWithValueTooLong() {
        assertFalse(databaseType.isDuplicateRecord(new SQLException("String or binary data would be truncated.", "22001", 8152)));
    }
}
