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

package org.apache.shardingsphere.elasticjob.lifecycle.internal.settings;

import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobConfigurationAPIImplExecutionTimeoutMillisTest {
    
    private JobConfigurationAPIImpl jobConfigAPI;
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        jobConfigAPI = new JobConfigurationAPIImpl(regCenter);
    }
    
    @Test
    void assertGetJobConfigWithExecutionTimeoutMillis() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn("jobName: test_job\nshardingTotalCount: 3\nexecutionTimeoutMillis: 5000\n");
        assertThat(jobConfigAPI.getJobConfiguration("test_job").getExecutionTimeoutMillis(), is(5000L));
    }
    
    @Test
    void assertGetJobConfigWithoutExecutionTimeoutMillis() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn("jobName: test_job\nshardingTotalCount: 3\n");
        assertNull(jobConfigAPI.getJobConfiguration("test_job").getExecutionTimeoutMillis());
    }
    
    @Test
    void assertUpdateJobConfigWithExecutionTimeoutMillis() {
        JobConfigurationPOJO jobConfig = createJobConfiguration();
        jobConfig.setExecutionTimeoutMillis(5000L);
        jobConfigAPI.updateJobConfiguration(jobConfig);
        verify(regCenter).update(eq("/test_job/config"), argThat(yaml -> yaml.contains("executionTimeoutMillis: 5000\n")));
    }
    
    @Test
    void assertUpdateJobConfigWithoutExecutionTimeoutMillis() {
        jobConfigAPI.updateJobConfiguration(createJobConfiguration());
        verify(regCenter).update(eq("/test_job/config"), argThat(yaml -> !yaml.contains("executionTimeoutMillis")));
    }
    
    @Test
    void assertUpdateJobConfigWithZeroExecutionTimeoutMillis() {
        JobConfigurationPOJO jobConfig = createJobConfiguration();
        jobConfig.setExecutionTimeoutMillis(0L);
        jobConfigAPI.updateJobConfiguration(jobConfig);
        verify(regCenter).update(eq("/test_job/config"), argThat(yaml -> !yaml.contains("executionTimeoutMillis")));
    }
    
    @Test
    void assertUpdateJobConfigWithNegativeExecutionTimeoutMillis() {
        JobConfigurationPOJO jobConfig = createJobConfiguration();
        jobConfig.setExecutionTimeoutMillis(-1L);
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.updateJobConfiguration(jobConfig));
        verifyNoInteractions(regCenter);
    }
    
    private JobConfigurationPOJO createJobConfiguration() {
        JobConfigurationPOJO result = new JobConfigurationPOJO();
        result.setJobName("test_job");
        result.setShardingTotalCount(3);
        return result;
    }
}
