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

package org.apache.shardingsphere.elasticjob.kernel.internal.guarantee;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GuaranteeServiceTest {
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private ConfigurationService configService;
    
    @Mock
    private AbstractDistributeOnceElasticJobListener listener;
    
    @Mock
    private ShardingContexts shardingContexts;
    
    private final GuaranteeService guaranteeService = new GuaranteeService(null, "test_job");
    
    @BeforeEach
    void setUp() {
        ReflectionUtils.setFieldValue(guaranteeService, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(guaranteeService, "configService", configService);
    }
    
    @Test
    void assertIsJobRootNodeExisted() {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        assertTrue(guaranteeService.isJobRootNodeExisted());
    }
    
    @Test
    void assertIsGuaranteeRootNodeExisted() {
        when(jobNodeStorage.isJobNodeExisted("guarantee")).thenReturn(true);
        assertTrue(guaranteeService.isGuaranteeRootNodeExisted());
    }
    
    @Test
    void assertRegisterStart() {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        String registrationId = guaranteeService.registerStart(Arrays.asList(0, 1));
        verify(jobNodeStorage).fillJobNode("guarantee/started/0", registrationId);
        verify(jobNodeStorage).fillJobNode("guarantee/started/1", registrationId);
    }
    
    @Test
    void assertRegisterStartWhenJobIsRemoved() {
        guaranteeService.registerStart(Arrays.asList(0, 1));
        verify(jobNodeStorage, never()).fillJobNode(anyString(), any());
    }
    
    @Test
    void assertIsNotRegisterStartSuccess() {
        assertFalse(guaranteeService.isRegisterStartSuccess(Arrays.asList(0, 1)));
    }
    
    @Test
    void assertIsRegisterStartSuccess() {
        when(jobNodeStorage.isJobNodeExisted("guarantee/started/0")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("guarantee/started/1")).thenReturn(true);
        assertTrue(guaranteeService.isRegisterStartSuccess(Arrays.asList(0, 1)));
    }
    
    @Test
    void assertIsNotAllStartedWhenNoItemIsStarted() {
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/started")).thenReturn(Collections.emptyList());
        assertFalse(guaranteeService.isAllStarted());
    }
    
    @Test
    void assertIsNotAllStarted() {
        when(configService.load(false)).thenReturn(
                JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").setProperty("streaming.process", Boolean.TRUE.toString()).build());
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/started")).thenReturn(Arrays.asList("0", "1"));
        assertFalse(guaranteeService.isAllStarted());
    }
    
    @Test
    void assertIsAllStarted() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/started")).thenReturn(Arrays.asList("0", "1", "2"));
        assertTrue(guaranteeService.isAllStarted());
    }
    
    @Test
    void assertGetStartedCount() {
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/started")).thenReturn(Arrays.asList("0", "1"));
        assertThat(guaranteeService.getStartedCount(), is(2));
    }
    
    @Test
    void assertIsStartedRegistrationCleared() {
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/started-cleared")).thenReturn("foo_id,bar_id");
        assertTrue(guaranteeService.isStartedRegistrationCleared("bar_id"));
        assertFalse(guaranteeService.isStartedRegistrationCleared("baz_id"));
    }
    
    @Test
    void assertIsNotStartedRegistrationClearedWhenNothingIsRecorded() {
        assertFalse(guaranteeService.isStartedRegistrationCleared("foo_id"));
    }
    
    @Test
    void assertClearAllStartedInfo() {
        guaranteeService.clearAllStartedInfo();
        verify(jobNodeStorage).removeJobNode("guarantee/started");
    }
    
    @Test
    void assertRegisterComplete() {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        String registrationId = guaranteeService.registerComplete(Arrays.asList(0, 1));
        verify(jobNodeStorage).fillJobNode("guarantee/completed/0", registrationId);
        verify(jobNodeStorage).fillJobNode("guarantee/completed/1", registrationId);
    }
    
    @Test
    void assertRegisterCompleteWhenJobIsRemoved() {
        guaranteeService.registerComplete(Arrays.asList(0, 1));
        verify(jobNodeStorage, never()).fillJobNode(anyString(), any());
    }
    
    @Test
    void assertIsNotRegisterCompleteSuccess() {
        assertFalse(guaranteeService.isRegisterCompleteSuccess(Arrays.asList(0, 1)));
    }
    
    @Test
    void assertIsRegisterCompleteSuccess() {
        when(jobNodeStorage.isJobNodeExisted("guarantee/completed/0")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("guarantee/completed/1")).thenReturn(true);
        assertTrue(guaranteeService.isRegisterCompleteSuccess(Arrays.asList(0, 1)));
    }
    
    @Test
    void assertIsNotAllCompletedWhenNoItemIsCompleted() {
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/completed")).thenReturn(Collections.emptyList());
        assertFalse(guaranteeService.isAllCompleted());
    }
    
    @Test
    void assertIsNotAllCompleted() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/completed")).thenReturn(Arrays.asList("0", "1"));
        assertFalse(guaranteeService.isAllCompleted());
    }
    
    @Test
    void assertIsAllCompleted() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/completed")).thenReturn(Arrays.asList("0", "1", "2"));
        assertTrue(guaranteeService.isAllCompleted());
    }
    
    @Test
    void assertGetCompletedCount() {
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/completed")).thenReturn(Arrays.asList("0", "1"));
        assertThat(guaranteeService.getCompletedCount(), is(2));
    }
    
    @Test
    void assertIsCompletedRegistrationCleared() {
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/completed-cleared")).thenReturn("foo_id,bar_id");
        assertTrue(guaranteeService.isCompletedRegistrationCleared("bar_id"));
        assertFalse(guaranteeService.isCompletedRegistrationCleared("baz_id"));
    }
    
    @Test
    void assertIsNotCompletedRegistrationClearedWhenNothingIsRecorded() {
        assertFalse(guaranteeService.isCompletedRegistrationCleared("foo_id"));
    }
    
    @Test
    void assertClearAllCompletedInfo() {
        guaranteeService.clearAllCompletedInfo();
        verify(jobNodeStorage).removeJobNode("guarantee/completed");
    }
    
    @Test
    void assertExecuteInLeaderForLastCompleted() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/completed")).thenReturn(Arrays.asList("0", "1", "2"));
        guaranteeService.new LeaderExecutionCallbackForLastCompleted(listener, shardingContexts).execute();
        verify(listener).doAfterJobExecutedAtLastCompleted(shardingContexts);
    }
    
    @Test
    void assertRecordRegistrationsClearedByLastCompleted() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/completed")).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/completed/0")).thenReturn("foo_id");
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/completed/1")).thenReturn("foo_id");
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/completed/2")).thenReturn("bar_id");
        guaranteeService.new LeaderExecutionCallbackForLastCompleted(listener, shardingContexts).execute();
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).fillJobNode("guarantee/completed-cleared", "foo_id,bar_id");
        inOrder.verify(jobNodeStorage).removeJobNode("guarantee/completed");
    }
    
    @Test
    void assertKeepRecordWhenPartOfRegistrationsIsAlreadyClearedByAnotherLastCompleted() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/completed")).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/completed/0")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/completed/1")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/completed/2")).thenReturn("bar_id");
        guaranteeService.new LeaderExecutionCallbackForLastCompleted(listener, shardingContexts).execute();
        verify(jobNodeStorage, never()).fillJobNode(anyString(), any());
    }
    
    @Test
    void assertExecuteInLeaderForNotLastCompleted() {
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/completed")).thenReturn(Collections.emptyList());
        guaranteeService.new LeaderExecutionCallbackForLastCompleted(listener, shardingContexts).execute();
        verify(listener, never()).doAfterJobExecutedAtLastCompleted(shardingContexts);
    }
    
    @Test
    void assertExecuteInLeaderForLastStarted() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/started")).thenReturn(Arrays.asList("0", "1", "2"));
        guaranteeService.new LeaderExecutionCallbackForLastStarted(listener, shardingContexts).execute();
        verify(listener).doBeforeJobExecutedAtLastStarted(shardingContexts);
    }
    
    @Test
    void assertRecordRegistrationsClearedByLastStarted() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/started")).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/started/0")).thenReturn("foo_id");
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/started/1")).thenReturn("foo_id");
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/started/2")).thenReturn("bar_id");
        guaranteeService.new LeaderExecutionCallbackForLastStarted(listener, shardingContexts).execute();
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).fillJobNode("guarantee/started-cleared", "foo_id,bar_id");
        inOrder.verify(jobNodeStorage).removeJobNode("guarantee/started");
    }
    
    @Test
    void assertKeepRecordWhenPartOfRegistrationsIsAlreadyClearedByAnotherLastStarted() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/started")).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/started/0")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/started/1")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("guarantee/started/2")).thenReturn("bar_id");
        guaranteeService.new LeaderExecutionCallbackForLastStarted(listener, shardingContexts).execute();
        verify(jobNodeStorage, never()).fillJobNode(anyString(), any());
    }
    
    @Test
    void assertExecuteInLeaderForNotLastStarted() {
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/started")).thenReturn(Collections.emptyList());
        guaranteeService.new LeaderExecutionCallbackForLastStarted(listener, shardingContexts).execute();
        verify(listener, never()).doBeforeJobExecutedAtLastStarted(shardingContexts);
    }
    
    @Test
    void assertClearStartedInfoWhenRecordingCannotReadTheConfiguration() {
        // The first read is the one of isAllStarted(), the second one is the one of the record, which fails as a read which an unavailable registry center ignores
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build())
                .thenThrow(new JobConfigurationException("JobConfiguration was not found."));
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        when(jobNodeStorage.getJobNodeChildrenKeys("guarantee/started")).thenReturn(Collections.singletonList("0"));
        assertThrows(JobConfigurationException.class, () -> guaranteeService.new LeaderExecutionCallbackForLastStarted(listener, shardingContexts).execute());
        verify(listener).doBeforeJobExecutedAtLastStarted(shardingContexts);
        verify(jobNodeStorage).removeJobNode("guarantee/started");
    }
}
