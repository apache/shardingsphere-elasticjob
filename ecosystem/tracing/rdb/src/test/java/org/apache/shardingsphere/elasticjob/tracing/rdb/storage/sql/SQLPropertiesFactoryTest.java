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

package org.apache.shardingsphere.elasticjob.tracing.rdb.storage.sql;

import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.impl.DB2TracingStorageDatabaseType;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.impl.OracleTracingStorageDatabaseType;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.impl.MySQLTracingStorageDatabaseType;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.impl.SQLServerTracingStorageDatabaseType;
import org.junit.jupiter.api.Test;

import java.util.Properties;
import java.util.regex.Pattern;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.endsWith;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SQLPropertiesFactoryTest {
    
    @Test
    void assertGetPropertiesForOracle() {
        Properties actual = SQLPropertiesFactory.getProperties(new OracleTracingStorageDatabaseType());
        assertThat(actual.getProperty("JOB_STATUS_TRACE_LOG.TABLE.CREATE"), containsString("original_task_id VARCHAR(255) NULL"));
    }
    
    @Test
    void assertGetPropertiesForSQLServerUpdatesByTypeOfId() {
        Properties actual = SQLPropertiesFactory.getProperties(new SQLServerTracingStorageDatabaseType());
        // The driver sends a String as nvarchar, which SQL Server would compare by converting every id of the table.
        // The type is longer than the column, so that a longer ID is not cut to one which matches a row.
        assertThat(actual.getProperty("JOB_EXECUTION_LOG.UPDATE"), endsWith("WHERE id = CAST(? AS VARCHAR(8000))"));
        assertThat(actual.getProperty("JOB_EXECUTION_LOG.UPDATE_FAILURE"), endsWith("WHERE id = CAST(? AS VARCHAR(8000))"));
    }
    
    @Test
    void assertGetPropertiesForMySQLStatusEventIdUniqueIndex() {
        Properties actual = SQLPropertiesFactory.getProperties(new MySQLTracingStorageDatabaseType());
        assertThat(actual.getProperty("JOB_STATUS_TRACE_LOG.TABLE.CREATE"), containsString("UNIQUE KEY `uq_job_status_trace_log_id` (`id`)"));
        assertThat(actual.getProperty("JOB_STATUS_TRACE_LOG.ID_UNIQUE_INDEX.CREATE"), is("ALTER TABLE JOB_STATUS_TRACE_LOG ADD CONSTRAINT JOB_STATUS_TRACE_LOG_ID_UNIQUE UNIQUE (id)"));
    }
    
    @Test
    void assertGetPropertiesForSQLServerUnicodeColumns() {
        Properties actual = SQLPropertiesFactory.getProperties(new SQLServerTracingStorageDatabaseType());
        String executionTable = actual.getProperty("JOB_EXECUTION_LOG.TABLE.CREATE");
        for (String each : new String[]{"job_name NVARCHAR(100)", "task_id NVARCHAR(255)", "hostname NVARCHAR(255)", "failure_cause NVARCHAR(4000)"}) {
            assertThat(executionTable, containsString(each));
        }
        String statusTraceTable = actual.getProperty("JOB_STATUS_TRACE_LOG.TABLE.CREATE");
        for (String each : new String[]{"job_name NVARCHAR(100)", "original_task_id NVARCHAR(255)", "task_id NVARCHAR(255)", "message NVARCHAR(4000)"}) {
            assertThat(statusTraceTable, containsString(each));
        }
    }
    
    @Test
    void assertGetPropertiesForDB2() {
        Properties actual = SQLPropertiesFactory.getProperties(new DB2TracingStorageDatabaseType());
        assertThat(actual.getProperty("TASK_ID_STATE_INDEX.INDEX.CREATE"), is("CREATE INDEX TASK_ID_STATE_INDEX ON JOB_STATUS_TRACE_LOG (task_id, state)"));
        // Db2 has no NULL column option: a column is nullable unless NOT NULL is specified
        Pattern explicitNull = Pattern.compile("(?<!NOT) NULL\\b");
        assertFalse(explicitNull.matcher(actual.getProperty("JOB_EXECUTION_LOG.TABLE.CREATE")).find());
        assertFalse(explicitNull.matcher(actual.getProperty("JOB_STATUS_TRACE_LOG.TABLE.CREATE")).find());
    }
}
