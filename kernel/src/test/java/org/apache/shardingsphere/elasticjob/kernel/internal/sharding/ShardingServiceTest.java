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

package org.apache.shardingsphere.elasticjob.kernel.internal.sharding;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.WaitTimeoutNotifier;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShardingServiceTest {
    
    // The character is not written as an escape sequence, which the code style does not allow.
    private static final String NON_BREAKING_SPACE = String.valueOf((char) 0x00A0);
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private JobScheduleController jobScheduleController;
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private LeaderService leaderService;
    
    @Mock
    private ConfigurationService configService;
    
    @Mock
    private ExecutionService executionService;
    
    @Mock
    private ServerService serverService;
    
    @Mock
    private InstanceService instanceService;
    
    @Captor
    private ArgumentCaptor<List<TransactionOperation>> shardingResultCaptor;
    
    private final ShardingService shardingService = new ShardingService(null, "test_job");
    
    @BeforeEach
    void setUp() {
        ReflectionUtils.setFieldValue(shardingService, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(shardingService, "leaderService", leaderService);
        ReflectionUtils.setFieldValue(shardingService, "configService", configService);
        ReflectionUtils.setFieldValue(shardingService, "executionService", executionService);
        ReflectionUtils.setFieldValue(shardingService, "instanceService", instanceService);
        ReflectionUtils.setFieldValue(shardingService, "serverService", serverService);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
    }
    
    @Test
    void assertSetReshardingFlagOnLeader() {
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        shardingService.setReshardingFlag();
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertSetReshardingFlagOnNonLeader() {
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        shardingService.setReshardingFlag();
        verify(jobNodeStorage, times(0)).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertIsNeedSharding() {
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        assertTrue(shardingService.isNeedSharding());
    }
    
    @Test
    void assertShardingWhenUnnecessary() {
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
    }
    
    @Test
    void assertShardingWithoutAvailableJobInstances() {
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
    }
    
    @Test
    void assertShardingWhenIsNotLeader() {
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true, false);
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/processing")).thenReturn(true, false);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
    }
    
    @Test
    void assertShardingWhenElectedAsLeaderWhileWaitingForSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false, true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage).executeInTransactionStrict(shardingResultCaptor.capture());
        assertThat(describe(shardingResultCaptor.getValue()), is(Arrays.asList("ADD /test_job/sharding/0/instance 127.0.0.1@-@0", "ADD /test_job/sharding/1/instance 127.0.0.1@-@0",
                "ADD /test_job/sharding/2/instance 127.0.0.1@-@0", "DELETE /test_job/leader/sharding/necessary", "DELETE /test_job/leader/sharding/processing")));
    }
    
    @Test
    void assertShardingWithJobInstancesReadAfterElectedAsLeaderWhileWaitingForSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("127.0.0.1@-@0"), new JobInstance("127.0.0.2@-@0")),
                Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false, true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).executeInTransactionStrict(shardingResultCaptor.capture());
        assertThat(describe(shardingResultCaptor.getValue()), is(Arrays.asList("ADD /test_job/sharding/0/instance 127.0.0.1@-@0", "ADD /test_job/sharding/1/instance 127.0.0.1@-@0",
                "ADD /test_job/sharding/2/instance 127.0.0.1@-@0", "DELETE /test_job/leader/sharding/necessary", "DELETE /test_job/leader/sharding/processing")));
    }
    
    @Test
    void assertShardingOnceWhenLeaderIsLostTwiceWhileWaitingForSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false, true, false, true, true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(leaderService, times(5)).isLeaderUntilBlock();
        verify(jobNodeStorage).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertNotShardingWhenOtherLeaderCompletesShardingWhileWaiting() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")), Collections.singletonList(new JobInstance("127.0.0.1@-@0")))
                .thenThrow(new AssertionError("Job instances must be read once before and once after waiting for the sharding."));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true, true, false);
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/processing")).thenReturn(true, false);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, never()).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage, never()).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertNotShardingWhenShardingIsCompletedBeforeElectedAsLeader() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")), Collections.singletonList(new JobInstance("127.0.0.1@-@0")))
                .thenThrow(new AssertionError("Job instances must be read once before and once after waiting for the sharding."));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true, false);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false, true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, never()).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage, never()).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertNotShardingWhenWaitingForShardingTimesOut() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")))
                .thenThrow(new AssertionError("Job instances must not be read again after giving up waiting."));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").maxWaitMillis(1L).build());
        try (MockedStatic<WaitTimeoutNotifier> notifier = mockStatic(WaitTimeoutNotifier.class)) {
            shardingService.shardingIfNecessary();
            notifier.verify(() -> WaitTimeoutNotifier.notifyTimeout(eq("test_job"), any(JobConfiguration.class), eq("sharding to complete")));
        }
        verify(jobNodeStorage, never()).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage, never()).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertNotShardingWhenInterruptedWhileWaitingForSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")))
                .thenThrow(new AssertionError("Job instances must not be read again after giving up waiting."));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        boolean interrupted;
        try (MockedStatic<WaitTimeoutNotifier> notifier = mockStatic(WaitTimeoutNotifier.class)) {
            try {
                Thread.currentThread().interrupt();
                shardingService.shardingIfNecessary();
            } finally {
                interrupted = Thread.interrupted();
            }
            notifier.verify(() -> WaitTimeoutNotifier.notifyTimeout(eq("test_job"), any(JobConfiguration.class), eq("sharding to complete (interrupted)")));
        }
        assertTrue(interrupted);
        verify(jobNodeStorage, never()).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage, never()).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertNotShardingWhenJobConfigurationIsRemovedWhileWaitingForSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")))
                .thenThrow(new AssertionError("Job instances must not be read again after giving up waiting."));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(configService.load(true)).thenThrow(new JobConfigurationException("JobConfiguration was not found."));
        try (MockedStatic<WaitTimeoutNotifier> notifier = mockStatic(WaitTimeoutNotifier.class)) {
            shardingService.shardingIfNecessary();
            notifier.verifyNoInteractions();
        }
        verify(jobNodeStorage, never()).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage, never()).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertShardingNecessaryWhenMonitorExecutionEnabledAndIncreaseShardingTotalCount() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        when(executionService.hasRunningItems()).thenReturn(true, false);
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1"));
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/sharding/finished")).thenReturn(Arrays.asList("127.0.0.1@-@0", "127.0.0.1@-@gone"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).removeJobNodeIfExisted("leader/sharding/finished/127.0.0.1@-@gone");
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted("leader/sharding/finished/127.0.0.1@-@0");
        verify(executionService, times(2)).hasRunningItems();
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/instance");
        verify(jobNodeStorage).createJobNodeIfNeeded("sharding/0");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/instance");
        verify(jobNodeStorage).createJobNodeIfNeeded("sharding/1");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/2/instance");
        verify(jobNodeStorage).createJobNodeIfNeeded("sharding/2");
        verify(jobNodeStorage).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertShardingNecessaryWhenMonitorExecutionDisabledAndDecreaseShardingTotalCount() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1", "2", "3"));
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/sharding/finished")).thenReturn(Collections.emptyList());
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/instance");
        verify(jobNodeStorage).createJobNodeIfNeeded("sharding/0");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/instance");
        verify(jobNodeStorage).createJobNodeIfNeeded("sharding/1");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/2/instance");
        verify(jobNodeStorage).createJobNodeIfNeeded("sharding/2");
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted("execution/2");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/3");
        verify(jobNodeStorage).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertShardingClearsProcessingNodeWhenTransactionFails() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(false);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingOnlyAssignsJobInstancesWithJobLabel() {
        JobInstance grayJobInstance = new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1");
        JobInstance blueJobInstance = new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2");
        JobInstance unlabelledJobInstance = new JobInstance("127.0.0.3@-@0", null, "127.0.0.3");
        JobInstance zoneGrayJobInstance = new JobInstance("127.0.0.4@-@0", "zone-a, gray", "127.0.0.4");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(grayJobInstance, blueJobInstance, unlabelledJobInstance, zoneGrayJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 4).cron("0/1 * * * * ?").label("gray").build());
        List<TransactionOperation> actual = captureTransactionOperations();
        shardingService.shardingIfNecessary();
        assertThat(getAssignedJobInstanceIds(actual), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.1@-@0", "127.0.0.4@-@0", "127.0.0.4@-@0")));
    }
    
    @Test
    void assertShardingWithoutJobLabelAssignsAllJobInstances() {
        JobInstance grayJobInstance = new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1");
        JobInstance unlabelledJobInstance = new JobInstance("127.0.0.3@-@0", null, "127.0.0.3");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(grayJobInstance, unlabelledJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").label(" ").build());
        List<TransactionOperation> actual = captureTransactionOperations();
        shardingService.shardingIfNecessary();
        assertThat(getAssignedJobInstanceIds(actual), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.3@-@0")));
    }
    
    @Test
    void assertShardingKeepsFinishedFlagsOfJobInstancesWithoutJobLabel() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1"), new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label("gray").build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Collections.singletonList("0"));
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/sharding/finished")).thenReturn(Arrays.asList("127.0.0.2@-@0", "127.0.0.2@-@gone"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).removeJobNodeIfExisted("leader/sharding/finished/127.0.0.2@-@gone");
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted("leader/sharding/finished/127.0.0.2@-@0");
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithJobLabel() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2"), new JobInstance("127.0.0.3@-@0", null, "127.0.0.3")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").build());
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/instance");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/instance");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/2/instance");
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        verify(jobNodeStorage, times(0)).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted(ShardingNode.NECESSARY);
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithJobLabelClearsEveryTimeAndLogsOnce() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").label("gray").build());
        List<String> actual = collectWarnings(() -> {
            shardingService.shardingIfNecessary();
            shardingService.shardingIfNecessary();
            shardingService.shardingIfNecessary();
        });
        assertThat(actual.size(), is(1));
        verify(jobNodeStorage, times(3)).removeJobNodeIfExisted("sharding/0/instance");
        verify(jobNodeStorage, times(3)).removeJobNodeIfExisted("sharding/1/instance");
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithJobLabelClearsAgainWhenLeaderAgain() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        // Another job instance is the leader at the second call, and it may assign the sharding items to a job instance which has gone when this one is the leader again.
        when(leaderService.isLeaderUntilBlock()).thenReturn(true, false, true);
        JobConfiguration grayJobConfig = JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label("gray").build();
        when(configService.load(true)).thenReturn(grayJobConfig);
        when(configService.load(false)).thenReturn(grayJobConfig);
        shardingService.shardingIfNecessary();
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted("sharding/0/instance");
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, times(2)).removeJobNodeIfExisted("sharding/0/instance");
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithChangedJobLabelLogsAgain() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration grayJobConfig = JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label("gray").build();
        JobConfiguration greenJobConfig = JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label("green").build();
        when(configService.load(false)).thenReturn(grayJobConfig, grayJobConfig, greenJobConfig);
        List<String> actual = collectWarnings(() -> {
            shardingService.shardingIfNecessary();
            shardingService.shardingIfNecessary();
            shardingService.shardingIfNecessary();
        });
        assertThat(actual.size(), is(2));
        verify(jobNodeStorage, times(3)).removeJobNodeIfExisted("sharding/0/instance");
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithJobLabelWhichOnlyDiffersInWhitespaceLogsOnce() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration grayJobConfig = JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label("gray").build();
        JobConfiguration spacedGrayJobConfig = JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label(NON_BREAKING_SPACE + "gray ").build();
        when(configService.load(false)).thenReturn(grayJobConfig, spacedGrayJobConfig);
        List<String> actual = collectWarnings(() -> {
            shardingService.shardingIfNecessary();
            shardingService.shardingIfNecessary();
        });
        assertThat(actual.size(), is(1));
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithJobLabelDoesNotWaitForRunningItems() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").label("gray").build());
        shardingService.shardingIfNecessary();
        verify(executionService, times(0)).hasRunningItems();
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/instance");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/instance");
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted(ShardingNode.NECESSARY);
    }
    
    @Test
    void assertShardingWaitsForRunningItemsBeforeShardingToJobInstanceWithJobLabel() {
        JobConfiguration grayJobConfig = JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").label("gray").build();
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1"), new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(true)).thenReturn(grayJobConfig);
        when(configService.load(false)).thenReturn(grayJobConfig);
        when(executionService.hasRunningItems()).thenReturn(true, false);
        List<TransactionOperation> actual = captureTransactionOperations();
        shardingService.shardingIfNecessary();
        verify(executionService, times(2)).hasRunningItems();
        assertThat(getAssignedJobInstanceIds(actual), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.1@-@0")));
    }
    
    @Test
    void assertShardingUsesJobConfigurationLoadedAfterWaitingForRunningItems() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        // The sharding total count is changed while the leader waits, and the sharding flag, which is removed when the sharding is complete, may not be set again.
        AtomicBoolean waited = new AtomicBoolean();
        when(executionService.hasRunningItems()).thenAnswer(invocation -> !waited.getAndSet(true));
        when(configService.load(false)).thenAnswer(invocation -> JobConfiguration.newBuilder("test_job", waited.get() ? 5 : 3).cron("0/1 * * * * ?").build());
        List<TransactionOperation> actual = captureTransactionOperations();
        shardingService.shardingIfNecessary();
        assertThat(getAssignedJobInstanceIds(actual).size(), is(5));
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithJobLabelWhenJobLabelIsChangedWhileWaitingForRunningItems() {
        JobConfiguration grayJobConfig = JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").label("gray").build();
        JobConfiguration greenJobConfig = JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").label("green").build();
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(true)).thenReturn(grayJobConfig);
        AtomicBoolean waited = new AtomicBoolean();
        when(executionService.hasRunningItems()).thenAnswer(invocation -> !waited.getAndSet(true));
        when(configService.load(false)).thenAnswer(invocation -> waited.get() ? greenJobConfig : grayJobConfig);
        shardingService.shardingIfNecessary();
        verify(executionService, times(2)).hasRunningItems();
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/instance");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/instance");
        verify(jobNodeStorage, times(0)).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted(ShardingNode.NECESSARY);
    }
    
    @Test
    void assertShardingAfterJobInstanceWithJobLabelIsOnline() {
        JobInstance blueJobInstance = new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2");
        JobInstance grayJobInstance = new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1");
        when(instanceService.getAvailableJobInstances())
                .thenReturn(Collections.singletonList(blueJobInstance), Arrays.asList(blueJobInstance, grayJobInstance), Collections.singletonList(blueJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label("gray").build());
        List<TransactionOperation> actual = captureTransactionOperations();
        shardingService.shardingIfNecessary();
        assertTrue(actual.isEmpty());
        shardingService.shardingIfNecessary();
        assertThat(getAssignedJobInstanceIds(actual), is(createExpectedAssignment("127.0.0.1@-@0")));
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, times(3)).removeJobNodeIfExisted("sharding/0/instance");
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithJobLabelLogsAgainAfterJobInstanceWithJobLabelWasOnline() {
        JobInstance blueJobInstance = new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2");
        JobInstance grayJobInstance = new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1");
        List<JobInstance> withoutGrayJobInstance = Collections.singletonList(blueJobInstance);
        when(instanceService.getAvailableJobInstances()).thenReturn(withoutGrayJobInstance, withoutGrayJobInstance, Arrays.asList(blueJobInstance, grayJobInstance), withoutGrayJobInstance);
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label("gray").build());
        captureTransactionOperations();
        List<String> actual = collectWarnings(() -> {
            shardingService.shardingIfNecessary();
            shardingService.shardingIfNecessary();
            shardingService.shardingIfNecessary();
            shardingService.shardingIfNecessary();
        });
        assertThat(actual.size(), is(2));
    }
    
    @Test
    void assertShardingWhenIsNotLeaderAndJobInstanceCannotRunJob() {
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("127.0.0.1@-@0"), new JobInstance("127.0.0.2@-@0", "gray", "127.0.0.2")));
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        // The wait is bounded, so that the test does not wait long if the job instance waits for a sharding it is not part of.
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").maxWaitMillis(1000L).build());
        shardingService.shardingIfNecessary();
        verify(leaderService, times(1)).isLeaderUntilBlock();
        verify(jobNodeStorage, times(0)).isJobNodeExisted("leader/sharding/processing");
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
    }
    
    @Test
    void assertShardingWhenIsNotLeaderAndNoAvailableJobInstanceCanRunJob() {
        // The job instance has the label of the job, but its server is disabled, so the leader has no job instance to shard to.
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1"));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").maxWaitMillis(1000L).build());
        shardingService.shardingIfNecessary();
        verify(leaderService, times(1)).isLeaderUntilBlock();
    }
    
    @Test
    void assertShardingWhenIsNotLeaderAndJobInstanceCanRunJob() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "zone-a,gray", "127.0.0.1"));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true, false);
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0", "zone-a,gray", "127.0.0.1")));
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/processing")).thenReturn(true, false);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").build());
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, times(2)).isJobNodeExisted("leader/sharding/processing");
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
    }
    
    @Test
    void assertShardingWhenIsNotLeaderAndJobIsShutdownAndJobHasLabel() {
        JobRegistry.getInstance().shutdown("test_job");
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0", "gray", "127.0.0.2")));
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").maxWaitMillis(1000L).build());
        shardingService.shardingIfNecessary();
        verify(leaderService, times(1)).isLeaderUntilBlock();
    }
    
    @Test
    void assertShardingWhenIsNotLeaderAndJobIsShutdownAndJobHasNoLabel() {
        JobRegistry.getInstance().shutdown("test_job");
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true, false);
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0")));
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/processing")).thenReturn(true, false);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, times(2)).isJobNodeExisted("leader/sharding/processing");
    }
    
    @Test
    void assertShardingWhenIsNotLeaderAndJobIsShutdownAndJobLabelIsNonBreakingSpace() {
        JobRegistry.getInstance().shutdown("test_job");
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true, false);
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0")));
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/processing")).thenReturn(true, false);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label(NON_BREAKING_SPACE).build());
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, times(2)).isJobNodeExisted("leader/sharding/processing");
    }
    
    @Test
    void assertShardingWhenIsNotLeaderAndJobConfigurationIsRemoved() {
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(leaderService.isLeaderUntilBlock()).thenReturn(false);
        when(configService.load(true)).thenThrow(new JobConfigurationException("JobConfiguration was not found."));
        shardingService.shardingIfNecessary();
        verify(leaderService, times(1)).isLeaderUntilBlock();
    }
    
    @Test
    void assertShardingOnlyAssignsJobInstancesWithJobLabelWhenElectedAsLeaderWhileWaitingForSharding() {
        JobInstance grayJobInstance = new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1");
        JobRegistry.getInstance().addJobInstance("test_job", grayJobInstance);
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(grayJobInstance, new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false, true);
        JobConfiguration grayJobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").build();
        when(configService.load(true)).thenReturn(grayJobConfig);
        when(configService.load(false)).thenReturn(grayJobConfig);
        List<TransactionOperation> actual = captureTransactionOperations();
        shardingService.shardingIfNecessary();
        assertThat(getAssignedJobInstanceIds(actual), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.1@-@0", "127.0.0.1@-@0")));
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithChangedJobLabelDoesNotWaitForRunningItemsWhenElectedAsLeaderWhileWaitingForSharding() {
        JobInstance grayJobInstance = new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1");
        JobRegistry.getInstance().addJobInstance("test_job", grayJobInstance);
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(grayJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false, true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").label("gray").build());
        // The job label is changed while the job instance waits for the sharding, and no available job instance has the new one.
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").label("green").build());
        shardingService.shardingIfNecessary();
        verify(executionService, never()).hasRunningItems();
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/instance");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/instance");
        verify(jobNodeStorage, never()).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(ShardingNode.NECESSARY);
    }
    
    @Test
    void assertGetShardingItemsWithNotAvailableServer() {
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn("jobInstanceId: 127.0.0.1@-@0\nserverIp: 127.0.0.1\n");
        assertThat(shardingService.getShardingItems("127.0.0.1@-@0"), is(Collections.<Integer>emptyList()));
    }
    
    @Test
    void assertGetShardingItemsWithAvailableServer() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(serverService.isAvailableServer("127.0.0.1")).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/instance")).thenReturn("127.0.0.1@-@1");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/2/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn("jobInstanceId: 127.0.0.1@-@0\nserverIp: 127.0.0.1\n");
        assertThat(shardingService.getShardingItems("127.0.0.1@-@0"), is(Arrays.asList(0, 2)));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGetShardingItemsWhenCachedShardingInstancesAreStale() {
        when(serverService.isAvailableServer("127.0.0.1")).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        lenient().when(jobNodeStorage.getJobNodeData("sharding/0/instance")).thenReturn("127.0.0.1@-@1");
        lenient().when(jobNodeStorage.getJobNodeData("sharding/1/instance")).thenReturn("127.0.0.1@-@1");
        lenient().when(jobNodeStorage.getJobNodeData("sharding/2/instance")).thenReturn("127.0.0.1@-@1");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/2/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn("jobInstanceId: 127.0.0.1@-@0\nserverIp: 127.0.0.1\n");
        assertThat(shardingService.getShardingItems("127.0.0.1@-@0"), is(Arrays.asList(0, 1, 2)));
    }
    
    @Test
    void assertGetShardingItemsWhenJobInstanceDoesNotHaveJobLabel() {
        when(serverService.isAvailableServer("127.0.0.1")).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").build());
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn("jobInstanceId: 127.0.0.1@-@0\nlabels: blue\nserverIp: 127.0.0.1\n");
        assertThat(shardingService.getShardingItems("127.0.0.1@-@0"), is(Collections.<Integer>emptyList()));
        verify(jobNodeStorage, times(0)).getJobNodeDataDirectly("sharding/0/instance");
    }
    
    @Test
    void assertGetShardingItemsWhenJobInstanceHasJobLabel() {
        when(serverService.isAvailableServer("127.0.0.1")).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/instance")).thenReturn("127.0.0.1@-@1");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/2/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn("jobInstanceId: 127.0.0.1@-@0\nlabels: zone-a,gray\nserverIp: 127.0.0.1\n");
        assertThat(shardingService.getShardingItems("127.0.0.1@-@0"), is(Arrays.asList(0, 2)));
    }
    
    @Test
    void assertGetLocalShardingItemsWhenJobLabelIsChangedAfterSharding() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(serverService.isAvailableServer("127.0.0.1")).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").build());
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn("jobInstanceId: 127.0.0.1@-@0\nserverIp: 127.0.0.1\n");
        assertThat(shardingService.getLocalShardingItems(), is(Collections.<Integer>emptyList()));
        verify(jobNodeStorage, times(0)).getJobNodeDataDirectly("sharding/0/instance");
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGetLocalShardingItemsWithInstanceShutdown() {
        assertThat(shardingService.getLocalShardingItems(), is(Collections.<Integer>emptyList()));
    }
    
    @Test
    void assertGetLocalShardingItemsWithDisabledServer() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        assertThat(shardingService.getLocalShardingItems(), is(Collections.<Integer>emptyList()));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGetLocalShardingItemsWithEnabledServer() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(serverService.isAvailableServer("127.0.0.1")).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/instance")).thenReturn("127.0.0.1@-@1");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/2/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn("jobInstanceId: 127.0.0.1@-@0\nserverIp: 127.0.0.1\n");
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 2)));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertHasShardingInfoInOfflineServers() {
        when(jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT)).thenReturn(Arrays.asList("host0@-@0", "host0@-@1"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(0))).thenReturn("host0@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(1))).thenReturn("host0@-@1");
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(2))).thenReturn("host0@-@2");
        assertTrue(shardingService.hasShardingInfoInOfflineServers());
    }
    
    @Test
    void assertHasNotShardingInfoInOfflineServers() {
        when(jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT)).thenReturn(Arrays.asList("host0@-@0", "host0@-@1"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(0))).thenReturn("host0@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(1))).thenReturn("host0@-@1");
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(2))).thenReturn("host0@-@0");
        assertFalse(shardingService.hasShardingInfoInOfflineServers());
    }
    
    @Test
    void assertHasNotShardingInfoInOfflineServersWhenOfflineInstanceIsFinished() {
        when(jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT)).thenReturn(Collections.singletonList("host0@-@0"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(0))).thenReturn("host0@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(1))).thenReturn("host0@-@1");
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/finished/host0@-@1")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("leader/sharding/finished/host0@-@1")).thenReturn("0/1 * * * * ?");
        assertFalse(shardingService.hasShardingInfoInOfflineServers());
    }
    
    @Test
    void assertSetFinishedFlag() {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        shardingService.setFinishedFlag("0/1 * * * * ?");
        verify(jobNodeStorage).fillJobNode("leader/sharding/finished/127.0.0.1@-@0", "0/1 * * * * ?");
    }
    
    @Test
    void assertSetFinishedFlagWhenJobIsRemoved() {
        shardingService.setFinishedFlag("0/1 * * * * ?");
        verify(jobNodeStorage, times(0)).fillJobNode("leader/sharding/finished/127.0.0.1@-@0", "0/1 * * * * ?");
    }
    
    @Test
    void assertIsFinishedWithoutFlag() {
        assertFalse(shardingService.isFinished("127.0.0.1@-@1"));
    }
    
    @Test
    void assertIsFinishedWithFlagOfCurrentCron() {
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/finished/127.0.0.1@-@1")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("leader/sharding/finished/127.0.0.1@-@1")).thenReturn("0 0 0 ? * MON 2099");
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0 0 0 ? * mon 2099").build());
        assertTrue(shardingService.isFinished("127.0.0.1@-@1"));
    }
    
    @Test
    void assertIsNotFinishedWhenCronIsChanged() {
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/finished/127.0.0.1@-@1")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("leader/sharding/finished/127.0.0.1@-@1")).thenReturn("0 0 0 1 1 ? 2099");
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        assertFalse(shardingService.isFinished("127.0.0.1@-@1"));
    }
    
    @Test
    void assertIsNotFinishedWhenJobConfigurationIsRemoved() {
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/finished/127.0.0.1@-@1")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("leader/sharding/finished/127.0.0.1@-@1")).thenReturn("0/1 * * * * ?");
        when(configService.load(true)).thenThrow(new JobConfigurationException("JobConfiguration was not found."));
        assertFalse(shardingService.isFinished("127.0.0.1@-@1"));
    }
    
    @Test
    void assertGetCrashedShardingItemsWithNotEnableServer() {
        assertThat(shardingService.getCrashedShardingItems("127.0.0.1@-@0"), is(Collections.<Integer>emptyList()));
    }
    
    @Test
    void assertGetCrashedShardingItemsWithJobInstanceIdWithoutDelimiter() {
        assertThat(shardingService.getCrashedShardingItems("127.0.0.1"), is(Collections.<Integer>emptyList()));
        verify(serverService, times(0)).isEnableServer(any());
    }
    
    @Test
    void assertGetCrashedShardingItemsWithEnabledServer() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(serverService.isEnableServer("127.0.0.1")).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/2/instance")).thenReturn("127.0.0.1@-@0");
        lenient().when(jobNodeStorage.isJobNodeExisted("sharding/2/running")).thenReturn(true);
        assertThat(shardingService.getCrashedShardingItems("127.0.0.1@-@0"), is(Arrays.asList(0, 2)));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGetCrashedShardingItemsWithIpv6JobInstanceId() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(serverService.isEnableServer("2001:db8::1")).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("2001:db8::1@-@0");
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/instance")).thenReturn("2001:db8::10@-@0");
        when(jobNodeStorage.isJobNodeExisted("sharding/1/running")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/2/instance")).thenReturn("2001:db8::1@-@0");
        when(jobNodeStorage.isJobNodeExisted("sharding/2/running")).thenReturn(true);
        assertThat(shardingService.getCrashedShardingItems("2001:db8::1@-@0"), is(Arrays.asList(0, 2)));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    private List<String> describe(final List<TransactionOperation> operations) {
        return operations.stream().map(each -> each.getType() + " " + each.getKey() + (null == each.getValue() ? "" : " " + each.getValue())).collect(Collectors.toList());
    }
    
    private List<String> collectWarnings(final Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(ShardingService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().filter(each -> Level.WARN == each.getLevel()).map(ILoggingEvent::getFormattedMessage).collect(Collectors.toList());
    }
    
    private List<TransactionOperation> captureTransactionOperations() {
        List<TransactionOperation> result = new ArrayList<>();
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenAnswer(invocation -> {
            result.addAll(invocation.getArgument(0));
            return true;
        });
        return result;
    }
    
    private Map<Integer, String> getAssignedJobInstanceIds(final List<TransactionOperation> transactionOperations) {
        Map<Integer, String> result = new TreeMap<>();
        for (TransactionOperation each : transactionOperations) {
            if (TransactionOperation.Type.ADD == each.getType()) {
                result.put(Integer.parseInt(each.getKey().split("/")[3]), each.getValue());
            }
        }
        return result;
    }
    
    private Map<Integer, String> createExpectedAssignment(final String... jobInstanceIds) {
        Map<Integer, String> result = new TreeMap<>();
        for (int i = 0; i < jobInstanceIds.length; i++) {
            result.put(i, jobInstanceIds[i]);
        }
        return result;
    }
}
