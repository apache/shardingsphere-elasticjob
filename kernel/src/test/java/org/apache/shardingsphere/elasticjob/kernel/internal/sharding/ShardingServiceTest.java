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
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.WaitTimeoutNotifier;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.strategy.JobShardingStrategy;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
    
    private final Map<String, String> fences = new HashMap<>();
    
    @BeforeEach
    void setUp() {
        ReflectionUtils.setFieldValue(shardingService, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(shardingService, "leaderService", leaderService);
        ReflectionUtils.setFieldValue(shardingService, "configService", configService);
        ReflectionUtils.setFieldValue(shardingService, "executionService", executionService);
        ReflectionUtils.setFieldValue(shardingService, "instanceService", instanceService);
        ReflectionUtils.setFieldValue(shardingService, "serverService", serverService);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        // Each sharding increases the fencing token, whatever else the test reads from the job node storage.
        lenient().when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn(null);
        lenient().when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.DEFERRED)).thenReturn(null);
        lenient().when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FAILED)).thenReturn(null);
        lenient().when(jobNodeStorage.compareAndSetJobNode(eq(ShardingNode.FENCING_TOKEN), any(), any(), eq(false))).thenReturn(true);
        lenient().when(jobNodeStorage.compareAndSetJobNode(eq(ShardingNode.DEFERRED), any(), any(), eq(true))).thenReturn(true);
        // Each sharding replaces the fence of each sharding item it assigns with the one it has read, and reads it back as it has written it. The instance node of a sharding item names
        // the job instance of its fence, as the sharding result is written.
        lenient().when(jobNodeStorage.compareAndSetJobNode(argThat(node -> null != node && node.endsWith("/fence")), any(), anyString(), eq(false))).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            if (!Objects.equals(invocation.<String>getArgument(1), fences.get(key))) {
                return false;
            }
            fences.put(key, invocation.getArgument(2));
            return true;
        });
        lenient().when(jobNodeStorage.getJobNodeDataDirectly(argThat(node -> null != node && node.endsWith("/fence")))).thenAnswer(invocation -> fences.get(invocation.<String>getArgument(0)));
        lenient().when(jobNodeStorage.getJobNodeDataDirectly(argThat(node -> null != node && node.endsWith("/instance")))).thenAnswer(invocation -> {
            String fence = fences.get(invocation.<String>getArgument(0).replace("/instance", "/fence"));
            return null == fence ? null : ItemFence.parse(fence).getJobInstanceId();
        });
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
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
    void assertIncreaseFencingTokenFromEmptyValue() {
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn("");
        assertThat(shardingService.increaseFencingToken(), is(1L));
        verify(jobNodeStorage).compareAndSetJobNode(ShardingNode.FENCING_TOKEN, "", 1L, false);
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
        assertThat(describe(shardingResultCaptor.getValue()), is(Arrays.asList("ADD /test_job/sharding/0/instance 127.0.0.1@-@0", "ADD /test_job/sharding/0/instance/fenced 1",
                "ADD /test_job/sharding/1/instance 127.0.0.1@-@0", "ADD /test_job/sharding/1/instance/fenced 1", "ADD /test_job/sharding/2/instance 127.0.0.1@-@0",
                "ADD /test_job/sharding/2/instance/fenced 1", "DELETE /test_job/leader/sharding/necessary")));
        // The fence of each sharding item is created before the transaction, with the token which the sharding has increased.
        verifyFencesCreated("1:127.0.0.1@-@0", 0, 1, 2);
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
        assertThat(describe(shardingResultCaptor.getValue()), is(Arrays.asList("ADD /test_job/sharding/0/instance 127.0.0.1@-@0", "ADD /test_job/sharding/0/instance/fenced 1",
                "ADD /test_job/sharding/1/instance 127.0.0.1@-@0", "ADD /test_job/sharding/1/instance/fenced 1", "ADD /test_job/sharding/2/instance 127.0.0.1@-@0",
                "ADD /test_job/sharding/2/instance/fenced 1", "DELETE /test_job/leader/sharding/necessary")));
        // The fence of each sharding item is created before the transaction, with the token which the sharding has increased.
        verifyFencesCreated("1:127.0.0.1@-@0", 0, 1, 2);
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
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/failed")).thenReturn(false);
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
        // The failover state of the sharding items stays, as the sharding does not cancel a failover.
        verifyFailoverStateIsKept(3);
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
        // The rotation is cleared after the fences are replaced, and before the sharding result, which also removes the necessary flag, is written.
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).compareAndSetJobNode(eq("sharding/2/fence"), any(), anyString(), eq(false));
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
        // The failover flag of the sharding item which is removed goes too, as no job instance would run it, and the ones of the others stay.
        verify(jobNodeStorage).removeJobNodeIfExisted("leader/failover/items/3");
        verifyFailoverStateIsKept(3);
        verify(jobNodeStorage).fillEphemeralJobNode("leader/sharding/processing", "");
        verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertFenceIsNotLeftBehindWhileShardingItemIsSharded() {
        // Neither the instance node nor its marker exists then, and the fence decides.
        assertFalse(shardingService.isFenceLeftBehind(0));
    }
    
    @Test
    void assertFenceIsNotLeftBehindWhileShardingRemovesMarker() {
        // A sharding removes the marker before the instance node, while its processing node is there.
        when(jobNodeStorage.isJobNodeExisted("sharding/0/instance")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/processing")).thenReturn(true);
        assertFalse(shardingService.isFenceLeftBehind(0));
    }
    
    @Test
    void assertFenceIsLeftBehindWhileShardingIsOnlyPending() {
        // An older leader server has assigned the item, and the job is to be sharded again.
        when(jobNodeStorage.isJobNodeExisted("sharding/0/instance")).thenReturn(true);
        lenient().when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/processing")).thenReturn(false);
        assertTrue(shardingService.isFenceLeftBehind(0));
    }
    
    @Test
    void assertFenceIsNotLeftBehindWhenShardingCompletesWhileItIsRead() {
        // A sharding writes the marker before it removes its sharding flag, so a missing marker which has been read before the flag is read again.
        when(jobNodeStorage.isJobNodeExisted("sharding/0/instance")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn(null, "2");
        assertFalse(shardingService.isFenceLeftBehind(0));
    }
    
    @Test
    void assertFenceIsNotLeftBehindByRotationWhichIsWritingServerIp() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("1");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("127.0.0.1", "127.0.0.1", "127.0.0.2");
        when(jobNodeStorage.getJobNodeDataDirectly("fenced-next-job-instance-ip")).thenReturn("127.0.0.1,127.0.0.2", "127.0.0.2");
        // The record holds both server IPs while the rotation writes the next one.
        assertFalse(shardingService.isFenceLeftBehind(0));
        // It holds the next one only once the rotation has written it, which may be done while both are read.
        assertFalse(shardingService.isFenceLeftBehind(0));
    }
    
    @Test
    void assertFenceIsLeftBehindByShardingWhichDoesNotWriteMarker() {
        when(jobNodeStorage.isJobNodeExisted("sharding/0/instance")).thenReturn(true);
        assertTrue(shardingService.isFenceLeftBehind(0));
    }
    
    @Test
    void assertFenceIsLeftBehindByRotationWhichDoesNotRecordServerIp() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("1");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null, "127.0.0.1", "127.0.0.2");
        when(jobNodeStorage.getJobNodeDataDirectly("fenced-next-job-instance-ip")).thenReturn("127.0.0.1", "127.0.0.1", null);
        // No rotation since the sharding, then a rotation of this version, then a rotation of a version without fences, then one while nothing is recorded.
        assertFalse(shardingService.isFenceLeftBehind(0));
        assertFalse(shardingService.isFenceLeftBehind(0));
        assertTrue(shardingService.isFenceLeftBehind(0));
        assertTrue(shardingService.isFenceLeftBehind(0));
    }
    
    @Test
    void assertTakeBackShardingItemsWhoseFencesNameOtherJobInstances() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        fences.put("sharding/0/fence", "3:127.0.0.2@-@0");
        fences.put("sharding/1/fence", "3:127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn("3");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("3");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null);
        // The second sharding item names the job instance in its fence, and the third one has no fence.
        assertThat(shardingService.takeBackShardingItems(Arrays.asList(0, 1, 2), "127.0.0.1@-@0"), is(Collections.singletonMap(0, "4:127.0.0.1@-@0")));
        assertThat(fences.get("sharding/0/fence"), is("4:127.0.0.1@-@0"));
        assertThat(fences.get("sharding/1/fence"), is("3:127.0.0.1@-@0"));
    }
    
    @Test
    void assertTakeBackShardingItemsLeavesShardingItemWhichIsNotAbandoned() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        fences.put("sharding/0/fence", "3:127.0.0.2@-@0");
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true, false);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.2@-@0", "127.0.0.1@-@0");
        // A missing marker is read twice.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn(null, null, "3");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null);
        when(jobNodeStorage.isJobNodeExisted("sharding/0/instance")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/processing")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("leader/failover/items/0")).thenReturn(true, false);
        when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(true, false);
        when(executionService.hasRunningItems(Collections.singletonList(0))).thenReturn(true);
        // The job is to be sharded, the sharding assigned the item to another job instance, a version without fences assigned it, it waits for its failover,
        // it is failing over, or it is running.
        for (int i = 0; i < 6; i++) {
            assertTrue(shardingService.takeBackShardingItems(Collections.singletonList(0), "127.0.0.1@-@0").isEmpty());
        }
        assertThat(fences.get("sharding/0/fence"), is("3:127.0.0.2@-@0"));
        verify(executionService).hasRunningItems(Collections.singletonList(0));
    }
    
    @Test
    void assertTakeBackShardingItemsSkipsShardingItemWhoseFenceIsWrittenMeanwhile() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        fences.put("sharding/0/fence", "3:127.0.0.2@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn("3");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("3");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null);
        when(executionService.hasRunningItems(Collections.singletonList(0))).thenAnswer(invocation -> {
            fences.put("sharding/0/fence", "4:127.0.0.3@-@0");
            return false;
        });
        assertTrue(shardingService.takeBackShardingItems(Collections.singletonList(0), "127.0.0.1@-@0").isEmpty());
        assertThat(fences.get("sharding/0/fence"), is("4:127.0.0.3@-@0"));
    }
    
    @Test
    void assertIsNotAssignedWithoutFenceWhenFenceIsNotLeftBehind() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("1");
        assertFalse(shardingService.isAssignedWithoutFence(0, "127.0.0.1@-@0", "127.0.0.1"));
    }
    
    @Test
    void assertIsAssignedWithoutFenceByInstanceNodeOrRotation() {
        // The instance node is there without the marker.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn(null);
        when(jobNodeStorage.isJobNodeExisted("sharding/0/instance")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.1@-@0");
        // A job instance which has claimed the item for failover has written its fence, unless it is of a version without fences, which this one is not.
        lenient().when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn("127.0.0.2@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("127.0.0.3");
        assertTrue(shardingService.isAssignedWithoutFence(0, "127.0.0.1@-@0", "127.0.0.9"));
        assertFalse(shardingService.isAssignedWithoutFence(0, "127.0.0.2@-@0", "127.0.0.9"));
        assertTrue(shardingService.isAssignedWithoutFence(0, "127.0.0.3@-@0", "127.0.0.3"));
        assertFalse(shardingService.isAssignedWithoutFence(0, "127.0.0.4@-@0", "127.0.0.4"));
        assertFalse(shardingService.isAssignedWithoutFence(0, "127.0.0.4@-@0", null));
    }
    
    @Test
    void assertShardingWritesMarkerWithoutTokenForShardingItemBeyondShardingTotalCount() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(jobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Collections.singletonList("0"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        JobShardingStrategy jobShardingStrategy = mock(JobShardingStrategy.class);
        when(jobShardingStrategy.sharding(Collections.singletonList(jobInstance), "test_job", 1)).thenReturn(Collections.singletonMap(jobInstance, Arrays.asList(0, 1)));
        try (MockedStatic<TypedSPILoader> typedSPILoader = mockStatic(TypedSPILoader.class)) {
            typedSPILoader.when(() -> TypedSPILoader.getService(JobShardingStrategy.class, null)).thenReturn(jobShardingStrategy);
            shardingService.shardingIfNecessary();
        }
        verify(jobNodeStorage).executeInTransactionStrict(shardingResultCaptor.capture());
        // A sharding strategy may return a sharding item which the job does not have, which has no fence.
        assertThat(describe(shardingResultCaptor.getValue()), is(Arrays.asList("ADD /test_job/sharding/0/instance 127.0.0.1@-@0", "ADD /test_job/sharding/0/instance/fenced 1",
                "ADD /test_job/sharding/1/instance 127.0.0.1@-@0", "ADD /test_job/sharding/1/instance/fenced ", "DELETE /test_job/leader/sharding/necessary")));
    }
    
    @Test
    void assertShardingReplacesFencesReadBeforeTakingTokenAndBeforeResettingItems() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenReturn("3");
        fences.put("sharding/0/fence", "3:127.0.0.2@-@0");
        shardingService.shardingIfNecessary();
        InOrder inOrder = inOrder(jobNodeStorage);
        // The token is increased after the fences are read.
        inOrder.verify(jobNodeStorage).getJobNodeDataDirectly("sharding/1/fence");
        inOrder.verify(jobNodeStorage).compareAndSetJobNode(ShardingNode.FENCING_TOKEN, "3", 4L, false);
        inOrder.verify(jobNodeStorage).compareAndSetJobNode("sharding/0/fence", "3:127.0.0.2@-@0", "4:127.0.0.1@-@0", false);
        inOrder.verify(jobNodeStorage).compareAndSetJobNode("sharding/1/fence", null, "4:127.0.0.1@-@0", false);
        // The instance nodes are removed once the fences are replaced.
        inOrder.verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/instance");
        inOrder.verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, never()).removeJobNodeIfExisted("sharding/0/fence");
    }
    
    @Test
    void assertShardingIsLeftToNextFireWhenFenceIsWrittenSinceItWasRead() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        // A failover has assigned sharding item 1 since its fence was read.
        doReturn(false).when(jobNodeStorage).compareAndSetJobNode("sharding/1/fence", null, "1:127.0.0.1@-@0", false);
        List<String> warnings = collectWarnings(shardingService::shardingIfNecessary);
        assertThat(warnings, is(Collections.singletonList("Job 'test_job' is not sharded now, as the fence of sharding item '1' has been written since it was read. "
                + "It is sharded again at its next fire.")));
        verifyFencesCreated("1:127.0.0.1@-@0", 0, 1);
        verify(jobNodeStorage, never()).compareAndSetJobNode(eq("sharding/2/fence"), any(), any(), eq(false));
        // Neither the instance nodes are removed nor the transaction runs, and the next fire shards again. The sharding flag is set again, as the sharding result which another
        // leader has written meanwhile may have removed it.
        verify(jobNodeStorage, never()).removeJobNodeIfExisted("sharding/0/instance");
        verify(jobNodeStorage, never()).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertFenceGetsLargerTokensOnlyWhenFailoverReplacesFenceBeforeShardingReadsFences() {
        // The fence of sharding item 1 has the token 3, which a failover replaces by 4 while the sharding reads the fence of sharding item 0. The sharding reads 4 and takes the token 5.
        verifyFenceTokensOfShardingItem("read sharding/0/fence", "3:127.0.0.1@-@0", 1, 3L, 4L, 5L, 6L);
    }
    
    @Test
    void assertFenceGetsLargerTokensOnlyWhenFailoverClaimsShardingItemWhileShardingIncreasesToken() {
        // The failover creates the fence with the token 2 while the sharding takes the token 1, which it must not write over it.
        verifyFenceTokensOfShardingItem(ShardingNode.FENCING_TOKEN, null, 0, 2L, 3L);
    }
    
    @Test
    void assertFenceGetsLargerTokensOnlyWhenFailoverReplacesFenceWhileShardingIncreasesToken() {
        // The sharding reads the fence with the token 3 and takes the token 4, while the failover replaces the fence by one with the token 5, which the sharding must not write over.
        verifyFenceTokensOfShardingItem(ShardingNode.FENCING_TOKEN, "3:127.0.0.1@-@0", 0, 3L, 5L, 6L);
    }
    
    @Test
    void assertFenceGetsLargerTokensOnlyWhenFailoverClaimsShardingItemAfterShardingHasWrittenItsFence() {
        // The failover replaces the fence which the sharding has written with the token 1 by one with the token 2. The sharding finds that out and shards again at once, with the token 3.
        verifyFenceTokensOfShardingItem("sharding/1/fence", null, 2, 1L, 2L, 3L, 4L);
    }
    
    @Test
    void assertShardingAgainWhenFenceIsClaimedWhileSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").monitorExecution(false).build());
        AtomicInteger token = new AtomicInteger();
        when(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN)).thenAnswer(invocation -> 0 == token.get() ? null : String.valueOf(token.get()));
        when(jobNodeStorage.compareAndSetJobNode(eq(ShardingNode.FENCING_TOKEN), any(), any(), eq(false))).thenAnswer(invocation -> {
            token.set(invocation.<Long>getArgument(2).intValue());
            return true;
        });
        // A failover claims sharding item 1 as the sharding result is written, which the first sharding finds out when it reads the fences back. The second one finds them as it wrote them.
        AtomicBoolean claimed = new AtomicBoolean();
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenAnswer(invocation -> {
            if (!claimed.getAndSet(true)) {
                fences.put("sharding/1/fence", token.incrementAndGet() + ":127.0.0.2@-@0");
            }
            return true;
        });
        shardingService.shardingIfNecessary();
        // The second sharding takes a token which is larger than the one of the claim.
        assertThat(fences.get("sharding/1/fence"), is("3:127.0.0.1@-@0"));
        verify(jobNodeStorage, times(2)).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, times(1)).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage, times(2)).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingAgainStopsWhenFenceIsWrittenByOtherAndLeaderIsLost() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true, false);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenAnswer(invocation -> {
            fences.put("sharding/0/fence", "2:127.0.0.2@-@0");
            return true;
        });
        shardingService.shardingIfNecessary();
        // The sharding flag is set again for the new leader, which has written the fence.
        verify(jobNodeStorage, times(1)).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, times(1)).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingStopsShardingAgainAfterMaximumRoundsWhenFenceIsWrittenByOtherEachTime() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenAnswer(invocation -> {
            fences.put("sharding/1/fence", "9:127.0.0.9@-@0");
            return true;
        });
        List<String> warnings = collectWarnings(shardingService::shardingIfNecessary);
        assertThat(warnings.size(), is(1));
        assertTrue(warnings.get(0).contains("is not sharded again at once"));
        assertTrue(warnings.get(0).contains("the fences or the instance nodes of its sharding items have been written by another sharding, by a failover or by the rotation, or cannot be read"));
        verify(jobNodeStorage, times(3)).executeInTransactionStrict(any(List.class));
        // The sharding flag is set after each round, also after the last one, which leaves the sharding to the next fire.
        verify(jobNodeStorage, times(3)).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    // Two leaders shard at the same time, as one of them has lost the election and has not noticed it. The registry center is modelled by its nodes, and a transaction adds its
    // nodes over the ones which exist. The new leader writes its whole sharding result after the first one has written its fences and before it has added its instance nodes, so
    // that the fences are the ones of the new leader, and the instance nodes the ones of the first one. The first one finds that out, and sets the sharding flag, which the new
    // leader has removed, so that the job is sharded again, as no job instance would run a sharding item whose fence and whose instance node name different job instances.
    @Test
    void assertShardingFlagIsSetAgainWhenOtherLeaderWritesShardingResultWhileSharding() {
        Map<String, String> nodes = new HashMap<>();
        nodes.put(ShardingNode.NECESSARY, "");
        AtomicBoolean otherLeaderSharding = new AtomicBoolean();
        JobInstance first = new JobInstance("127.0.0.1@-@0");
        JobInstance second = new JobInstance("127.0.0.2@-@0");
        // The new leader reads the job instances in another order, which gives another sharding result for the same job instances.
        when(instanceService.getAvailableJobInstances()).thenAnswer(invocation -> otherLeaderSharding.get() ? Arrays.asList(second, first) : Arrays.asList(first, second));
        when(leaderService.isLeaderUntilBlock()).thenReturn(true, true, false);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1"));
        when(jobNodeStorage.isJobNodeExisted(anyString())).thenAnswer(invocation -> nodes.containsKey(invocation.<String>getArgument(0)));
        when(jobNodeStorage.getJobNodeDataDirectly(anyString())).thenAnswer(invocation -> nodes.get(invocation.<String>getArgument(0)));
        doAnswer(invocation -> {
            nodes.putIfAbsent(invocation.getArgument(0), "");
            return null;
        }).when(jobNodeStorage).createJobNodeIfNeeded(anyString());
        doAnswer(invocation -> {
            nodes.remove(invocation.<String>getArgument(0));
            return null;
        }).when(jobNodeStorage).removeJobNodeIfExisted(anyString());
        when(jobNodeStorage.compareAndSetJobNode(anyString(), any(), any(), eq(false))).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            if (!Objects.equals(invocation.<String>getArgument(1), nodes.get(key))) {
                return false;
            }
            nodes.put(key, invocation.getArgument(2).toString());
            return true;
        });
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenAnswer(invocation -> {
            if (!otherLeaderSharding.getAndSet(true)) {
                shardingService.shardingIfNecessary();
            }
            for (TransactionOperation each : invocation.<List<TransactionOperation>>getArgument(0)) {
                String key = each.getKey().substring("/test_job/".length());
                if (TransactionOperation.Type.ADD == each.getType()) {
                    nodes.put(key, each.getValue());
                } else {
                    nodes.remove(key);
                }
            }
            return true;
        });
        shardingService.shardingIfNecessary();
        assertThat(nodes.get("sharding/0/instance"), is("127.0.0.1@-@0"));
        assertThat(nodes.get("sharding/0/fence"), is("2:127.0.0.2@-@0"));
        assertTrue(nodes.containsKey(ShardingNode.NECESSARY));
    }
    
    // On a registry center which runs the operations of a transaction one by one, another leader can write its instance node between the ones of this one, and remove the sharding
    // flag which it has set, as this transaction removes the flag last. Only the instance node tells then.
    @Test
    void assertShardingAgainWhenInstanceNodeIsWrittenByOtherLeaderWhileSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true, false);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").monitorExecution(false).build());
        Map<String, String> instanceNodes = new HashMap<>();
        when(jobNodeStorage.getJobNodeDataDirectly(argThat(node -> null != node && node.endsWith("/instance")))).thenAnswer(invocation -> instanceNodes.get(invocation.<String>getArgument(0)));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenAnswer(invocation -> {
            instanceNodes.put("sharding/0/instance", "127.0.0.1@-@0");
            instanceNodes.put("sharding/1/instance", "127.0.0.2@-@0");
            return true;
        });
        shardingService.shardingIfNecessary();
        // The sharding flag is set again for the new leader.
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage, times(1)).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithJobLabelReplacesFencesByFencesWithoutJobInstance() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").failover(true).build());
        fences.put("sharding/0/fence", "3:127.0.0.9@-@0");
        fences.put("sharding/1/fence", "3:");
        // No available job instance can run the job, so the execution of a failover is fenced too.
        lenient().when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(true);
        shardingService.shardingIfNecessary();
        // Only the fence which names a job instance is replaced, by one which names none, so that the executions of that job instance are fenced.
        assertThat(fences.get("sharding/0/fence"), is("1:"));
        assertThat(fences.get("sharding/1/fence"), is("3:"));
        assertFalse(fences.containsKey("sharding/2/fence"));
    }
    
    @Test
    void assertShardingKeepsFenceOfShardingItemWhichIsBeingFailedOver() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        lenient().when(jobNodeStorage.isJobNodeExisted("sharding/1/failover")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").monitorExecution(false).failover(true).build());
        when(jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)).thenReturn(Arrays.asList("0", "1"));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        fences.put("sharding/1/fence", "3:127.0.0.2@-@0");
        shardingService.shardingIfNecessary();
        // The job instance which is failing the item over keeps the fence, so that the failover runs on. The item is assigned all the same, with a marker without a token.
        assertThat(fences.get("sharding/1/fence"), is("3:127.0.0.2@-@0"));
        verify(jobNodeStorage).executeInTransactionStrict(shardingResultCaptor.capture());
        assertThat(describe(shardingResultCaptor.getValue()), is(Arrays.asList("ADD /test_job/sharding/0/instance 127.0.0.1@-@0", "ADD /test_job/sharding/0/instance/fenced 1",
                "ADD /test_job/sharding/1/instance 127.0.0.1@-@0", "ADD /test_job/sharding/1/instance/fenced ", "DELETE /test_job/leader/sharding/necessary")));
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingWithoutJobInstanceWithJobLabelDoesNotIncreaseTokenWhenNoFenceNamesJobInstance() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").build());
        fences.put("sharding/0/fence", "3:");
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, never()).compareAndSetJobNode(eq(ShardingNode.FENCING_TOKEN), any(), any(), eq(false));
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
        // The sharding flag is not removed by the transaction which has failed, but it may have been removed by the sharding result which another leader has written meanwhile.
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingClearsProcessingNodeWhenShardingFails() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenThrow(new IllegalStateException("The registry center is not available."));
        assertThrows(IllegalStateException.class, shardingService::shardingIfNecessary);
        verify(jobNodeStorage).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingClearsProcessingNodeWhenFillingItFails() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        // The registry center may report a failure for a change which it has applied.
        doThrow(new IllegalStateException("The registry center is not available.")).when(jobNodeStorage).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        assertThrows(IllegalStateException.class, shardingService::shardingIfNecessary);
        verify(jobNodeStorage).removeJobNodeIfExisted(ShardingNode.PROCESSING);
        verify(jobNodeStorage, never()).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertShardingRemovesProcessingNodeAfterShardingResultIsWritten() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        inOrder.verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
        inOrder.verify(jobNodeStorage).removeJobNodeIfExisted(ShardingNode.PROCESSING);
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingAgainKeepsProcessingNodeUntilShardingResultIsUpToDate() {
        JobInstance firstJobInstance = new JobInstance("127.0.0.1@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(firstJobInstance), Arrays.asList(firstJobInstance, new JobInstance("127.0.0.2@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        // The processing flag is not removed between the two rounds, and the sharding flag is set again before the processing flag is filled again,
        // so that a job instance which waits for the sharding to complete finds one of them at any time.
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        inOrder.verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
        inOrder.verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
        inOrder.verify(jobNodeStorage).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        inOrder.verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
        inOrder.verify(jobNodeStorage).removeJobNodeIfExisted(ShardingNode.PROCESSING);
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingStopsShardingAgainAfterMaximumRounds() {
        AtomicInteger reads = new AtomicInteger();
        // The job instances are read at the beginning of each round, and after its sharding result is written. One more job instance is online at each read,
        // so that the sharding result is outdated whenever it has been written.
        when(instanceService.getAvailableJobInstances()).thenAnswer(invocation -> createJobInstances(reads.incrementAndGet()));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        List<String> warnings = collectWarnings(shardingService::shardingIfNecessary);
        assertThat(warnings.size(), is(1));
        assertThat(actual.size(), is(3));
        assertTrue(warnings.get(0).contains("is not sharded again at once"));
        assertThat(reads.get(), is(6));
        // The sharding flag is set after each round, also after the last one, which leaves the sharding to the next fire.
        verify(jobNodeStorage, times(3)).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage, times(3)).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingAgainStopsWhenLeaderIsLostWhileSharding() {
        JobInstance firstJobInstance = new JobInstance("127.0.0.1@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(firstJobInstance), Arrays.asList(firstJobInstance, new JobInstance("127.0.0.2@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true, false);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        // The sharding flag is left for the new leader.
        assertThat(actual.size(), is(1));
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage, times(1)).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingAgainStopsWhenNoJobInstanceIsAvailableWhileSharding() {
        JobInstance firstJobInstance = new JobInstance("127.0.0.1@-@0");
        JobInstance secondJobInstance = new JobInstance("127.0.0.2@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(firstJobInstance), Arrays.asList(firstJobInstance, secondJobInstance), Collections.emptyList());
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(1));
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingAgainStopsWhenTransactionFailsWhileShardingAgain() {
        // The job instances are read at the beginning of the first round, after its sharding result is written, and at the beginning of the second round.
        // A fourth read, which the second round would make to find out whether its sharding result is outdated, would find one more job instance.
        when(instanceService.getAvailableJobInstances()).thenReturn(createJobInstances(1), createJobInstances(2), createJobInstances(2), createJobInstances(3));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true, false);
        shardingService.shardingIfNecessary();
        // The sharding flag is set again by the first round, and again by the round whose transaction has failed, which leaves the sharding to the next fire.
        verify(instanceService, times(3)).getAvailableJobInstances();
        verify(jobNodeStorage, times(2)).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, times(2)).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertNotShardingWhenJobConfigurationIsRemovedBeforeSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenThrow(new JobConfigurationException("JobConfiguration was not found."));
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, never()).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(ShardingNode.PROCESSING);
        verify(jobNodeStorage, never()).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertNotShardingWhenJobConfigurationIsRemovedAfterWaitingForRunningItems() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build();
        when(configService.load(false)).thenReturn(jobConfig).thenThrow(new JobConfigurationException("JobConfiguration was not found."));
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, never()).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        verify(jobNodeStorage, never()).executeInTransactionStrict(any(List.class));
    }
    
    @Test
    void assertShardingAgainStopsWhenJobConfigurationIsRemovedWhileSharding() {
        JobInstance firstJobInstance = new JobInstance("127.0.0.1@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(firstJobInstance), Arrays.asList(firstJobInstance, new JobInstance("127.0.0.2@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build();
        // The job configuration is read twice before the sharding result is written, and once after it, to find out whether the sharding result is outdated.
        when(configService.load(false)).thenReturn(jobConfig, jobConfig, jobConfig).thenThrow(new JobConfigurationException("JobConfiguration was not found."));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage, times(1)).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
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
        // The processing node is there while the instance nodes are removed, so that a marker which is removed before its instance node is not taken for a missing one.
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        inOrder.verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/instance");
        inOrder.verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/instance");
        inOrder.verify(jobNodeStorage).removeJobNodeIfExisted("sharding/2/instance");
        inOrder.verify(jobNodeStorage).removeJobNodeIfExisted(ShardingNode.PROCESSING);
        verify(jobNodeStorage, times(0)).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted(ShardingNode.NECESSARY);
        // The sharding items which wait for their failover, or are being failed over, do so for a job instance with the label.
        verifyFailoverStateIsKept(3);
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
        List<JobInstance> withGrayJobInstance = Arrays.asList(blueJobInstance, grayJobInstance);
        // The leader which shards reads the job instances twice: at the beginning, and after the sharding result is written.
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(blueJobInstance), withGrayJobInstance, withGrayJobInstance, Collections.singletonList(blueJobInstance));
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
        List<JobInstance> withGrayJobInstance = Arrays.asList(blueJobInstance, grayJobInstance);
        // The job instances are read once by a call which does not shard, and twice by the one which does, which reads them again after the sharding result is written.
        when(instanceService.getAvailableJobInstances()).thenReturn(withoutGrayJobInstance, withoutGrayJobInstance, withGrayJobInstance, withGrayJobInstance, withoutGrayJobInstance);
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
    void assertShardingAgainWhenJobInstanceIsOnlineWhileSharding() {
        JobInstance shardedJobInstance = new JobInstance("127.0.0.1@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(shardedJobInstance), Arrays.asList(shardedJobInstance, new JobInstance("127.0.0.2@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(2));
        assertThat(getAssignedJobInstanceIds(actual.get(0)), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.1@-@0")));
        assertThat(getAssignedJobInstanceIds(actual.get(1)), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.2@-@0")));
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingAgainWhenJobInstanceIsOfflineWhileSharding() {
        JobInstance remainingJobInstance = new JobInstance("127.0.0.1@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(remainingJobInstance, new JobInstance("127.0.0.2@-@0")), Collections.singletonList(remainingJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(2));
        assertThat(getAssignedJobInstanceIds(actual.get(0)), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.2@-@0")));
        assertThat(getAssignedJobInstanceIds(actual.get(1)), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.1@-@0")));
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingAgainWhenJobInstanceIsOnlineWhileShardingAgain() {
        JobInstance firstJobInstance = new JobInstance("127.0.0.1@-@0");
        JobInstance secondJobInstance = new JobInstance("127.0.0.2@-@0");
        JobInstance thirdJobInstance = new JobInstance("127.0.0.3@-@0");
        // The job instances are read at the beginning of each round, and after its sharding result is written.
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(firstJobInstance), Arrays.asList(firstJobInstance, secondJobInstance),
                Arrays.asList(firstJobInstance, secondJobInstance), Arrays.asList(firstJobInstance, secondJobInstance, thirdJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(3));
        assertThat(getAssignedJobInstanceIds(actual.get(2)), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.2@-@0", "127.0.0.3@-@0")));
        verify(jobNodeStorage, times(2)).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingAgainWhenShardingTotalCountIsChangedWhileSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration shardedJobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build();
        // The job configuration is read twice before it is sharded, and once after the sharding result is written.
        when(configService.load(false)).thenReturn(shardedJobConfig, shardedJobConfig, JobConfiguration.newBuilder("test_job", 5).cron("0/1 * * * * ?").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(2));
        assertThat(getAssignedJobInstanceIds(actual.get(0)).size(), is(3));
        assertThat(getAssignedJobInstanceIds(actual.get(1)).size(), is(5));
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingAgainWhenShardingTotalCountIsChangedWhileShardingAndJobIsShardedStatically() {
        JobInstance shardedJobInstance = new JobInstance("127.0.0.1@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(shardedJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration shardedJobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").staticSharding(true).build();
        when(configService.load(false)).thenReturn(shardedJobConfig, shardedJobConfig, JobConfiguration.newBuilder("test_job", 5).cron("0/1 * * * * ?").staticSharding(true).build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(2));
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingAgainWhenJobLabelIsChangedWhileSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration shardedJobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").build();
        when(configService.load(false)).thenReturn(shardedJobConfig, shardedJobConfig, JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("green").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        // The job instance does not have the new label, so the second round only clears the sharding info.
        assertThat(actual.size(), is(1));
        verify(jobNodeStorage, times(2)).removeJobNodeIfExisted("sharding/0/instance");
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingAgainWhenJobInstanceWithJobLabelIsOnlineWhileSharding() {
        JobInstance shardedJobInstance = new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1");
        JobInstance newJobInstance = new JobInstance("127.0.0.2@-@0", "gray", "127.0.0.2");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(shardedJobInstance), Arrays.asList(shardedJobInstance, newJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").label("gray").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(2));
        assertThat(getAssignedJobInstanceIds(actual.get(1)), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.2@-@0")));
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertNotShardingAgainWhenJobInstanceWithoutJobLabelIsOnlineWhileSharding() {
        JobInstance shardedJobInstance = new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1");
        JobInstance otherJobInstance = new JobInstance("127.0.0.2@-@0", "blue", "127.0.0.2");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(shardedJobInstance), Arrays.asList(shardedJobInstance, otherJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").label("gray").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(1));
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertNotShardingAgainWhenJobInstanceIsOnlineWhileShardingAndJobIsShardedStatically() {
        JobInstance shardedJobInstance = new JobInstance("127.0.0.1@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(shardedJobInstance), Arrays.asList(shardedJobInstance, new JobInstance("127.0.0.2@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").staticSharding(true).build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(1));
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingAgainWhenJobLabelIsChangedWhileShardingAndJobIsShardedStatically() {
        JobInstance shardedJobInstance = new JobInstance("127.0.0.1@-@0", "gray, green", "127.0.0.1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(shardedJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration shardedJobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("gray").staticSharding(true).build();
        when(configService.load(false)).thenReturn(shardedJobConfig, shardedJobConfig, JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("green").staticSharding(true).build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(2));
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertNotShardingAgainWhenFinishedJobInstanceIsOfflineWhileSharding() {
        JobInstance remainingJobInstance = new JobInstance("127.0.0.1@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(remainingJobInstance, new JobInstance("127.0.0.2@-@0")), Collections.singletonList(remainingJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build();
        when(configService.load(false)).thenReturn(jobConfig);
        // The job instance has executed the last fire of the CRON expression, so it keeps its sharding items when it leaves, as the listeners do not reshard for it.
        lenient().when(jobNodeStorage.isJobNodeExisted("leader/sharding/finished/127.0.0.2@-@0")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("leader/sharding/finished/127.0.0.2@-@0")).thenReturn("0/1 * * * * ?");
        when(configService.load(true)).thenReturn(jobConfig);
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(1));
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/sharding/necessary");
        verify(jobNodeStorage, times(1)).removeJobNodeIfExisted(ShardingNode.PROCESSING);
    }
    
    @Test
    void assertShardingAgainWhenFinishedJobInstanceIsOfflineAndJobInstanceIsOnlineWhileSharding() {
        JobInstance remainingJobInstance = new JobInstance("127.0.0.1@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(remainingJobInstance, new JobInstance("127.0.0.2@-@0")),
                Arrays.asList(remainingJobInstance, new JobInstance("127.0.0.3@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build());
        List<List<TransactionOperation>> actual = captureTransactions();
        shardingService.shardingIfNecessary();
        assertThat(actual.size(), is(2));
        assertThat(getAssignedJobInstanceIds(actual.get(1)), is(createExpectedAssignment("127.0.0.1@-@0", "127.0.0.3@-@0")));
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingDoesNotSetFlagAgainWhenNothingIsChangedWhileSharding() {
        JobInstance firstJobInstance = new JobInstance("127.0.0.1@-@0");
        JobInstance secondJobInstance = new JobInstance("127.0.0.2@-@0");
        // The job instances are the same in another order, and the label of the job only differs in whitespace.
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(firstJobInstance, secondJobInstance), Arrays.asList(secondJobInstance, firstJobInstance));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration shardedJobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build();
        when(configService.load(false)).thenReturn(shardedJobConfig, shardedJobConfig, JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label(" ").build());
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingDoesNotSetFlagAgainWhenJobConfigurationIsRemovedWhileSharding() {
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        JobConfiguration shardedJobConfig = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build();
        when(configService.load(false)).thenReturn(shardedJobConfig, shardedJobConfig).thenThrow(new JobConfigurationException("JobConfiguration was not found."));
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
        shardingService.shardingIfNecessary();
        verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/sharding/necessary");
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
    }
    
    @Test
    void assertGetLocalShardingItemsWhenJobIsShutdownWhileServerIsChecked() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(serverService.isAvailableServer("127.0.0.1")).thenAnswer(invocation -> {
            JobRegistry.getInstance().shutdown("test_job");
            return true;
        });
        // The shutdown of the job removes its instance node.
        String jobInstanceData = "jobInstanceId: 127.0.0.1@-@0\nserverIp: 127.0.0.1\n";
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenAnswer(invocation -> JobRegistry.getInstance().isShutdown("test_job") ? null : jobInstanceData);
        assertThat(shardingService.getLocalShardingItems(), is(Collections.<Integer>emptyList()));
        assertTrue(JobRegistry.getInstance().isShutdown("test_job"));
    }
    
    @Test
    void assertGetShardingItemsWhenJobInstanceIsRemoved() {
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn(null);
        assertThat(shardingService.getShardingItems("127.0.0.1@-@0"), is(Collections.<Integer>emptyList()));
        verifyNoInteractions(serverService);
    }
    
    @Test
    void assertGetShardingItemsWhenDataOfJobInstanceIsEmpty() {
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn("");
        assertThat(shardingService.getShardingItems("127.0.0.1@-@0"), is(Collections.<Integer>emptyList()));
        verifyNoInteractions(serverService);
    }
    
    @Test
    void assertGetLocalShardingItemsWhenJobIsShutdownAfterItWasChecked() {
        JobRegistry jobRegistry = mock(JobRegistry.class);
        when(jobRegistry.isShutdown("test_job")).thenReturn(false);
        try (MockedStatic<JobRegistry> mocked = mockStatic(JobRegistry.class)) {
            mocked.when(JobRegistry::getInstance).thenReturn(jobRegistry);
            assertThat(shardingService.getLocalShardingItems(), is(Collections.<Integer>emptyList()));
        }
        verifyNoInteractions(serverService);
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
    void assertIsAssignedTo() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.1@-@0");
        assertTrue(shardingService.isAssignedTo(0, "127.0.0.1@-@0"));
        assertFalse(shardingService.isAssignedTo(0, "127.0.0.1@-@1"));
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
    }
    
    // The registry center is modelled by its nodes, and a transaction adds its nodes over the ones which exist, as the registry centers which do not fail it do. A failover claims
    // sharding item 1 once, when the sharding writes the node claimAt, or reads it if claimAt begins with "read ": it replaces the fence which it has read, or creates one where
    // there is none, with a token which it increases,
    // as FailoverService does. The tokens of the fence of the sharding item must only grow, as the executions which carry a smaller token are the ones of assignments which are replaced.
    private void verifyFenceTokensOfShardingItem(final String claimAt, final String fenceBefore, final int transactionsOfFirstSharding, final Long... expectedTokens) {
        Map<String, String> nodes = new HashMap<>();
        List<Long> tokensOfShardingItem = new ArrayList<>();
        final AtomicBoolean claimed = new AtomicBoolean();
        final AtomicInteger transactions = new AtomicInteger();
        if (null != fenceBefore) {
            writeNode(nodes, tokensOfShardingItem, "sharding/1/fence", fenceBefore);
            nodes.put(ShardingNode.FENCING_TOKEN, fenceBefore.split(":")[0]);
        }
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(jobNodeStorage.isJobNodeExisted("leader/sharding/necessary")).thenReturn(true);
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").monitorExecution(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly(anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            claimFenceOnce(nodes, claimed, claimAt, "read " + key);
            return nodes.get(key);
        });
        when(jobNodeStorage.compareAndSetJobNode(anyString(), any(), any(), eq(false))).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            if (!Objects.equals(invocation.<String>getArgument(1), nodes.get(key))) {
                return false;
            }
            writeNode(nodes, tokensOfShardingItem, key, invocation.getArgument(2).toString());
            claimFenceOnce(nodes, claimed, claimAt, key);
            return true;
        });
        doAnswer(invocation -> {
            String key = invocation.getArgument(0);
            nodes.remove(key);
            return null;
        }).when(jobNodeStorage).removeJobNodeIfExisted(anyString());
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenAnswer(invocation -> {
            transactions.incrementAndGet();
            for (TransactionOperation each : invocation.<List<TransactionOperation>>getArgument(0)) {
                if (TransactionOperation.Type.ADD == each.getType()) {
                    writeNode(nodes, tokensOfShardingItem, each.getKey().substring("/test_job/".length()), each.getValue());
                }
            }
            return true;
        });
        shardingService.shardingIfNecessary();
        assertThat(transactions.get(), is(transactionsOfFirstSharding));
        shardingService.shardingIfNecessary();
        assertThat(transactions.get(), is(transactionsOfFirstSharding + 1));
        assertThat(tokensOfShardingItem, is(Arrays.asList(expectedTokens)));
    }
    
    private void writeNode(final Map<String, String> nodes, final List<Long> tokensOfShardingItem, final String key, final String value) {
        nodes.put(key, value);
        if ("sharding/1/fence".equals(key)) {
            tokensOfShardingItem.add(Long.parseLong(value.split(":")[0]));
        }
    }
    
    private void claimFenceOnce(final Map<String, String> nodes, final AtomicBoolean claimed, final String claimAt, final String key) {
        if (claimAt.equals(key) && !claimed.getAndSet(true)) {
            long fencingToken = shardingService.increaseFencingToken();
            jobNodeStorage.compareAndSetJobNode("sharding/1/fence", nodes.get("sharding/1/fence"), fencingToken + ":127.0.0.2@-@0", false);
        }
    }
    
    private void verifyFailoverStateIsKept(final int shardingTotalCount) {
        for (int i = 0; i < shardingTotalCount; i++) {
            verify(jobNodeStorage, never()).removeJobNodeIfExisted("leader/failover/items/" + i);
            verify(jobNodeStorage, never()).removeJobNodeIfExisted("sharding/" + i + "/failover");
            verify(jobNodeStorage, never()).removeJobNodeIfExisted("sharding/" + i + "/failovering");
        }
    }
    
    private void verifyFencesCreated(final String fence, final int... shardingItems) {
        for (int each : shardingItems) {
            verify(jobNodeStorage).compareAndSetJobNode("sharding/" + each + "/fence", null, fence, false);
        }
    }
    
    private List<JobInstance> createJobInstances(final int count) {
        List<JobInstance> result = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            result.add(new JobInstance("127.0.0." + i + "@-@0", null, "127.0.0." + i));
        }
        return result;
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
    
    private List<List<TransactionOperation>> captureTransactions() {
        List<List<TransactionOperation>> result = new ArrayList<>();
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenAnswer(invocation -> {
            result.add(new ArrayList<TransactionOperation>(invocation.getArgument(0)));
            return true;
        });
        return result;
    }
    
    private Map<Integer, String> getAssignedJobInstanceIds(final List<TransactionOperation> transactionOperations) {
        Map<Integer, String> result = new TreeMap<>();
        for (TransactionOperation each : transactionOperations) {
            if (TransactionOperation.Type.ADD == each.getType() && each.getKey().endsWith("/instance")) {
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
