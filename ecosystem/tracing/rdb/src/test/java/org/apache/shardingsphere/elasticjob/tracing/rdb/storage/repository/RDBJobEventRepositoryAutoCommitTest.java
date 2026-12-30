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

package org.apache.shardingsphere.elasticjob.tracing.rdb.storage.repository;

import com.zaxxer.hikari.HikariDataSource;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent.ExecutionSource;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RDBJobEventRepositoryAutoCommitTest {
    
    private static final String URL = "jdbc:h2:mem:job_event_storage_without_auto_commit";
    
    @Test
    void assertEventsAreStoredWithAutoCommitDisabled() throws SQLException {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl(URL);
            dataSource.setUsername("sa");
            dataSource.setPassword("");
            dataSource.setAutoCommit(false);
            RDBJobEventRepository repository = RDBJobEventRepository.getInstance(dataSource);
            JobExecutionEvent startEvent = new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", ExecutionSource.NORMAL_TRIGGER, 0);
            assertTrue(repository.addJobExecutionEvent(startEvent));
            assertThat(count("SELECT COUNT(*) FROM JOB_EXECUTION_LOG WHERE complete_time IS NULL"), is(1));
            assertTrue(repository.addJobExecutionEvent(startEvent.executionSuccess()));
            assertThat(count("SELECT COUNT(*) FROM JOB_EXECUTION_LOG WHERE complete_time IS NOT NULL"), is(1));
            assertTrue(repository.addJobStatusTraceEvent(new JobStatusTraceEvent("test_job", "fake_task_id", "fake_slave_id", ExecutionType.READY, "0", State.TASK_RUNNING, "")));
            assertThat(count("SELECT COUNT(*) FROM JOB_STATUS_TRACE_LOG"), is(1));
        }
    }
    
    private int count(final String sql) throws SQLException {
        try (
                Connection connection = DriverManager.getConnection(URL, "sa", "");
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }
}
