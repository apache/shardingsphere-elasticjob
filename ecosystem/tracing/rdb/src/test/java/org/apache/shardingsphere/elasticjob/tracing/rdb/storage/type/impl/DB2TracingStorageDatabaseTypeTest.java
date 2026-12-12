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

class DB2TracingStorageDatabaseTypeTest {
    
    private final TracingStorageDatabaseType databaseType = TypedSPILoader.getService(TracingStorageDatabaseType.class, "DB2");
    
    @Test
    void assertIsDuplicateRecordWithDuplicateKey() {
        assertTrue(databaseType.isDuplicateRecord(new SQLException("DB2 SQL Error: SQLCODE=-803, SQLSTATE=23505", "23505", -803)));
    }
    
    @Test
    void assertIsDuplicateRecordWithValueTooLong() {
        assertFalse(databaseType.isDuplicateRecord(new SQLException("DB2 SQL Error: SQLCODE=-302, SQLSTATE=22001", "22001", -302)));
    }
    
    @Test
    void assertMatchesDB2ForZOS() {
        assertTrue(databaseType.matches("DB2"));
    }
    
    @Test
    void assertMatchesDB2ForLinuxUnixAndWindows() {
        assertTrue(databaseType.matches("DB2/LINUXX8664"));
        assertTrue(databaseType.matches("DB2/NT64"));
    }
    
    @Test
    void assertMatchesIgnoreCase() {
        assertTrue(databaseType.matches("Db2/LINUXX8664"));
    }
    
    @Test
    void assertNotMatchesOtherDatabase() {
        assertFalse(databaseType.matches("Oracle"));
        assertFalse(databaseType.matches("MySQL"));
        assertFalse(databaseType.matches(null));
    }
}
