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

import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobConfigurationAPIImplDependsOnTest {
    
    private JobConfigurationAPIImpl jobConfigAPI;
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        jobConfigAPI = new JobConfigurationAPIImpl(regCenter);
    }
    
    @Test
    void assertUpdateJobConfigWithDependsOnAndDependencyMode() {
        JobConfigurationPOJO jobConfig = createJobConfiguration();
        jobConfig.setDependsOn(Collections.singletonList("upstream_job"));
        jobConfig.setDependencyMode("ITEM");
        jobConfigAPI.updateJobConfiguration(jobConfig);
        verify(regCenter).update(eq("/test_job/config"), argThat(yaml -> yaml.contains("dependsOn:") && yaml.contains("dependencyMode: ITEM\n")));
    }
    
    @Test
    void assertUpdateJobConfigWithoutDependsOnLeavesDependencyFieldsOut() {
        JobConfigurationPOJO jobConfig = createJobConfiguration();
        jobConfig.setDependsOn(Collections.emptyList());
        jobConfig.setDependencyMode("ITEM");
        jobConfigAPI.updateJobConfiguration(jobConfig);
        verify(regCenter).update(eq("/test_job/config"), argThat(yaml -> !yaml.contains("dependsOn") && !yaml.contains("dependencyMode")));
    }
    
    @Test
    void assertUpdateJobConfigRemovesUpstreamJobNoLongerDependedOnFromItsDownstreamJobs() {
        when(regCenter.isExisted(anyString())).thenReturn(false);
        when(regCenter.isExisted("/upstream_job/dependency/downstreams/test_job")).thenReturn(true);
        // The stored configuration is kept by the mock, so that the update is read back as the registry center does.
        AtomicReference<String> stored = new AtomicReference<>("jobName: test_job\nshardingTotalCount: 3\ndependsOn:\n- upstream_job\n");
        when(regCenter.getDirectly("/test_job/config")).thenAnswer(invocation -> stored.get());
        doAnswer(invocation -> {
            stored.set(invocation.getArgument(1));
            return null;
        }).when(regCenter).update(eq("/test_job/config"), anyString());
        jobConfigAPI.updateJobConfiguration(createJobConfiguration());
        verify(regCenter).remove("/upstream_job/dependency/downstreams/test_job");
    }
    
    @Test
    void assertUpdateJobConfigKeepsUpstreamJobsWhenUpdateIsDropped() {
        // The registry center drops an update made while it is disconnected, so the stored configuration still depends on the upstream job.
        lenient().when(regCenter.isExisted("/upstream_job/dependency/downstreams/test_job")).thenReturn(true);
        when(regCenter.getDirectly("/test_job/config")).thenReturn("jobName: test_job\nshardingTotalCount: 3\ndependsOn:\n- upstream_job\n");
        jobConfigAPI.updateJobConfiguration(createJobConfiguration());
        verify(regCenter).update(eq("/test_job/config"), anyString());
        verify(regCenter, never()).remove("/upstream_job/dependency/downstreams/test_job");
    }
    
    @Test
    void assertUpdateJobConfigReplacesStoredConfigurationWhichCannotBeParsed() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn("[unclosed");
        jobConfigAPI.updateJobConfiguration(createJobConfiguration());
        verify(regCenter).update(eq("/test_job/config"), anyString());
    }
    
    @Test
    void assertUpdateJobConfigWithSelfDependencyIsRejected() {
        JobConfigurationPOJO jobConfig = createJobConfiguration();
        jobConfig.setDependsOn(Collections.singletonList("test_job"));
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.updateJobConfiguration(jobConfig));
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertUpdateJobConfigWithCronAndDependsOnIsRejected() {
        JobConfigurationPOJO jobConfig = createJobConfiguration();
        jobConfig.setCron("0/1 * * * * ?");
        jobConfig.setDependsOn(Collections.singletonList("upstream_job"));
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.updateJobConfiguration(jobConfig));
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertUpdateJobConfigWithDependencyCycleIsRejected() {
        when(regCenter.isExisted("/upstream_job/config")).thenReturn(true);
        when(regCenter.getDirectly("/upstream_job/config")).thenReturn("jobName: upstream_job\nshardingTotalCount: 3\ndependsOn:\n- test_job\n");
        JobConfigurationPOJO jobConfig = createJobConfiguration();
        jobConfig.setDependsOn(Collections.singletonList("upstream_job"));
        assertThrows(JobConfigurationException.class, () -> jobConfigAPI.updateJobConfiguration(jobConfig));
    }
    
    private JobConfigurationPOJO createJobConfiguration() {
        JobConfigurationPOJO result = new JobConfigurationPOJO();
        result.setJobName("test_job");
        result.setShardingTotalCount(3);
        return result;
    }
}
