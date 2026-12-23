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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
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
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShardingServiceTest {
    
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
        lenient().when(jobNodeStorage.compareAndSetJobNode(eq(ShardingNode.FENCING_TOKEN), any(), any(), eq(false))).thenReturn(true);
    }
    
    @Test
    void assertIncreaseFencingTokenFromPersistedToken() {
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn("4");
        when(jobNodeStorage.compareAndSetJobNode(ShardingNode.FENCING_TOKEN, "4", 5L, false)).thenReturn(true);
        assertThat(shardingService.increaseFencingToken(), is(5L));
    }
    
    @Test
    void assertIncreaseFencingTokenFromFirstValueWhenNeverIncreased() {
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn(null);
        when(jobNodeStorage.compareAndSetJobNode(ShardingNode.FENCING_TOKEN, null, 1L, false)).thenReturn(true);
        assertThat(shardingService.increaseFencingToken(), is(1L));
    }
    
    @Test
    void assertIncreaseFencingTokenRetriesFromValueStoredByOtherInstance() {
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn("4", "5");
        when(jobNodeStorage.compareAndSetJobNode(ShardingNode.FENCING_TOKEN, "4", 5L, false)).thenReturn(false);
        when(jobNodeStorage.compareAndSetJobNode(ShardingNode.FENCING_TOKEN, "5", 6L, false)).thenReturn(true);
        assertThat(shardingService.increaseFencingToken(), is(6L));
    }
    
    @Test
    void assertIncreaseFencingTokenFailsWhenCompareAndSetNeverSucceeds() {
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn("4");
        when(jobNodeStorage.compareAndSetJobNode(ShardingNode.FENCING_TOKEN, "4", 5L, false)).thenReturn(false);
        // The attempts are bounded, so that a compare-and-set which never succeeds fails the sharding instead of blocking it.
        assertThrows(JobSystemException.class, () -> shardingService.increaseFencingToken());
        verify(jobNodeStorage, times(100)).compareAndSetJobNode(ShardingNode.FENCING_TOKEN, "4", 5L, false);
    }
    
    @Test
    void assertGetFencingTokenWhenNeverIncreased() {
        assertThat(shardingService.getFencingToken(), is(0L));
    }
    
    @Test
    void assertIncreaseFencingTokenFromEmptyValue() {
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn("");
        assertThat(shardingService.increaseFencingToken(), is(1L));
        verify(jobNodeStorage).compareAndSetJobNode(ShardingNode.FENCING_TOKEN, "", 1L, false);
    }
    
    @Test
    void assertGetFencingTokenFromPersistedValue() {
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn("7");
        assertThat(shardingService.getFencingToken(), is(7L));
    }
    
    @Test
    void assertGetFencingTokenFromEmptyValue() {
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn("");
        assertThat(shardingService.getFencingToken(), is(0L));
    }
    
    @Test
    void assertGetItemFence() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/fence")).thenReturn("5:127.0.0.1@-@2");
        ItemFence actual = shardingService.getItemFence(1);
        assertThat(actual.getFencingToken(), is(5L));
        assertThat(actual.getJobInstanceId(), is("127.0.0.1@-@2"));
    }
    
    @Test
    void assertGetItemFenceWithoutFenceNode() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/instance")).thenReturn("127.0.0.1@-@3");
        ItemFence actual = shardingService.getItemFence(1);
        assertThat(actual.getFencingToken(), is(0L));
        assertThat(actual.getJobInstanceId(), is("127.0.0.1@-@3"));
    }
    
    @Test
    void assertGetShardingItemInstance() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/2/instance")).thenReturn("127.0.0.1@-@1");
        assertThat(shardingService.getShardingItemInstance(2), is("127.0.0.1@-@1"));
    }
    
    @Test
    void assertGetShardingItemInstanceWhenItemIsNotAssigned() {
        assertNull(shardingService.getShardingItemInstance(2));
        verify(jobNodeStorage).getJobNodeDataDirectly("sharding/2/instance");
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
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage).executeInTransactionStrict(shardingResultCaptor.capture());
        // The fence of each sharding item is written in the transaction of its assignment, with the token which the sharding has increased.
        assertThat(describe(shardingResultCaptor.getValue()), is(Arrays.asList("ADD /test_job/sharding/0/instance 127.0.0.1@-@0", "ADD /test_job/sharding/0/fence 1:127.0.0.1@-@0",
                "ADD /test_job/sharding/1/instance 127.0.0.1@-@0", "ADD /test_job/sharding/1/fence 1:127.0.0.1@-@0",
                "ADD /test_job/sharding/2/instance 127.0.0.1@-@0", "ADD /test_job/sharding/2/fence 1:127.0.0.1@-@0",
                "DELETE /test_job/leader/sharding/necessary", "DELETE /test_job/leader/sharding/processing")));
    }
    
    @Test
    void assertShardingWithJobInstancesReadAfterElectedAsLeaderWhileWaitingForSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("127.0.0.1@-@0"), new JobInstance("127.0.0.2@-@0")),
                Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false, true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).executeInTransactionStrict(shardingResultCaptor.capture());
        // The fence of each sharding item is written in the transaction of its assignment, with the token which the sharding has increased.
        assertThat(describe(shardingResultCaptor.getValue()), is(Arrays.asList("ADD /test_job/sharding/0/instance 127.0.0.1@-@0", "ADD /test_job/sharding/0/fence 1:127.0.0.1@-@0",
                "ADD /test_job/sharding/1/instance 127.0.0.1@-@0", "ADD /test_job/sharding/1/fence 1:127.0.0.1@-@0",
                "ADD /test_job/sharding/2/instance 127.0.0.1@-@0", "ADD /test_job/sharding/2/fence 1:127.0.0.1@-@0",
                "DELETE /test_job/leader/sharding/necessary", "DELETE /test_job/leader/sharding/processing")));
    }
    
    @Test
    void assertShardingOnceWhenLeaderIsLostTwiceWhileWaitingForSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(false, true, false, true, true);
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
        verify(jobNodeStorage).removeJobNodeIfExisted("leader/failover/items/0");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/failover");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/failovering");
        verify(jobNodeStorage).removeJobNodeIfExisted("leader/failover/items/1");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/failover");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/failovering");
        verify(jobNodeStorage).removeJobNodeIfExisted("leader/failover/items/2");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/2/failover");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/2/failovering");
        verify(jobNodeStorage).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertShardingNecessaryClearsNextJobInstanceIp() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1", "2", "3"));
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/sharding/finished")).thenReturn(Collections.emptyList());
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        // The sharding result, which also removes the necessary flag, is written after the rotation is cleared.
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).removeJobNodeIfExisted(ShardingNode.NEXT_JOB_INSTANCE_IP);
        inOrder.verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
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
}
