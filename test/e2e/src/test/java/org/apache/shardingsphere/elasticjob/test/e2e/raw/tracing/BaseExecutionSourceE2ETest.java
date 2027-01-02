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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.tracing;

import com.zaxxer.hikari.HikariDataSource;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.lifecycle.internal.operate.JobOperateAPIImpl;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureJobImpl;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.TimeUnit;

abstract class BaseExecutionSourceE2ETest extends BaseE2ETest {
    
    private static HikariDataSource dataSource;
    
    BaseExecutionSourceE2ETest(final TestType type) {
        super(type, new E2EFixtureJobImpl());
    }
    
    @BeforeAll
    static void setUpDataSource() {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:h2:mem:execution_source;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false;MODE=MySQL");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
    }
    
    @AfterAll
    static void closeDataSource() {
        dataSource.close();
    }
    
    protected static JobConfiguration trace(final JobConfiguration jobConfig) {
        jobConfig.getExtraConfigurations().add(new TracingConfiguration<>("RDB", dataSource));
        return jobConfig;
    }
    
    // The trigger is ignored while the job is running, which it still is for a moment after its execution has been recorded.
    protected final void triggerByOperateAPI() {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !JobRegistry.getInstance().isJobRunning(getJobName()));
        new JobOperateAPIImpl(getRegistryCenter()).trigger(getJobName());
    }
    
    protected final void awaitExecutionSources(final List<String> expected) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> expected.equals(findExecutionSources()));
    }
    
    private List<String> findExecutionSources() throws SQLException {
        List<String> result = new LinkedList<>();
        try (
                Connection connection = dataSource.getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement(
                        "SELECT execution_source FROM JOB_EXECUTION_LOG WHERE job_name = ? AND is_success = 1 ORDER BY complete_time, start_time")) {
            preparedStatement.setString(1, getJobName());
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                while (resultSet.next()) {
                    result.add(resultSet.getString(1));
                }
            }
        }
        return result;
    }
}
