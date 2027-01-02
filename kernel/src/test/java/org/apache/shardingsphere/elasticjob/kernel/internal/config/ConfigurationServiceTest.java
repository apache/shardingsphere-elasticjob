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

package org.apache.shardingsphere.elasticjob.kernel.internal.config;

import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionEnvironmentException;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.fixture.YamlConstants;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ConfigurationServiceTest {
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    private final ConfigurationService configService = new ConfigurationService(mock(CoordinatorRegistryCenter.class), "test_job");
    
    @BeforeEach
    void setUp() {
        ReflectionUtils.setFieldValue(configService, "jobNodeStorage", jobNodeStorage);
    }
    
    @Test
    void assertLoadDirectly() {
        when(jobNodeStorage.getJobNodeDataDirectly(ConfigurationNode.ROOT)).thenReturn(YamlConstants.getJobYaml());
        JobConfiguration actual = configService.load(false);
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getCron(), is("0/1 * * * * ?"));
        assertThat(actual.getShardingTotalCount(), is(3));
    }
    
    @Test
    void assertLoadFromCache() {
        when(jobNodeStorage.getJobNodeData(ConfigurationNode.ROOT)).thenReturn(YamlConstants.getJobYaml());
        JobConfiguration actual = configService.load(true);
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getCron(), is("0/1 * * * * ?"));
        assertThat(actual.getShardingTotalCount(), is(3));
    }
    
    @Test
    void assertLoadFromCacheButNull() {
        when(jobNodeStorage.getJobNodeData(ConfigurationNode.ROOT)).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly(ConfigurationNode.ROOT)).thenReturn(YamlConstants.getJobYaml());
        JobConfiguration actual = configService.load(true);
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getCron(), is("0/1 * * * * ?"));
        assertThat(actual.getShardingTotalCount(), is(3));
    }
    
    @Test
    void assertSetUpJobConfigurationWithUnknownShardingStrategyType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").jobShardingStrategyType("ROUND_ROBINN").overwrite(true).build();
        assertThrows(RuntimeException.class, () -> configService.setUpJobConfiguration(ElasticJob.class.getName(), jobConfig));
        verify(jobNodeStorage, never()).replaceJobNode(anyString(), any());
        verify(jobNodeStorage, never()).replaceJobRootNode(anyString());
    }
    
    @Test
    void assertSetUpJobConfigurationJobConfigurationForJobConflict() {
        assertThrows(JobConfigurationException.class, () -> {
            when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
            when(jobNodeStorage.getJobRootNodeData()).thenReturn("org.apache.shardingsphere.elasticjob.kernel.api.script.api.ScriptJob");
            try {
                configService.setUpJobConfiguration(null, JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
            } finally {
                verify(jobNodeStorage).isJobRootNodeExisted();
                verify(jobNodeStorage).getJobRootNodeData();
            }
        });
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"com.example.UpgradeDemo$$Lambda$", "com.example.UpgradeDemo$$Lambda/0x00007f28230abcc0"})
    void assertSetUpJobConfigurationWithLambdaJobClassNameOfEarlierVersion(final String storedJobClassName) {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        when(jobNodeStorage.getJobRootNodeData()).thenReturn(storedJobClassName);
        when(jobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT)).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly(ConfigurationNode.ROOT)).thenReturn(YamlConstants.getJobYaml());
        JobConfiguration actual = configService.setUpJobConfiguration(
                "com.example.UpgradeDemo$$Lambda", JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        assertThat(actual.getJobName(), is("test_job"));
        verify(jobNodeStorage, never()).replaceJobRootNode(anyString());
    }
    
    @Test
    void assertSetUpJobConfigurationJobConflictWithLambdaJobClassNameOfAnotherClass() {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        when(jobNodeStorage.getJobRootNodeData()).thenReturn("com.example.OtherDemo$$Lambda$");
        assertThrows(JobConfigurationException.class,
                () -> configService.setUpJobConfiguration("com.example.UpgradeDemo$$Lambda", JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build()));
    }
    
    @Test
    void assertSetUpJobConfigurationJobConflictWithJobClassNameWhichStartsWithLambdaJobClassName() {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        when(jobNodeStorage.getJobRootNodeData()).thenReturn("com.example.UpgradeDemo$$LambdaOther");
        assertThrows(JobConfigurationException.class,
                () -> configService.setUpJobConfiguration("com.example.UpgradeDemo$$Lambda", JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build()));
    }
    
    @Test
    void assertSetUpJobConfigurationWithDuplicatedJobErrorHandlerTypes() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").overwrite(true).jobErrorHandlerType("LOG,LOG").build();
        assertThrows(IllegalArgumentException.class, () -> configService.setUpJobConfiguration(ElasticJob.class.getName(), jobConfig));
        verify(jobNodeStorage, never()).replaceJobNode(anyString(), any());
        verify(jobNodeStorage, never()).replaceJobRootNode(anyString());
    }
    
    @Test
    void assertSetUpJobConfigurationNewJobConfiguration() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build();
        assertThat(configService.setUpJobConfiguration(ElasticJob.class.getName(), jobConfig), is(jobConfig));
        verify(jobNodeStorage).replaceJobNode("config", YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
    }
    
    @Test
    void assertSetUpJobConfigurationExistedJobConfigurationAndOverwrite() {
        when(jobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT)).thenReturn(true);
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").overwrite(true).build();
        assertThat(configService.setUpJobConfiguration(ElasticJob.class.getName(), jobConfig), is(jobConfig));
        verify(jobNodeStorage).replaceJobNode("config", YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
        verify(jobNodeStorage).replaceJobRootNode(ElasticJob.class.getName());
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"com.example.UpgradeDemo$$Lambda$", "com.example.UpgradeDemo$$Lambda/0x00007f28230abcc0"})
    void assertSetUpJobConfigurationOverwriteKeepsLambdaJobClassNameOfEarlierVersion(final String storedJobClassName) {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        when(jobNodeStorage.getJobRootNodeData()).thenReturn(storedJobClassName);
        when(jobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT)).thenReturn(true);
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").overwrite(true).build();
        assertThat(configService.setUpJobConfiguration("com.example.UpgradeDemo$$Lambda", jobConfig), is(jobConfig));
        verify(jobNodeStorage).replaceJobNode(ConfigurationNode.ROOT, YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
        verify(jobNodeStorage, never()).replaceJobRootNode(anyString());
    }
    
    @Test
    void assertSetUpJobConfigurationExistedJobConfigurationAndNotOverwrite() {
        when(jobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT)).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly(ConfigurationNode.ROOT)).thenReturn(
                YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build())));
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").overwrite(false).build();
        JobConfiguration actual = configService.setUpJobConfiguration(ElasticJob.class.getName(), jobConfig);
        assertThat(actual, not(jobConfig));
        verify(jobNodeStorage).replaceJobRootNode(ElasticJob.class.getName());
    }
    
    @Test
    void assertSetUpJobConfigurationKeepsExistedJobRootNode() {
        when(jobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT)).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly(ConfigurationNode.ROOT)).thenReturn(YamlConstants.getJobYaml());
        when(jobNodeStorage.getJobRootNodeData()).thenReturn(ElasticJob.class.getName());
        configService.setUpJobConfiguration(ElasticJob.class.getName(), JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        verify(jobNodeStorage, never()).replaceJobRootNode(anyString());
    }
    
    @Test
    void assertIsMaxTimeDiffSecondsTolerableWithDefaultValue() throws JobExecutionEnvironmentException {
        when(jobNodeStorage.getJobNodeData(ConfigurationNode.ROOT)).thenReturn(YamlConstants.getJobYaml(-1));
        configService.checkMaxTimeDiffSecondsTolerable();
    }
    
    @Test
    void assertIsMaxTimeDiffSecondsTolerable() throws JobExecutionEnvironmentException {
        when(jobNodeStorage.getJobNodeData(ConfigurationNode.ROOT)).thenReturn(YamlConstants.getJobYaml());
        when(jobNodeStorage.getRegistryCenterTime()).thenReturn(System.currentTimeMillis());
        configService.checkMaxTimeDiffSecondsTolerable();
        verify(jobNodeStorage).getRegistryCenterTime();
    }
    
    @Test
    void assertIsNotMaxTimeDiffSecondsTolerable() {
        assertThrows(JobExecutionEnvironmentException.class, () -> {
            when(jobNodeStorage.getJobNodeData(ConfigurationNode.ROOT)).thenReturn(YamlConstants.getJobYaml());
            when(jobNodeStorage.getRegistryCenterTime()).thenReturn(0L);
            try {
                configService.checkMaxTimeDiffSecondsTolerable();
            } finally {
                verify(jobNodeStorage).getRegistryCenterTime();
            }
        });
    }
    
    @Test
    void assertSetUpJobConfigurationWithSlashInNewJobName() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test/job", 3).cron("0/1 * * * * ?").build();
        assertThrows(IllegalArgumentException.class, () -> configService.setUpJobConfiguration(ElasticJob.class.getName(), jobConfig));
        verify(jobNodeStorage, never()).replaceJobNode(anyString(), any());
        verify(jobNodeStorage, never()).replaceJobRootNode(anyString());
    }
    
    @Test
    void assertCheckNamesWithSlashOfJobsWhichAreNotStored() {
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class);
        assertThrows(IllegalArgumentException.class, () -> ConfigurationService.checkNamesWithSlash(regCenter, JobConfiguration.newBuilder("test/job", 3).build()));
        assertThrows(IllegalArgumentException.class, () -> ConfigurationService.checkNamesWithSlash(regCenter, JobConfiguration.newBuilder("test_job", 3).dependsOn("upstream/job").build()));
    }
    
    // Earlier versions accepted such a name, so a job which is stored under it keeps working.
    @Test
    void assertCheckNamesWithSlashOfStoredJobs() {
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class);
        when(regCenter.isExisted("/test/job/config")).thenReturn(true);
        when(regCenter.isExisted("/upstream/job/config")).thenReturn(true);
        ConfigurationService.checkNamesWithSlash(regCenter, JobConfiguration.newBuilder("test/job", 3).dependsOn("upstream/job").build());
    }
    
    @Test
    void assertSetUpJobConfigurationWithMalformedShardingItemParameters() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").shardingItemParameters("0=region=east").overwrite(true).build();
        assertThrows(JobConfigurationException.class, () -> configService.setUpJobConfiguration(ElasticJob.class.getName(), jobConfig));
        verify(jobNodeStorage, never()).replaceJobNode(anyString(), any());
        verify(jobNodeStorage, never()).replaceJobRootNode(anyString());
    }
}
