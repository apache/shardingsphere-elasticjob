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
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExecutionServiceTest {
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private ConfigurationService configService;
    
    private final ExecutionService executionService = new ExecutionService(null, "test_job");
    
    @BeforeEach
    void setUp() {
        ReflectionUtils.setFieldValue(executionService, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(executionService, "configService", configService);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertRegisterJobBeginOnlySetsJobRunning() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@1"));
        executionService.registerJobBegin(getShardingContext());
        // The running nodes are written as each sharding item starts, so the registry center is not touched when the job begins.
        verifyNoInteractions(jobNodeStorage);
        assertTrue(JobRegistry.getInstance().isJobRunning("test_job"));
    }
    
    @Test
    void assertRegisterRunningNodeWithoutFailoverIsEphemeral() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/running", null, "127.0.0.1@-@1", true)).thenReturn(true);
        assertTrue(executionService.registerRunningNode(0, "127.0.0.1@-@1"));
    }
    
    @Test
    void assertRegisterRunningNodeWithFailoverIsPersistent() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        // The running node which an earlier execution left behind is overwritten, as it is read before the write.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/running")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/running", "127.0.0.1@-@0", "127.0.0.1@-@1", false)).thenReturn(true);
        assertTrue(executionService.registerRunningNode(0, "127.0.0.1@-@1"));
        // A persistent node does not belong to a session, so it is not removed.
        verify(jobNodeStorage, never()).removeJobNodeIfEquals(any(), any());
    }
    
    @Test
    void assertRegisterRunningNodeWithoutFailoverReplacesNodeWhichIsLeftBehindByCreatingItAgain() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/running")).thenReturn("127.0.0.1@-@0");
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@0")).thenReturn(true);
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/running", null, "127.0.0.1@-@1", true)).thenReturn(true);
        assertTrue(executionService.registerRunningNode(0, "127.0.0.1@-@1"));
        // The node is created by this job instance, so that it belongs to its session, and does not go away with the session of the job instance which left it behind.
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@0");
        inOrder.verify(jobNodeStorage).compareAndSetJobNode("sharding/0/running", null, "127.0.0.1@-@1", true);
        verify(jobNodeStorage, never()).compareAndSetJobNode("sharding/0/running", "127.0.0.1@-@0", "127.0.0.1@-@1", true);
    }
    
    @Test
    void assertRegisterRunningNodeWithoutFailoverFailsWhenNodeWhichIsLeftBehindIsWrittenMeanwhile() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/running")).thenReturn("127.0.0.1@-@0");
        // Another job instance has taken the sharding item over since the node was read: the node is neither removed nor overwritten.
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@0")).thenReturn(false);
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/running", null, "127.0.0.1@-@1", true)).thenReturn(false);
        assertFalse(executionService.registerRunningNode(0, "127.0.0.1@-@1"));
    }
    
    @Test
    void assertRegisterRunningNodeWithoutFailoverCreatesNodeWhichIsLeftBehindWhenItIsGoneMeanwhile() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/running")).thenReturn("127.0.0.1@-@0");
        // The job instance which left the node behind has released it since it was read, so nothing is removed, and the node is created.
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@0")).thenReturn(false);
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/running", null, "127.0.0.1@-@1", true)).thenReturn(true);
        assertTrue(executionService.registerRunningNode(0, "127.0.0.1@-@1"));
    }
    
    @Test
    void assertRemoveRunningNodesOwnedByRemovesNoMoreOnceRemovalIsStopped() {
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@0")).thenAnswer(invocation -> {
            executionService.stopRemovingRunningNodes();
            return true;
        });
        executionService.removeRunningNodesOwnedBy(Arrays.asList(0, 1), "127.0.0.1@-@0");
        verify(jobNodeStorage, never()).removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@0");
    }
    
    @Test
    void assertRegisterRunningNodeFailsWhenNodeChanged() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        // Another instance has written the running node since it was read, so the node is not overwritten.
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/running", null, "127.0.0.1@-@1", true)).thenReturn(false);
        assertFalse(executionService.registerRunningNode(0, "127.0.0.1@-@1"));
    }
    
    @Test
    void assertRegisterJobCompletedWithoutMonitorExecution() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        executionService.registerJobCompleted(getShardingContext(), "127.0.0.1@-@1");
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted(any());
        verify(jobNodeStorage, times(0)).removeJobNodeIfEquals(any(), any());
        verify(jobNodeStorage, times(0)).createJobNodeIfNeeded(any());
    }
    
    @Test
    void assertRegisterJobCompletedWithMonitorExecution() {
        JobRegistry.getInstance().setJobRunning("test_job", true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        executionService.registerJobCompleted(getShardingContext(), "127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/2/running", "127.0.0.1@-@0");
        // The running state is reset by the executor which ends the execution, as it may belong to another execution of the job in this JVM.
        assertTrue(JobRegistry.getInstance().isJobRunning("test_job"));
    }
    
    @Test
    void assertRegisterJobCompletedRemovesRunningNodesOwnedByJobInstance() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        // Item 1 has been taken over by another instance, so the registry center keeps its running node, which is removed only over the job instance.
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@1")).thenReturn(true);
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@1")).thenReturn(false);
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/2/running", "127.0.0.1@-@1")).thenReturn(true);
        executionService.registerJobCompleted(getShardingContext(), "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/2/running", "127.0.0.1@-@1");
    }
    
    @Test
    void assertRegisterJobCompletedRemovesOtherRunningNodesWhenOneRemovalFails() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        doThrow(new IllegalStateException("The registry center is unavailable.")).when(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@1");
        assertThrows(IllegalStateException.class, () -> executionService.registerJobCompleted(getShardingContext(), "127.0.0.1@-@1"));
        // The failure of one node does not leave the other running nodes of the execution behind.
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/2/running", "127.0.0.1@-@1");
    }
    
    @Test
    void assertRegisterJobCompletedWithoutJobInstanceRemovesNothing() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        executionService.registerJobCompleted(getShardingContext(), null);
        verify(jobNodeStorage, never()).removeJobNodeIfEquals(any(), any());
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(any());
    }
    
    @Test
    void assertRegisterShardingItemsCompletedWithoutJobInstanceRemovesNothing() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        executionService.registerShardingItemsCompleted(getShardingContext(), null);
        verify(jobNodeStorage, never()).removeJobNodeIfEquals(any(), any());
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(any());
    }
    
    @Test
    void assertRegisterJobCompletedThrowsFirstFailureAndSuppressesTheOthers() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        IllegalStateException firstFailure = new IllegalStateException("The registry center is unavailable for item 0.");
        IllegalStateException secondFailure = new IllegalStateException("The registry center is unavailable for item 2.");
        doThrow(firstFailure).when(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@1");
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@1")).thenReturn(true);
        doThrow(secondFailure).when(jobNodeStorage).removeJobNodeIfEquals("sharding/2/running", "127.0.0.1@-@1");
        IllegalStateException actual = assertThrows(IllegalStateException.class, () -> executionService.registerJobCompleted(getOrderedShardingContext(), "127.0.0.1@-@1"));
        assertSame(firstFailure, actual);
        assertThat(Arrays.asList(actual.getSuppressed()), is(Collections.singletonList(secondFailure)));
        // The removal between the failures is still made.
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@1");
    }
    
    @Test
    void assertRegisterShardingItemsCompletedKeepsJobRunning() {
        JobRegistry.getInstance().setJobRunning("test_job", true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        executionService.registerShardingItemsCompleted(new ShardingContexts("fake_task_id", "test_job", 3, "", Collections.singletonMap(1, "")), "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@1");
        verify(jobNodeStorage, times(1)).removeJobNodeIfEquals(any(), any());
        assertTrue(JobRegistry.getInstance().isJobRunning("test_job"));
    }
    
    @Test
    void assertRemoveRunningNodesOwnedBy() {
        executionService.removeRunningNodesOwnedBy(Arrays.asList(0, 1), "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@1");
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(any());
    }
    
    @Test
    void assertClearAllRunningInfo() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        executionService.clearAllRunningInfo();
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/running");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/running");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/2/running");
    }
    
    @Test
    void assertClearRunningInfo() {
        executionService.clearRunningInfo(Arrays.asList(0, 1));
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/running");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/running");
    }
    
    @Test
    void assertNotHaveRunningItemsWithoutMonitorExecution() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        assertFalse(executionService.hasRunningItems(Arrays.asList(0, 1, 2)));
    }
    
    @Test
    void assertHasRunningItemsWithMonitorExecution() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/running")).thenReturn(true);
        assertTrue(executionService.hasRunningItems(Arrays.asList(0, 1, 2)));
    }
    
    @Test
    void assertNotHaveRunningItems() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("sharding/2/running")).thenReturn(false);
        assertFalse(executionService.hasRunningItems(Arrays.asList(0, 1, 2)));
    }
    
    @Test
    void assertHasRunningItemsForAll() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/running")).thenReturn(true);
        assertTrue(executionService.hasRunningItems());
    }
    
    @Test
    void assertNotHaveRunningItemsForAll() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("sharding/2/running")).thenReturn(false);
        assertFalse(executionService.hasRunningItems());
    }
    
    @Test
    void assertGetAllRunningItems() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        String jobInstanceId = "127.0.0.1@-@1";
        when(jobNodeStorage.getJobNodeData("sharding/0/running")).thenReturn(jobInstanceId);
        lenient().when(jobNodeStorage.getJobNodeData("sharding/2/running")).thenReturn(jobInstanceId);
        Map<Integer, JobInstance> actual = executionService.getAllRunningItems();
        assertThat(actual.size(), is(2));
        assertThat(actual.get(0), is(new JobInstance(jobInstanceId)));
        assertThat(actual.get(2), is(new JobInstance(jobInstanceId)));
    }
    
    @Test
    void assertMisfireIfNotRunning() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("sharding/2/running")).thenReturn(false);
        assertFalse(executionService.misfireIfHasRunningItems(Arrays.asList(0, 1, 2)));
    }
    
    @Test
    void assertMisfireIfRunning() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(true).build());
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/running")).thenReturn(true);
        assertTrue(executionService.misfireIfHasRunningItems(Arrays.asList(0, 1, 2)));
    }
    
    @Test
    void assertSetMisfire() {
        executionService.setMisfire(Arrays.asList(0, 1, 2));
        verify(jobNodeStorage).createJobNodeIfNeeded("sharding/0/misfire");
        verify(jobNodeStorage).createJobNodeIfNeeded("sharding/1/misfire");
        verify(jobNodeStorage).createJobNodeIfNeeded("sharding/2/misfire");
    }
    
    @Test
    void assertGetMisfiredJobItems() {
        when(jobNodeStorage.isJobNodeExisted("sharding/0/misfire")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/misfire")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/2/misfire")).thenReturn(false);
        assertThat(executionService.getMisfiredJobItems(Arrays.asList(0, 1, 2)), is(Arrays.asList(0, 1)));
    }
    
    @Test
    void assertClearMisfire() {
        executionService.clearMisfire(Arrays.asList(0, 1, 2));
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/0/misfire");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/1/misfire");
        verify(jobNodeStorage).removeJobNodeIfExisted("sharding/2/misfire");
    }
    
    @Test
    void assertGetDisabledItems() {
        when(jobNodeStorage.isJobNodeExisted("sharding/0/disabled")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/disabled")).thenReturn(true);
        when(jobNodeStorage.isJobNodeExisted("sharding/2/disabled")).thenReturn(false);
        assertThat(executionService.getDisabledItems(Arrays.asList(0, 1, 2)), is(Arrays.asList(0, 1)));
    }
    
    @Test
    void assertReleaseRunningNodeIfOwnedByJobInstance() {
        executionService.releaseRunningNodeIfOwned(0, "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@1");
        // Only the running node is released, never unconditionally. The failover nodes are completed on their own, see FailoverService.
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(any());
        verify(jobNodeStorage, times(1)).removeJobNodeIfEquals(any(), any());
    }
    
    @Test
    void assertKeepRunningNodeOwnedByOtherJobInstance() {
        // The registry center removes the running node only while it still holds the job instance, so a node of another instance is kept.
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@1")).thenReturn(false);
        executionService.releaseRunningNodeIfOwned(0, "127.0.0.1@-@1");
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(any());
    }
    
    @Test
    void assertRemoveRunningNodesOwnedByOnlyRemovesOwnedItemsInMixedList() {
        // The owner check is made by the registry center, which removes a running node only while it still holds the job instance, so item 1 owned by another
        // instance is rejected by the conditional removal, and no running node is removed without it.
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@1")).thenReturn(true);
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@1")).thenReturn(false);
        when(jobNodeStorage.removeJobNodeIfEquals("sharding/2/running", "127.0.0.1@-@1")).thenReturn(false);
        executionService.removeRunningNodesOwnedBy(Arrays.asList(0, 1, 2), "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/0/running", "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/1/running", "127.0.0.1@-@1");
        verify(jobNodeStorage).removeJobNodeIfEquals("sharding/2/running", "127.0.0.1@-@1");
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(any());
    }
    
    @Test
    void assertIsRunningOwnedByWhenRunningNodeBelongsToJobInstance() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/running")).thenReturn("127.0.0.1@-@1");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/running")).thenReturn("127.0.0.1@-@2");
        assertTrue(executionService.isRunningOwnedBy(0, "127.0.0.1@-@1"));
        assertFalse(executionService.isRunningOwnedBy(1, "127.0.0.1@-@1"));
    }
    
    @Test
    void assertIsNotRunningOwnedByWhenRunningNodeIsAbsent() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/running")).thenReturn(null);
        assertFalse(executionService.isRunningOwnedBy(0, "127.0.0.1@-@1"));
    }
    
    private ShardingContexts getShardingContext() {
        Map<Integer, String> map = new HashMap<>(3, 1);
        map.put(0, "");
        map.put(1, "");
        map.put(2, "");
        return new ShardingContexts("fake_task_id", "test_job", 10, "", map);
    }
    
    private ShardingContexts getOrderedShardingContext() {
        Map<Integer, String> map = new LinkedHashMap<>(3, 1);
        map.put(0, "");
        map.put(1, "");
        map.put(2, "");
        return new ShardingContexts("fake_task_id", "test_job", 10, "", map);
    }
    
    @Test
    void assertIsRunningNodePath() {
        assertTrue(executionService.isRunningNodePath("/test_job/sharding/0/running"));
        assertFalse(executionService.isRunningNodePath("/test_job/sharding/0/misfire"));
        assertFalse(executionService.isRunningNodePath("/test_job/instances/127.0.0.1@-@0"));
    }
}
