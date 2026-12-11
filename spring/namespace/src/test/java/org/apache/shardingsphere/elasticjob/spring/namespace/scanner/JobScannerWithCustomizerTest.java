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

package org.apache.shardingsphere.elasticjob.spring.namespace.scanner;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.spring.namespace.EmbedTestingServerInitializer;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

/**
 * Verifies that a {@code JobConfigurationCustomizer} bean declared in the Spring Namespace is applied to the jobs registered by {@code <elasticjob:job-scanner>}.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(initializers = EmbedTestingServerInitializer.class, locations = "classpath:META-INF/scanner/jobScannerWithCustomizerContext.xml")
class JobScannerWithCustomizerTest {
    
    private static final String JOB_NAME = "simpleJob";
    
    @Autowired
    private ApplicationContext applicationContext;
    
    @Autowired
    private DataSource tracingDataSource;
    
    @AfterAll
    static void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
    }
    
    @Test
    void assertScannedJobHasTracingConfigurationOfCustomizer() {
        ScheduleJobBootstrap jobBootstrap = applicationContext.getBean(JOB_NAME, ScheduleJobBootstrap.class);
        JobConfiguration jobConfig = ((JobScheduler) ReflectionUtils.getFieldValue(jobBootstrap, "jobScheduler")).getJobConfig();
        assertThat(jobConfig.getExtraConfigurations().stream().filter(TracingConfiguration.class::isInstance).count(), is(1L));
    }
    
    @Test
    void assertScannedJobWritesTracingRecords() {
        Awaitility.await().atMost(Duration.ofSeconds(30L)).ignoreExceptions().until(() -> countExecutionLogs() > 0);
    }
    
    private int countExecutionLogs() throws SQLException {
        try (
                Connection connection = tracingDataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM JOB_EXECUTION_LOG WHERE job_name = ?")) {
            statement.setString(1, JOB_NAME);
            try (ResultSet resultSet = statement.executeQuery()) {
                resultSet.next();
                return resultSet.getInt(1);
            }
        }
    }
}
