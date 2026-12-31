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

package org.apache.shardingsphere.elasticjob.kernel.internal.failover;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FailoverServiceTest {
    
    // The character is not written as an escape sequence, which the code style does not allow.
    private static final String NON_BREAKING_SPACE = String.valueOf((char) 0x00A0);
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private JobScheduleController jobScheduleController;
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private ShardingService shardingService;
    
    @Mock
    private ConfigurationService configService;
    
    private final FailoverService failoverService = new FailoverService(null, "test_job");
    
    @BeforeEach
    void setUp() {
        ReflectionUtils.setFieldValue(failoverService, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(failoverService, "shardingService", shardingService);
        ReflectionUtils.setFieldValue(failoverService, "jobName", "test_job");
        ReflectionUtils.setFieldValue(failoverService, "configService", configService);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertFailoverIfNoneClaimedDoesNotTakeLeaderLatchWhenNoItemWaits() {
        // Only the lack of a waiting item keeps the job instance from taking the latch: the job is not running, and it has no label.
        JobRegistry.getInstance().setJobRunning("test_job", false);
        lenient().when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 2).build());
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Collections.emptyList());
        failoverService.failoverIfNoneClaimed();
        verify(jobNodeStorage, never()).executeInLeader(anyString(), any(LeaderExecutionCallback.class));
    }
    
    private void runLeaderCallbacksInline() {
        doAnswer(invocation -> {
            invocation.<LeaderExecutionCallback>getArgument(1).execute();
            return null;
        }).when(jobNodeStorage).executeInLeader(eq("leader/failover/latch"), ArgumentMatchers.<LeaderExecutionCallback>any());
    }
    
    @Test
    void assertSetCrashedFailoverFlagWhenItemIsAssigned() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(true);
        failoverService.setCrashedFailoverFlag(0, "127.0.0.1@-@0");
        verify(jobNodeStorage).isJobNodeExisted("sharding/0/failover");
        verify(jobNodeStorage, times(0)).createJobNodeIfNeeded("leader/failover/items/0");
        verify(jobNodeStorage, times(0)).removeJobNodeIfEquals(anyString(), anyString());
    }
    
    @Test
    void assertSetCrashedFailoverFlagWhenItemIsNotAssigned() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/running")).thenReturn("127.0.0.1@-@0");
        failoverService.setCrashedFailoverFlag(0, "127.0.0.1@-@0");
        verify(jobNodeStorage).executeInLeader(eq("leader/failover/latch"), ArgumentMatchers.<LeaderExecutionCallback>any());
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).createJobNodeIfNeeded("leader/failover/items/0");
        inOrder.verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@0");
    }
    
    @Test
    void assertSetCrashedFailoverFlagWhenRunningNodeBelongsToOtherInstance() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/running")).thenReturn("127.0.0.1@-@2");
        failoverService.setCrashedFailoverFlag(0, "127.0.0.1@-@0");
        verify(jobNodeStorage, times(0)).createJobNodeIfNeeded("leader/failover/items/0");
        verify(jobNodeStorage, times(0)).removeJobNodeIfEquals(anyString(), anyString());
    }
    
    @Test
    void assertSetCrashedFailoverFlagWhenRunningNodeIsAbsent() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(false);
        failoverService.setCrashedFailoverFlag(0, "127.0.0.1@-@0");
        verify(jobNodeStorage, times(0)).createJobNodeIfNeeded("leader/failover/items/0");
        verify(jobNodeStorage, times(0)).removeJobNodeIfEquals(anyString(), anyString());
    }
    
    @Test
    void assertSetCrashedFailoverFlagOfFailoveringItemWhenItemIsFailoveringByCrashedInstance() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failovering")).thenReturn("127.0.0.1@-@0");
        failoverService.setCrashedFailoverFlagOfFailoveringItem(0, "127.0.0.1@-@0");
        verify(jobNodeStorage).executeInLeader(eq("leader/failover/latch"), ArgumentMatchers.<LeaderExecutionCallback>any());
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).createJobNodeIfNeeded("leader/failover/items/0");
        inOrder.verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@0");
    }
    
    @Test
    void assertSetCrashedFailoverFlagOfFailoveringItemWhenItemIsTakenOverByOtherInstance() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failovering")).thenReturn("127.0.0.1@-@2");
        failoverService.setCrashedFailoverFlagOfFailoveringItem(0, "127.0.0.1@-@0");
        verify(jobNodeStorage, times(0)).createJobNodeIfNeeded("leader/failover/items/0");
        verify(jobNodeStorage, times(0)).removeJobNodeIfEquals(anyString(), anyString());
    }
    
    @Test
    void assertSetCrashedFailoverFlagOfFailoveringItemWhenItemIsNotFailovering() {
        runLeaderCallbacksInline();
        failoverService.setCrashedFailoverFlagOfFailoveringItem(0, "127.0.0.1@-@0");
        verify(jobNodeStorage, times(0)).createJobNodeIfNeeded("leader/failover/items/0");
        verify(jobNodeStorage, times(0)).removeJobNodeIfEquals(anyString(), anyString());
    }
    
    @Test
    void assertRemoveRunningNodeOwnedBy() {
        runLeaderCallbacksInline();
        failoverService.removeRunningNodeOwnedBy(0, "127.0.0.1@-@0");
        verify(jobNodeStorage).executeInLeader(eq("leader/failover/latch"), ArgumentMatchers.<LeaderExecutionCallback>any());
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@0");
    }
    
    @Test
    void assertSetCrashedFailoverFlagDirectly() {
        failoverService.setCrashedFailoverFlagDirectly(0);
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/failover/items/0");
    }
    
    @Test
    void assertFailoverIfUnnecessaryWhenThereIsNoItem() {
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Collections.emptyList());
        failoverService.failoverIfNecessary();
        verify(jobNodeStorage).getJobNodeChildrenKeys("leader/failover/items");
        verify(jobNodeStorage, times(0)).executeInLeaderUnlessShutDownWhileUnavailable(eq("leader/failover/latch"), ArgumentMatchers.<FailoverService.FailoverLeaderExecutionCallback>any());
    }
    
    @Test
    void assertFailoverIfUnnecessaryWhenServerIsNotReady() {
        JobRegistry.getInstance().setJobRunning("test_job", true);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        failoverService.failoverIfNecessary();
        verify(jobNodeStorage).getJobNodeChildrenKeys("leader/failover/items");
        verify(jobNodeStorage, times(0)).executeInLeaderUnlessShutDownWhileUnavailable(eq("leader/failover/latch"), ArgumentMatchers.<FailoverService.FailoverLeaderExecutionCallback>any());
    }
    
    @Test
    void assertFailoverIfNecessary() {
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        failoverService.failoverIfNecessary();
        verify(jobNodeStorage).getJobNodeChildrenKeys("leader/failover/items");
        verify(jobNodeStorage).executeInLeaderUnlessShutDownWhileUnavailable(eq("leader/failover/latch"), ArgumentMatchers.<FailoverService.FailoverLeaderExecutionCallback>any());
        JobRegistry.getInstance().setJobRunning("test_job", false);
    }
    
    @Test
    void assertFailoverIfNoneClaimedClaimsWhenInstanceHasNoFailoverItem() {
        runLeaderCallbacksInline();
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Collections.singletonList("1"));
        when(jobNodeStorage.getJobNodeChildrenKeys("sharding")).thenReturn(Arrays.asList("0", "1"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 2).build());
        failoverService.failoverIfNoneClaimed();
        verify(jobScheduleController).assignExecution(any(Runnable.class));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertFailoverIfNoneClaimedDoesNotClaimAnotherItem() {
        runLeaderCallbacksInline();
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Collections.singletonList("1"));
        when(jobNodeStorage.getJobNodeChildrenKeys("sharding")).thenReturn(Arrays.asList("0", "1"));
        when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn("127.0.0.1@-@0");
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 2).build());
        failoverService.failoverIfNoneClaimed();
        verify(jobScheduleController, never()).assignExecution(any(Runnable.class));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertOfferFailoverItems() {
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.getJobNodeDataDirectly("leader/failover/items/0")).thenReturn("");
        when(jobNodeStorage.getJobNodeDataDirectly("leader/failover/items/1")).thenReturn("");
        // The sharding item 2 has been claimed meanwhile, so its flag is gone.
        when(jobNodeStorage.getJobNodeDataDirectly("leader/failover/items/2")).thenReturn(null);
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(true);
        failoverService.offerFailoverItems();
        verify(jobNodeStorage).compareAndSetJobNode(eq("leader/failover/items/1"), eq(""), any(), eq(false));
        verify(jobNodeStorage, never()).compareAndSetJobNode(eq("leader/failover/items/0"), any(), any(), eq(false));
        verify(jobNodeStorage, never()).compareAndSetJobNode(eq("leader/failover/items/2"), any(), any(), eq(false));
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackIfNotNecessary() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Collections.emptyList());
        failoverService.new FailoverLeaderExecutionCallback().execute();
        verify(jobScheduleController, times(0)).triggerJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertRearmFailoverItemIfOwnedHandsFailoverBackToItems() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn("127.0.0.1@-@0");
        failoverService.rearmFailoverItemIfOwned(0, "127.0.0.1@-@0");
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).createJobNodeIfNeeded("leader/failover/items/0");
        inOrder.verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/failover", "127.0.0.1@-@0");
        inOrder.verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/failovering", "127.0.0.1@-@0");
        // The failover is handed back whatever the fence of the item names, so the fence is not read.
        verifyNoInteractions(shardingService);
    }
    
    @Test
    void assertRearmFailoverItemIfOwnedSkipsItemTakenOverByOtherInstance() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn("127.0.0.2@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failovering")).thenReturn("127.0.0.2@-@0");
        failoverService.rearmFailoverItemIfOwned(0, "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/failover/items/0");
    }
    
    @Test
    void assertRearmFailoverItemIfOwnedHandsBackItemWhoseFailoverNodeHasExpiredWithSession() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failovering")).thenReturn("127.0.0.1@-@0");
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).failover(true).build());
        failoverService.rearmFailoverItemIfOwned(0, "127.0.0.1@-@0");
        verify(jobNodeStorage).createJobNodeIfNeeded("leader/failover/items/0");
    }
    
    @Test
    void assertRearmFailoverItemIfOwnedSkipsItemClaimedByOtherInstanceSinceSessionExpired() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failovering")).thenReturn("127.0.0.2@-@0");
        failoverService.rearmFailoverItemIfOwned(0, "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/failover/items/0");
    }
    
    @Test
    void assertRearmFailoverItemIfOwnedSkipsItemWhoseFailoverNodeNamesOtherInstance() {
        runLeaderCallbacksInline();
        // The claim of the other instance has written its failover node, and has not written the failovering node.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn("127.0.0.2@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failovering")).thenReturn("127.0.0.1@-@0");
        lenient().when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).failover(true).build());
        failoverService.rearmFailoverItemIfOwned(0, "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/failover/items/0");
    }
    
    @Test
    void assertRearmFailoverItemIfOwnedSkipsExpiredFailoverNodeOfRemovedJob() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failovering")).thenReturn("127.0.0.1@-@0");
        when(configService.load(false)).thenThrow(new JobConfigurationException("JobConfiguration was not found. It maybe has been removed."));
        failoverService.rearmFailoverItemIfOwned(0, "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/failover/items/0");
    }
    
    @Test
    void assertRearmFailoverItemIfOwnedSkipsExpiredFailoverNodeWhenFailoverIsDisabled() {
        runLeaderCallbacksInline();
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failovering")).thenReturn("127.0.0.1@-@0");
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        failoverService.rearmFailoverItemIfOwned(0, "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/failover/items/0");
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackIfNecessary() {
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(jobScheduleController).assignExecution(any(Runnable.class));
        // The failover claims the fence of the item with the fencing token it increases to, which the sharding has not assigned yet.
        when(shardingService.increaseFencingToken()).thenReturn(1L);
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("leader/failover/items/0")).thenReturn(true);
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", null, "1:127.0.0.1@-@0", false)).thenReturn(true);
        failoverService.new FailoverLeaderExecutionCallback().execute();
        verify(jobNodeStorage, times(2)).getJobNodeChildrenKeys("leader/failover/items");
        verify(jobNodeStorage).compareAndSetJobNode("sharding/0/fence", null, "1:127.0.0.1@-@0", false);
        verify(jobNodeStorage).fillEphemeralJobNode("sharding/0/failover", "127.0.0.1@-@0");
        verify(jobNodeStorage).fillJobNode("sharding/0/failovering", "127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfExisted("leader/failover/items/0");
        verify(shardingService).increaseFencingToken();
        verify(jobScheduleController).triggerJob();
        JobRegistry.getInstance().setJobRunning("test_job", false);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackLeavesItemWhichStartsToRunWhileItsFenceIsClaimed() {
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Collections.singletonList("0"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(jobScheduleController).assignExecution(any(Runnable.class));
        when(shardingService.increaseFencingToken()).thenReturn(1L);
        // The running node is written after the items are filtered, and before the fence is claimed.
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false, true);
        when(jobNodeStorage.isJobNodeExisted("leader/failover/items/0")).thenReturn(true);
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", null, "1:127.0.0.1@-@0", false)).thenReturn(true);
        failoverService.new FailoverLeaderExecutionCallback().execute();
        verify(jobNodeStorage, never()).fillEphemeralJobNode("sharding/0/failover", "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).removeJobNodeIfExisted("leader/failover/items/0");
        verify(jobScheduleController, never()).triggerJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackClaimsNextItemWhenOneStartsToRunWhileItsFenceIsClaimed() {
        prepareTwoCrashedItems();
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false, true);
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", null, "1:127.0.0.1@-@0", false)).thenReturn(true);
        failoverService.new FailoverLeaderExecutionCallback().execute();
        verify(jobNodeStorage).fillEphemeralJobNode("sharding/1/failover", "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).fillEphemeralJobNode("sharding/0/failover", "127.0.0.1@-@0");
        verify(jobScheduleController).triggerJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackClaimsNextItemWhenFenceOfOneHasBeenReplaced() {
        prepareTwoCrashedItems();
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false);
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", null, "1:127.0.0.1@-@0", false)).thenReturn(false);
        failoverService.new FailoverLeaderExecutionCallback().execute();
        verify(jobNodeStorage).fillEphemeralJobNode("sharding/1/failover", "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).fillEphemeralJobNode("sharding/0/failover", "127.0.0.1@-@0");
        verify(jobScheduleController).triggerJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    private void prepareTwoCrashedItems() {
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(jobScheduleController).assignExecution(any(Runnable.class));
        when(shardingService.increaseFencingToken()).thenReturn(1L);
        when(jobNodeStorage.isJobNodeExisted("leader/failover/items/0")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("leader/failover/items/1")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/running")).thenReturn(false);
        when(jobNodeStorage.compareAndSetJobNode("sharding/1/fence", null, "1:127.0.0.1@-@0", false)).thenReturn(true);
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackIfJobIsShutdownWhileCrashedItemIsRead() {
        JobRegistry.getInstance().setJobRunning("test_job", false);
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        // Lenient, as this test does not depend on whether the job configuration is read to find out whether the job instance takes over the item.
        lenient().when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2")).thenAnswer(invocation -> {
            JobRegistry.getInstance().shutdown("test_job");
            return Arrays.asList("0", "1", "2");
        });
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(jobScheduleController).assignExecution(any(Runnable.class));
        failoverService.new FailoverLeaderExecutionCallback().execute();
        verify(jobNodeStorage, times(2)).getJobNodeChildrenKeys("leader/failover/items");
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode(eq("sharding/0/failover"), any());
        verify(jobNodeStorage, times(0)).fillJobNode(eq("sharding/0/failovering"), any());
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted("leader/failover/items/0");
        verify(jobScheduleController, times(0)).triggerJob();
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackDoesNotTakeOverItemWhenFencingTokenIsNotIncreased() {
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(jobScheduleController).assignExecution(any(Runnable.class));
        doThrow(new JobSystemException("The fencing token is not increased.")).when(shardingService).increaseFencingToken();
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("leader/failover/items/0")).thenReturn(true);
        assertThrows(JobSystemException.class, () -> failoverService.new FailoverLeaderExecutionCallback().execute());
        // The item stays in the failover queue, so that the failover is retried, while the executions do not carry a token which is not increased.
        verify(jobNodeStorage, never()).fillEphemeralJobNode("sharding/0/failover", "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).removeJobNodeIfExisted("leader/failover/items/0");
        verify(jobScheduleController, never()).triggerJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackIfExecutionCannotBeAssigned() {
        JobRegistry.getInstance().setJobRunning("test_job", false);
        // Lenient, as this test does not depend on whether the parent of the items is checked.
        lenient().when(jobNodeStorage.isJobNodeExisted("leader/failover/items")).thenReturn(true);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        failoverService.new FailoverLeaderExecutionCallback().execute();
        verify(jobScheduleController).assignExecution(any(Runnable.class));
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode("sharding/0/failover", "127.0.0.1@-@0");
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted("leader/failover/items/0");
        verify(jobScheduleController, times(0)).triggerJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertFailoverIfUnnecessaryWhenJobInstanceDoesNotHaveJobLabel() {
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).label("gray").build());
        failoverService.failoverIfNecessary();
        verify(jobNodeStorage, times(0)).executeInLeaderUnlessShutDownWhileUnavailable(eq("leader/failover/latch"), ArgumentMatchers.<FailoverService.FailoverLeaderExecutionCallback>any());
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted(any());
    }
    
    @Test
    void assertFailoverIfNecessaryWhenJobInstanceHasJobLabel() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "zone-a,gray", "127.0.0.1"));
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).label("gray").build());
        failoverService.failoverIfNecessary();
        verify(jobNodeStorage).executeInLeaderUnlessShutDownWhileUnavailable(eq("leader/failover/latch"), ArgumentMatchers.<FailoverService.FailoverLeaderExecutionCallback>any());
    }
    
    @Test
    void assertFailoverIfNecessaryWhenJobConfigurationIsRemoved() {
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        // Lenient, as a job without its configuration is failed over without looking at it, as before.
        lenient().when(configService.load(true)).thenThrow(new JobConfigurationException("JobConfiguration was not found."));
        failoverService.failoverIfNecessary();
        verify(jobNodeStorage).executeInLeaderUnlessShutDownWhileUnavailable(eq("leader/failover/latch"), ArgumentMatchers.<FailoverService.FailoverLeaderExecutionCallback>any());
    }
    
    @Test
    void assertFailoverIfUnnecessaryWhenJobIsShutdownAndJobHasLabel() {
        JobRegistry.getInstance().shutdown("test_job");
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).label("gray").build());
        failoverService.failoverIfNecessary();
        verify(jobNodeStorage, times(0)).executeInLeaderUnlessShutDownWhileUnavailable(eq("leader/failover/latch"), ArgumentMatchers.<FailoverService.FailoverLeaderExecutionCallback>any());
    }
    
    @Test
    void assertFailoverIfNecessaryWhenJobIsShutdownAndJobHasNoLabel() {
        JobRegistry.getInstance().shutdown("test_job");
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        // Lenient, as a job without a label is failed over without looking at its configuration.
        lenient().when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        failoverService.failoverIfNecessary();
        verify(jobNodeStorage).executeInLeaderUnlessShutDownWhileUnavailable(eq("leader/failover/latch"), ArgumentMatchers.<FailoverService.FailoverLeaderExecutionCallback>any());
    }
    
    @Test
    void assertFailoverIfNecessaryWhenJobIsShutdownAndJobLabelIsNonBreakingSpace() {
        JobRegistry.getInstance().shutdown("test_job");
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).label(NON_BREAKING_SPACE).build());
        failoverService.failoverIfNecessary();
        verify(jobNodeStorage).executeInLeaderUnlessShutDownWhileUnavailable(eq("leader/failover/latch"), ArgumentMatchers.<FailoverService.FailoverLeaderExecutionCallback>any());
    }
    
    @Test
    void assertFailoverIfNecessaryWhenJobInstanceHasJobLabelWithNonBreakingSpace() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "gray" + NON_BREAKING_SPACE, "127.0.0.1"));
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).label(NON_BREAKING_SPACE + "gray").build());
        failoverService.failoverIfNecessary();
        verify(jobNodeStorage).executeInLeaderUnlessShutDownWhileUnavailable(eq("leader/failover/latch"), ArgumentMatchers.<FailoverService.FailoverLeaderExecutionCallback>any());
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackWhenJobInstanceDoesNotHaveJobLabel() {
        JobRegistry.getInstance().setJobRunning("test_job", false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1", "2"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).label("gray").build());
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        failoverService.new FailoverLeaderExecutionCallback().execute();
        verify(jobScheduleController, times(0)).assignExecution(any(Runnable.class));
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode(any(), any());
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted("leader/failover/items/0");
        verify(jobScheduleController, times(0)).triggerJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertRearmFailoverItemIfOwnedWithoutJobInstanceDoesNothing() {
        failoverService.rearmFailoverItemIfOwned(0, null);
        verifyNoInteractions(jobNodeStorage, shardingService);
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackClaimsFenceOfSmallerToken() {
        String jobName = "failover_claim_smaller_token_job";
        FailoverService service = createFailoverServiceOfJobWithCrashedItem(jobName);
        try {
            when(shardingService.increaseFencingToken()).thenReturn(3L);
            when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("2:127.0.0.1@-@1", "3:127.0.0.1@-@0");
            when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", "2:127.0.0.1@-@1", "3:127.0.0.1@-@0", false)).thenReturn(true);
            executeFailoverLeaderExecutionCallback(service);
            verify(jobNodeStorage).fillEphemeralJobNode("sharding/0/failover", "127.0.0.1@-@0");
            verify(jobNodeStorage).fillJobNode("sharding/0/failovering", "127.0.0.1@-@0");
            verify(jobNodeStorage).removeJobNodeIfExisted("leader/failover/items/0");
            verify(jobScheduleController).triggerJob();
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackLeavesItemWhichIsNoLongerFlaggedWhenItsFenceIsRead() {
        String jobName = "failover_flag_removed_job";
        FailoverService service = createFailoverServiceOfJobWithCrashedItem(jobName);
        try {
            when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:127.0.0.1@-@1");
            // Another claim has taken the item since the failover items were read, and has removed its flag.
            lenient().when(jobNodeStorage.isJobNodeExisted("leader/failover/items/0")).thenReturn(false);
            executeFailoverLeaderExecutionCallback(service);
            verify(shardingService, never()).increaseFencingToken();
            verify(jobNodeStorage, never()).compareAndSetJobNode(eq("sharding/0/fence"), any(), any(), eq(false));
            verifyFailoverIsLeftToNextRun();
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackHandsFailoverBackWhenFenceIsReplacedWhileItWritesItsNodes() {
        String jobName = "failover_fence_replaced_job";
        FailoverService service = createFailoverServiceOfJobWithCrashedItem(jobName);
        try {
            when(shardingService.increaseFencingToken()).thenReturn(3L);
            // A sharding which has not seen the failover node replaces the fence before the claim reads it again.
            when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("2:127.0.0.1@-@1", "4:127.0.0.2@-@0");
            when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", "2:127.0.0.1@-@1", "3:127.0.0.1@-@0", false)).thenReturn(true);
            executeFailoverLeaderExecutionCallback(service);
            verify(jobNodeStorage).createJobNodeIfNeeded("leader/failover/items/0");
            verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/failover", "127.0.0.1@-@0");
            verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/failovering", "127.0.0.1@-@0");
            verify(jobScheduleController, never()).triggerJob();
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackTakesOverCrashedItemWhichIsNotRunning() {
        String jobName = "failover_running_item_job";
        FailoverService service = createFailoverServiceOfJobWithCrashedItem(jobName);
        try {
            when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Arrays.asList("0", "1"));
            // A sharding has assigned item 0 meanwhile, and it is running, so taking it over would fence that execution.
            lenient().when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(true);
            lenient().when(jobNodeStorage.isJobNodeExisted("leader/failover/items/1")).thenReturn(true);
            when(shardingService.increaseFencingToken()).thenReturn(3L);
            when(jobNodeStorage.compareAndSetJobNode("sharding/1/fence", null, "3:127.0.0.1@-@0", false)).thenReturn(true);
            executeFailoverLeaderExecutionCallback(service);
            verify(jobNodeStorage).fillEphemeralJobNode("sharding/1/failover", "127.0.0.1@-@0");
            verify(jobNodeStorage).removeJobNodeIfExisted("leader/failover/items/1");
            verify(jobNodeStorage, never()).removeJobNodeIfExisted("leader/failover/items/0");
            verify(jobScheduleController).triggerJob();
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackLeavesCrashedItemsWhichAreRunning() {
        String jobName = "failover_all_items_running_job";
        FailoverService service = createFailoverServiceOfJobWithCrashedItem(jobName);
        try {
            lenient().when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(true);
            executeFailoverLeaderExecutionCallback(service);
            verify(shardingService, never()).increaseFencingToken();
            verifyFailoverIsLeftToNextRun();
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackRunsItemWhenFenceCannotBeReadAgain() {
        String jobName = "failover_fence_unreadable_job";
        FailoverService service = createFailoverServiceOfJobWithCrashedItem(jobName);
        try {
            when(shardingService.increaseFencingToken()).thenReturn(3L);
            when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("2:127.0.0.1@-@1", (String) null);
            when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", "2:127.0.0.1@-@1", "3:127.0.0.1@-@0", false)).thenReturn(true);
            executeFailoverLeaderExecutionCallback(service);
            verify(jobNodeStorage, never()).removeJobNodeIfEquals(any(), any());
            verify(jobScheduleController).triggerJob();
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackLeavesItemWhenFenceIsChangedMeanwhile() {
        String jobName = "failover_fence_changed_job";
        FailoverService service = createFailoverServiceOfJobWithCrashedItem(jobName);
        try {
            when(shardingService.increaseFencingToken()).thenReturn(3L);
            when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("2:127.0.0.1@-@1");
            when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", "2:127.0.0.1@-@1", "3:127.0.0.1@-@0", false)).thenReturn(false);
            executeFailoverLeaderExecutionCallback(service);
            verify(jobNodeStorage).compareAndSetJobNode("sharding/0/fence", "2:127.0.0.1@-@1", "3:127.0.0.1@-@0", false);
            verifyFailoverIsLeftToNextRun();
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackLeavesItemWhenFenceIsCreatedMeanwhile() {
        String jobName = "failover_fence_created_job";
        FailoverService service = createFailoverServiceOfJobWithCrashedItem(jobName);
        try {
            when(shardingService.increaseFencingToken()).thenReturn(1L);
            when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("");
            // A fence which is read as empty is expected to be absent, so a sharding which writes it first wins.
            when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", null, "1:127.0.0.1@-@0", false)).thenReturn(false);
            executeFailoverLeaderExecutionCallback(service);
            verify(jobNodeStorage).compareAndSetJobNode("sharding/0/fence", null, "1:127.0.0.1@-@0", false);
            verifyFailoverIsLeftToNextRun();
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertFailoverLeaderExecutionCallbackTakesFencingTokenAfterReadingFence() {
        String jobName = "failover_token_after_fence_job";
        FailoverService service = createFailoverServiceOfJobWithCrashedItem(jobName);
        try {
            when(shardingService.increaseFencingToken()).thenReturn(3L);
            when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("2:127.0.0.1@-@1", "3:127.0.0.1@-@0");
            when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", "2:127.0.0.1@-@1", "3:127.0.0.1@-@0", false)).thenReturn(true);
            executeFailoverLeaderExecutionCallback(service);
            // A token which was taken before the fence was read could be smaller than one which has been written to the fence since.
            InOrder inOrder = inOrder(jobNodeStorage, shardingService);
            inOrder.verify(jobNodeStorage).getJobNodeDataDirectly("sharding/0/fence");
            inOrder.verify(shardingService).increaseFencingToken();
            inOrder.verify(jobNodeStorage).compareAndSetJobNode("sharding/0/fence", "2:127.0.0.1@-@1", "3:127.0.0.1@-@0", false);
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertSlowClaimDoesNotWriteSmallerTokenWhenRotationAndShardingAssignItemMeanwhile() {
        FenceModel fence = new FenceModel();
        // The rotation replaces the fence by a larger token, then a sharding replaces it by one which is larger yet.
        verifyFenceTokensOnlyGrowWhileClaimTakesToken(fence, () -> {
            fence.compareAndSet(fence.get(), fence.increaseFencingToken() + ":127.0.0.1@-@2");
            fence.compareAndSet(fence.get(), fence.increaseFencingToken() + ":127.0.0.1@-@1");
        });
    }
    
    @Test
    void assertGetFailoveringItems() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.getJobNodeChildrenKeys("sharding")).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.isJobNodeExisted("sharding/0/failovering")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/failovering")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/2/failovering")).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failovering")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/failovering")).thenReturn("127.0.0.1@-@1");
        assertThat(failoverService.getFailoveringItems("127.0.0.1@-@1"), is(Collections.singletonList(1)));
        verify(jobNodeStorage).getJobNodeChildrenKeys("sharding");
        verify(jobNodeStorage).isJobNodeExisted("sharding/0/failovering");
        verify(jobNodeStorage).isJobNodeExisted("sharding/1/failovering");
        verify(jobNodeStorage).getJobNodeDataDirectly("sharding/0/failovering");
        verify(jobNodeStorage).getJobNodeDataDirectly("sharding/1/failovering");
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertUpdateFailoverComplete() {
        failoverService.updateFailoverComplete(Arrays.asList(0, 1), "127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/failover", "127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/failovering", "127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/1/failover", "127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/1/failovering", "127.0.0.1@-@0");
        // The failover nodes of an item which another instance has taken over belong to that instance, so they are removed only if they belong to the job instance.
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(any());
    }
    
    @Test
    void assertUpdateFailoverCompleteWithoutJobInstanceCompletesNothing() {
        failoverService.updateFailoverComplete(Arrays.asList(0, 1), null);
        // The job was not registered when the items began, so no failover node can be said to belong to the job instance, and none is removed.
        verify(jobNodeStorage, never()).removeJobNodeIfEquals(any(), any());
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(any());
    }
    
    @Test
    void assertUpdateFailoverCompleteIfOwnedRemovesFailoverNodesOnlyOfJobInstance() {
        failoverService.updateFailoverCompleteIfOwned(0, "127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/failover", "127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/failovering", "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(any());
    }
    
    @Test
    void assertGetFailoverItems() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.getJobNodeChildrenKeys("sharding")).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/failover")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/2/failover")).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/failover")).thenReturn("127.0.0.1@-@1");
        assertThat(failoverService.getFailoverItems("127.0.0.1@-@1"), is(Collections.singletonList(1)));
        verify(jobNodeStorage).getJobNodeChildrenKeys("sharding");
        verify(jobNodeStorage).isJobNodeExisted("sharding/0/failover");
        verify(jobNodeStorage).isJobNodeExisted("sharding/1/failover");
        verify(jobNodeStorage).getJobNodeDataDirectly("sharding/0/failover");
        verify(jobNodeStorage).getJobNodeDataDirectly("sharding/1/failover");
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGetLocalFailoverItemsIfShutdown() {
        assertThat(failoverService.getLocalFailoverItems(), is(Collections.<Integer>emptyList()));
        verify(jobNodeStorage, times(0)).getJobNodeChildrenKeys("sharding");
    }
    
    @Test
    void assertGetLocalFailoverItems() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.getJobNodeChildrenKeys("sharding")).thenReturn(Arrays.asList("0", "1", "2"));
        when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/failover")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/2/failover")).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/failover")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/failover")).thenReturn("127.0.0.1@-@1");
        assertThat(failoverService.getLocalFailoverItems(), is(Collections.singletonList(0)));
        verify(jobNodeStorage).getJobNodeChildrenKeys("sharding");
        verify(jobNodeStorage).isJobNodeExisted("sharding/0/failover");
        verify(jobNodeStorage).isJobNodeExisted("sharding/1/failover");
        verify(jobNodeStorage).getJobNodeDataDirectly("sharding/0/failover");
        verify(jobNodeStorage).getJobNodeDataDirectly("sharding/1/failover");
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGetLocalTakeOffItems() {
        when(shardingService.getLocalShardingItems()).thenReturn(Arrays.asList(0, 1, 2));
        when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/failover")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/2/failover")).thenReturn(false);
        assertThat(failoverService.getLocalTakeOffItems(), is(Arrays.asList(0, 1)));
        verify(shardingService).getLocalShardingItems();
        verify(jobNodeStorage).isJobNodeExisted("sharding/0/failover");
        verify(jobNodeStorage).isJobNodeExisted("sharding/1/failover");
        verify(jobNodeStorage).isJobNodeExisted("sharding/2/failover");
    }
    
    @Test
    void assertGetAllFailoveringItems() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        String jobInstanceId = "127.0.0.1@-@1";
        when(jobNodeStorage.getJobNodeData("sharding/0/failovering")).thenReturn(jobInstanceId);
        lenient().when(jobNodeStorage.getJobNodeData("sharding/2/failovering")).thenReturn(jobInstanceId);
        Map<Integer, JobInstance> actual = failoverService.getAllFailoveringItems();
        assertThat(actual.size(), is(2));
        assertThat(actual.get(0), is(new JobInstance(jobInstanceId)));
        assertThat(actual.get(2), is(new JobInstance(jobInstanceId)));
    }
    
    @Test
    void assertClearFailoveringItem() {
        failoverService.clearFailoveringItem(0);
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/failovering");
    }
    
    @Test
    void assertRemoveFailoverInfo() {
        when(jobNodeStorage.getJobNodeChildrenKeys("sharding")).thenReturn(Arrays.asList("0", "1", "2"));
        failoverService.removeFailoverInfo();
        verify(jobNodeStorage).getJobNodeChildrenKeys("sharding");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/failover");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/failover");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/2/failover");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/failovering");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/failovering");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/2/failovering");
    }
    
    private FailoverService createFailoverServiceOfJobWithCrashedItem(final String jobName) {
        FailoverService result = new FailoverService(null, jobName);
        ReflectionUtils.setFieldValue(result, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(result, "shardingService", shardingService);
        ReflectionUtils.setFieldValue(result, "configService", configService);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder(jobName, 3).build());
        JobRegistry.getInstance().addJobInstance(jobName, new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerRegistryCenter(jobName, regCenter);
        JobRegistry.getInstance().registerJob(jobName, jobScheduleController);
        JobRegistry.getInstance().setJobRunning(jobName, false);
        when(jobNodeStorage.getJobNodeChildrenKeys("leader/failover/items")).thenReturn(Collections.singletonList("0"));
        // The crashed item stays flagged, unless a test removes the flag.
        lenient().when(jobNodeStorage.isJobNodeExisted("leader/failover/items/0")).thenReturn(true);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(jobScheduleController).assignExecution(any(Runnable.class));
        return result;
    }
    
    private void executeFailoverLeaderExecutionCallback(final FailoverService service) {
        service.new FailoverLeaderExecutionCallback().execute();
    }
    
    // The claim is slow: whatever is written to the fence while the claim takes its token, the fence must not get a smaller token than it has had, as the executions which carry the
    // smaller token are the ones of the assignments which are replaced. The claim is left to the next run then, as the fence is not the one which it has read.
    private void verifyFenceTokensOnlyGrowWhileClaimTakesToken(final FenceModel fence, final Runnable whileClaimTakesToken) {
        String jobName = "failover_slow_claim_job";
        FailoverService service = createFailoverServiceOfJobWithCrashedItem(jobName);
        try {
            when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenAnswer(invocation -> fence.get());
            when(jobNodeStorage.compareAndSetJobNode(eq("sharding/0/fence"), any(), anyString(), eq(false)))
                    .thenAnswer(invocation -> fence.compareAndSet(invocation.getArgument(1), invocation.getArgument(2)));
            when(shardingService.increaseFencingToken()).thenAnswer(invocation -> {
                long result = fence.increaseFencingToken();
                whileClaimTakesToken.run();
                return result;
            });
            executeFailoverLeaderExecutionCallback(service);
            assertThat(fence.getTokens(), is(Arrays.asList(1L, 3L, 4L)));
            verifyFailoverIsLeftToNextRun();
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    private void verifyFailoverIsLeftToNextRun() {
        verify(jobNodeStorage, never()).fillEphemeralJobNode(any(), any());
        verify(jobNodeStorage, never()).fillJobNode(any(), any());
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(any());
        verify(jobScheduleController, never()).triggerJob();
    }
    
    // The fence of sharding item 0 as the registry center holds it, which starts with the token 1, with the tokens which it has had, and the fencing token of the job.
    private static final class FenceModel {
        
        private final AtomicLong fencingToken = new AtomicLong(1L);
        
        private final List<Long> tokens = new ArrayList<>(Collections.singletonList(1L));
        
        private String fence = "1:127.0.0.1@-@1";
        
        String get() {
            return fence;
        }
        
        long increaseFencingToken() {
            return fencingToken.incrementAndGet();
        }
        
        boolean compareAndSet(final String expect, final String update) {
            if (!Objects.equals(expect, fence)) {
                return false;
            }
            fence = update;
            tokens.add(Long.parseLong(update.substring(0, update.indexOf(':'))));
            return true;
        }
        
        List<Long> getTokens() {
            return tokens;
        }
    }
}
