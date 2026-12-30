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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.dataflow.props.DataflowJobProperties;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.lifecycle.api.JobConfigurationAPI;
import org.apache.shardingsphere.elasticjob.lifecycle.fixture.LifecycleYamlConstants;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.script.props.ScriptJobProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobConfigurationAPIImplTest {
    
    private JobConfigurationAPI jobConfigAPI;
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        jobConfigAPI = new JobConfigurationAPIImpl(regCenter);
    }
    
    @Test
    void assertUpdateJobConfigurationWithSlashInNewJobName() {
        JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
        jobConfig.setJobName("test/job");
        jobConfig.setShardingTotalCount(3);
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.updateJobConfiguration(jobConfig));
        verify(regCenter, never()).update(anyString(), anyString());
    }
    
    @Test
    void assertGetJobConfigNull() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(null);
        JobConfigurationPOJO actual = jobConfigAPI.getJobConfiguration("test_job");
        assertNull(actual);
        verify(regCenter).getDirectly("/test_job/config");
    }
    
    @Test
    void assertGetDataflowJobConfig() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getDataflowJobYaml());
        JobConfigurationPOJO actual = jobConfigAPI.getJobConfiguration("test_job");
        assertJobConfig(actual);
        assertThat(actual.getProps().getProperty(DataflowJobProperties.STREAM_PROCESS_KEY), is("true"));
        verify(regCenter).getDirectly("/test_job/config");
    }
    
    @Test
    void assertGetScriptJobConfig() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getScriptJobYaml());
        JobConfigurationPOJO actual = jobConfigAPI.getJobConfiguration("test_job");
        assertJobConfig(actual);
        assertThat(actual.getProps().getProperty(ScriptJobProperties.SCRIPT_KEY), is("echo"));
        verify(regCenter).getDirectly("/test_job/config");
    }
    
    private void assertJobConfig(final JobConfigurationPOJO pojo) {
        assertThat(pojo.getJobName(), is("test_job"));
        assertThat(pojo.getShardingTotalCount(), is(3));
        assertThat(pojo.getCron(), is("0/1 * * * * ?"));
        assertNull(pojo.getShardingItemParameters());
        assertThat(pojo.getJobParameter(), is("param"));
        assertThat(pojo.isMonitorExecution(), is(true));
        assertThat(pojo.getMaxTimeDiffSeconds(), is(-1));
        assertFalse(pojo.isFailover());
        assertTrue(pojo.isMisfire());
        assertNull(pojo.getJobShardingStrategyType());
        assertThat(pojo.getReconcileIntervalMinutes(), is(10));
        assertThat(pojo.getDescription(), is(""));
    }
    
    @Test
    void assertUpdateJobConfig() {
        JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
        jobConfig.setJobName("test_job");
        jobConfig.setCron("0/1 * * * * ?");
        jobConfig.setShardingTotalCount(3);
        jobConfig.setJobParameter("param");
        jobConfig.setMonitorExecution(true);
        jobConfig.setFailover(false);
        jobConfig.setMisfire(true);
        jobConfig.setMaxTimeDiffSeconds(-1);
        jobConfig.setReconcileIntervalMinutes(10);
        jobConfig.setDescription("");
        jobConfig.getProps().setProperty(DataflowJobProperties.STREAM_PROCESS_KEY, "true");
        jobConfigAPI.updateJobConfiguration(jobConfig);
        verify(regCenter).update("/test_job/config", LifecycleYamlConstants.getDataflowJobYaml());
    }
    
    @Test
    void assertUpdateJobConfigIsRestoredWhenItFormsCycleWithJobSetUpAtSameTime() {
        String upstreamYaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("job_b", 1).dependsOn("test_job").build()));
        AtomicInteger upstreamReads = new AtomicInteger();
        // job_b is not stored when the update is validated, and is stored when the update is validated again, as if it were set up at the same time.
        when(regCenter.getDirectly(anyString())).thenAnswer(invocation -> {
            String path = invocation.getArgument(0);
            if ("/job_b/config".equals(path)) {
                return 1 == upstreamReads.incrementAndGet() ? null : upstreamYaml;
            }
            return "/test_job/config".equals(path) ? LifecycleYamlConstants.getDataflowJobYaml() : null;
        });
        // A dependent job has no schedule of its own, so the update has no cron.
        JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
        jobConfig.setJobName("test_job");
        jobConfig.setShardingTotalCount(1);
        jobConfig.setDependsOn(Collections.singletonList("job_b"));
        assertThrows(JobConfigurationException.class, () -> jobConfigAPI.updateJobConfiguration(jobConfig));
        // The configuration which was stored before is written back, as the update which formed the cycle is refused.
        verify(regCenter).update("/test_job/config", LifecycleYamlConstants.getDataflowJobYaml());
    }
    
    @Test
    void assertUpdateJobConfigDoesNotWriteDisabledShutdownAfterLastFire() {
        JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
        jobConfig.setJobName("test_job");
        jobConfig.setShardingTotalCount(3);
        jobConfig.setShutdownAfterLastFire(false);
        jobConfigAPI.updateJobConfiguration(jobConfig);
        ArgumentCaptor<String> actual = ArgumentCaptor.forClass(String.class);
        verify(regCenter).update(eq("/test_job/config"), actual.capture());
        assertThat(actual.getValue(), not(containsString("shutdownAfterLastFire")));
    }
    
    @Test
    void assertGetFixedRateJobConfig() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleFixedRateJobYaml("test_job", "desc"));
        JobConfigurationPOJO actual = jobConfigAPI.getJobConfiguration("test_job");
        assertNull(actual.getCron());
        assertThat(actual.getFixedRateMillis(), is(500L));
        assertThat(actual.getShardingTotalCount(), is(3));
        verify(regCenter).getDirectly("/test_job/config");
    }
    
    @Test
    void assertGetJobConfigWithoutFixedRate() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getDataflowJobYaml());
        assertNull(jobConfigAPI.getJobConfiguration("test_job").getFixedRateMillis());
    }
    
    @Test
    void assertUpdateJobConfigWithFixedRate() {
        JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
        jobConfig.setJobName("test_job");
        jobConfig.setFixedRateMillis(500L);
        jobConfig.setShardingTotalCount(3);
        jobConfig.setJobParameter("param");
        jobConfig.setMonitorExecution(true);
        jobConfig.setFailover(false);
        jobConfig.setMisfire(true);
        jobConfig.setMaxTimeDiffSeconds(-1);
        jobConfig.setReconcileIntervalMinutes(10);
        jobConfig.setDescription("");
        jobConfigAPI.updateJobConfiguration(jobConfig);
        verify(regCenter).update("/test_job/config", LifecycleYamlConstants.getFixedRateJobYaml());
    }
    
    @Test
    void assertUpdateJobConfigWithZeroFixedRate() {
        JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
        jobConfig.setJobName("test_job");
        jobConfig.setCron("0/1 * * * * ?");
        jobConfig.setFixedRateMillis(0L);
        jobConfig.setShardingTotalCount(3);
        jobConfig.setJobParameter("param");
        jobConfig.setMonitorExecution(true);
        jobConfig.setFailover(false);
        jobConfig.setMisfire(true);
        jobConfig.setMaxTimeDiffSeconds(-1);
        jobConfig.setReconcileIntervalMinutes(10);
        jobConfig.setDescription("");
        jobConfig.getProps().setProperty(DataflowJobProperties.STREAM_PROCESS_KEY, "true");
        jobConfigAPI.updateJobConfiguration(jobConfig);
        verify(regCenter).update("/test_job/config", LifecycleYamlConstants.getDataflowJobYaml());
    }
    
    @Test
    void assertUpdateJobConfigWithCronAndFixedRate() {
        JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
        jobConfig.setJobName("test_job");
        jobConfig.setCron("0/1 * * * * ?");
        jobConfig.setFixedRateMillis(500L);
        jobConfig.setShardingTotalCount(3);
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.updateJobConfiguration(jobConfig));
        verify(regCenter, never()).update(anyString(), anyString());
    }
    
    @Test
    void assertUpdateJobConfigWithNegativeFixedRate() {
        JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
        jobConfig.setJobName("test_job");
        jobConfig.setFixedRateMillis(-1L);
        jobConfig.setShardingTotalCount(3);
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.updateJobConfiguration(jobConfig));
        verify(regCenter, never()).update(anyString(), anyString());
    }
    
    @Test
    void assertUpdateJobConfigIfJobNameIsEmpty() {
        assertThrows(IllegalArgumentException.class, () -> {
            JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
            jobConfig.setJobName("");
            jobConfigAPI.updateJobConfiguration(jobConfig);
        });
    }
    
    @Test
    void assertUpdateJobConfigIfCronIsEmpty() {
        assertThrows(IllegalArgumentException.class, () -> {
            JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
            jobConfig.setJobName("test_job");
            jobConfig.setCron("");
            jobConfigAPI.updateJobConfiguration(jobConfig);
        });
    }
    
    @Test
    void assertUpdateJobConfigIfShardingTotalCountLessThanOne() {
        assertThrows(IllegalArgumentException.class, () -> {
            JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
            jobConfig.setJobName("test_job");
            jobConfig.setCron("0/1 * * * * ?");
            jobConfig.setShardingTotalCount(0);
            jobConfigAPI.updateJobConfiguration(jobConfig);
        });
    }
    
    @Test
    void assertUpdateJobConfigWithDuplicatedJobErrorHandlerTypes() {
        JobConfigurationPOJO jobConfig = new JobConfigurationPOJO();
        jobConfig.setJobName("test_job");
        jobConfig.setShardingTotalCount(1);
        jobConfig.setJobErrorHandlerType("LOG,log");
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.updateJobConfiguration(jobConfig));
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertRemoveJobConfiguration() {
        jobConfigAPI.removeJobConfiguration("test_job");
        verify(regCenter).remove("/test_job");
    }
    
    @Test
    void assertRemoveJobConfigurationWithoutJobName() {
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.removeJobConfiguration(""));
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.removeJobConfiguration(null));
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.removeJobConfiguration(" "));
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertRemoveJobConfigurationOfNodeInsideAnotherJob() {
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.removeJobConfiguration("test_job/sharding"));
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.removeJobConfiguration("/"));
        assertThrows(IllegalArgumentException.class, () -> jobConfigAPI.removeJobConfiguration("test_job/"));
        verify(regCenter, never()).remove(anyString());
    }
    
    // Earlier versions accepted such a name, so the data of such a job can still be removed.
    @Test
    void assertRemoveJobConfigurationStoredUnderNameWithSlash() {
        when(regCenter.getDirectly("/test_job/nested/config")).thenReturn(LifecycleYamlConstants.getDataflowJobYaml());
        jobConfigAPI.removeJobConfiguration("test_job/nested");
        verify(regCenter).remove("/test_job/nested");
    }
}
