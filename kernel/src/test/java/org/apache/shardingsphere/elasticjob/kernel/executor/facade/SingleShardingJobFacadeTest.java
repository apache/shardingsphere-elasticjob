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

package org.apache.shardingsphere.elasticjob.kernel.executor.facade;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.common.collect.Lists;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionEnvironmentException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionContextService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ItemFence;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.ElasticJobListenerCaller;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.TestElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.tracing.event.JobTracingEventBus;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobShardingEvent;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SingleShardingJobFacadeTest {
    
    // The character is not written as an escape sequence, which the code style does not allow.
    private static final String NON_BREAKING_SPACE = String.valueOf((char) 0x00A0);
    
    @Mock
    private ConfigurationService configService;
    
    @Mock
    private ShardingService shardingService;
    
    @Mock
    private ExecutionContextService executionContextService;
    
    @Mock
    private ExecutionService executionService;
    
    @Mock
    private FailoverService failoverService;
    
    @Mock
    private JobTracingEventBus jobTracingEventBus;
    
    @Mock
    private ElasticJobListenerCaller caller;
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private InstanceService instanceService;
    
    private SingleShardingJobFacade singleShardingJobFacade;
    
    private StringBuilder orderResult;
    
    @BeforeEach
    void setUp() {
        orderResult = new StringBuilder();
        singleShardingJobFacade = new SingleShardingJobFacade(null, "test_job",
                Arrays.asList(new TestElasticJobListener(caller, "l1", 2, orderResult), new TestElasticJobListener(caller, "l2", 1, orderResult)), null);
        ReflectionUtils.setSuperclassFieldValue(singleShardingJobFacade, "configService", configService);
        ReflectionUtils.setSuperclassFieldValue(singleShardingJobFacade, "shardingService", shardingService);
        ReflectionUtils.setSuperclassFieldValue(singleShardingJobFacade, "executionContextService", executionContextService);
        ReflectionUtils.setSuperclassFieldValue(singleShardingJobFacade, "executionService", executionService);
        ReflectionUtils.setSuperclassFieldValue(singleShardingJobFacade, "failoverService", failoverService);
        ReflectionUtils.setSuperclassFieldValue(singleShardingJobFacade, "jobTracingEventBus", jobTracingEventBus);
        ReflectionUtils.setFieldValue(singleShardingJobFacade, "configService", configService);
        ReflectionUtils.setFieldValue(singleShardingJobFacade, "shardingService", shardingService);
        ReflectionUtils.setFieldValue(singleShardingJobFacade, "executionContextService", executionContextService);
        ReflectionUtils.setFieldValue(singleShardingJobFacade, "executionService", executionService);
        ReflectionUtils.setFieldValue(singleShardingJobFacade, "failoverService", failoverService);
        ReflectionUtils.setFieldValue(singleShardingJobFacade, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(singleShardingJobFacade, "instanceService", instanceService);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertIsNotExecutionFencedWhenItemIsAssignedBySingleSharding() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        when(shardingService.getItemFence(0)).thenReturn(new ItemFence(0L, "127.0.0.1@-@0"));
        long connectionVersion = singleShardingJobFacade.getRegistryCenterConnectionVersion();
        assertFalse(singleShardingJobFacade.isExecutionFenced(connectionVersion, 0, 0L));
        when(shardingService.getItemFence(0)).thenReturn(new ItemFence(1L, "192.168.1.3@-@0"));
        assertTrue(singleShardingJobFacade.isExecutionFenced(connectionVersion, 0, 0L));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLoad() {
        JobConfiguration expected = JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build();
        when(configService.load(true)).thenReturn(expected);
        assertThat(singleShardingJobFacade.loadJobConfiguration(true), is(expected));
    }
    
    @Test
    void assertCheckMaxTimeDiffSecondsTolerable() throws JobExecutionEnvironmentException {
        singleShardingJobFacade.checkJobExecutionEnvironment();
        verify(configService).checkMaxTimeDiffSecondsTolerable();
    }
    
    @Test
    void assertFailoverIfUnnecessary() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        singleShardingJobFacade.failoverIfNecessary();
        verify(failoverService, times(0)).failoverIfNecessary();
    }
    
    @Test
    void assertFailoverIfNecessary() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        singleShardingJobFacade.failoverIfNecessary();
        verify(failoverService).failoverIfNecessary();
    }
    
    @Test
    void assertRegisterJobBegin() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        singleShardingJobFacade.registerJobBegin(shardingContexts);
        verify(executionService).registerJobBegin(shardingContexts);
    }
    
    @Test
    void assertRegisterJobCompletedWhenFailoverDisabled() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        singleShardingJobFacade.registerJobCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(executionService).registerJobCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(failoverService, times(0)).updateFailoverComplete(shardingContexts.getShardingItemParameters().keySet(), "127.0.0.1@-@1");
    }
    
    @Test
    void assertRegisterJobCompletedWhenFailoverEnabled() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        singleShardingJobFacade.registerJobCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(executionService).registerJobCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(failoverService).updateFailoverComplete(shardingContexts.getShardingItemParameters().keySet(), "127.0.0.1@-@1");
    }
    
    @Test
    void assertRegisterJobCompletedWhenRunningOnCurrentHost() {
        final ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        JobInstance jobInstance = createJobInstance("192.168.1.2");
        JobRegistry jobRegistry = JobRegistry.getInstance();
        jobRegistry.addJobInstance("test_job", jobInstance);
        List<JobInstance> availJobInst = new ArrayList<>();
        availJobInst.add(jobInstance);
        JobInstance jobInstance2 = createJobInstance("192.168.1.3");
        availJobInst.add(jobInstance2);
        when(instanceService.getAvailableJobInstances()).thenReturn(availJobInst);
        
        singleShardingJobFacade.registerJobCompleted(shardingContexts, "127.0.0.1@-@0");
        
        verify(executionService).registerJobCompleted(eq(shardingContexts), any());
        verify(failoverService).updateFailoverComplete(eq(shardingContexts.getShardingItemParameters().keySet()), any());
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode("next-job-instance-ip", availJobInst.get(1).getServerIp());
        stubRotationFence();
        singleShardingJobFacade.registerRunCompleted("192.168.1.2@-@0");
        verify(jobNodeStorage).fillEphemeralJobNode("next-job-instance-ip", availJobInst.get(1).getServerIp());
    }
    
    @Test
    void assertRegisterShardingItemsCompletedDoesNotRotateNextJobInstance() {
        final ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        singleShardingJobFacade.registerShardingItemsCompleted(shardingContexts, "127.0.0.1@-@0");
        verify(instanceService, never()).getAvailableJobInstances();
        verify(jobNodeStorage, times(0)).fillEphemeralJobNode(anyString(), anyString());
    }
    
    @Test
    void assertRegisterRunCompletedRotatesNextJobInstance() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        JobInstance jobInstance = createJobInstance("192.168.1.2");
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        List<JobInstance> availJobInst = new ArrayList<>();
        availJobInst.add(jobInstance);
        JobInstance jobInstance2 = createJobInstance("192.168.1.3");
        availJobInst.add(jobInstance2);
        when(instanceService.getAvailableJobInstances()).thenReturn(availJobInst);
        stubRotationFence();
        singleShardingJobFacade.registerRunCompleted("192.168.1.2@-@0");
        verify(jobNodeStorage).fillEphemeralJobNode("next-job-instance-ip", availJobInst.get(1).getServerIp());
        // A fence which cannot be read does not tell that it has been replaced.
        verify(jobNodeStorage, never()).removeJobNodeIfEquals(anyString(), anyString());
    }
    
    @Test
    void assertRegisterRunCompletedRemovesServerIpWhenFenceIsReplacedWhileItIsWritten() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(createJobInstance("192.168.1.3"), createJobInstance("192.168.1.4")));
        stubRotationFence();
        // A sharding which assigned the item again while the server IP was written has removed the server IP before.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("2:192.168.1.3@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null, "192.168.1.4");
        singleShardingJobFacade.registerRunCompleted("192.168.1.3@-@0");
        InOrder inOrder = inOrder(jobNodeStorage);
        inOrder.verify(jobNodeStorage).fillEphemeralJobNode("next-job-instance-ip", "192.168.1.4");
        inOrder.verify(jobNodeStorage).removeJobNodeIfEquals("next-job-instance-ip", "192.168.1.4");
    }
    
    @Test
    void assertRegisterRunCompletedRecordsReplacedServerIpUntilNextOneIsRead() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(createJobInstance("192.168.1.3"), createJobInstance("192.168.1.4")));
        stubRotationFence();
        // The first write of the next server IP is lost, so the one before it stays, and the second one is read back.
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.3", "192.168.1.3", "192.168.1.3", "192.168.1.4");
        singleShardingJobFacade.registerRunCompleted("192.168.1.3@-@0");
        verify(jobNodeStorage).fillJobNode("fenced-next-job-instance-ip", "192.168.1.3,192.168.1.4");
        verify(jobNodeStorage, never()).fillJobNode("fenced-next-job-instance-ip", "192.168.1.4");
        singleShardingJobFacade.registerRunCompleted("192.168.1.3@-@0");
        verify(jobNodeStorage).fillJobNode("fenced-next-job-instance-ip", "192.168.1.4");
    }
    
    @Test
    void assertRegisterRunCompletedDoesNotRotateWhenFenceHasChanged() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(createJobInstance("192.168.1.3"), createJobInstance("192.168.1.4")));
        when(shardingService.increaseFencingToken()).thenReturn(1L);
        // The sharding item has been assigned again since the run began, so the fence is not the one the rotation expects, and the rotation is left out.
        when(jobNodeStorage.compareAndSetJobNode(eq("sharding/0/fence"), isNull(), anyString(), eq(false))).thenReturn(false);
        singleShardingJobFacade.registerRunCompleted("192.168.1.4@-@0");
        verify(jobNodeStorage, never()).fillJobNode(anyString(), any());
        verify(jobNodeStorage, never()).fillEphemeralJobNode(eq(ShardingNode.NEXT_JOB_INSTANCE_IP), anyString());
    }
    
    @Test
    void assertRegisterRunCompletedHandsOverWhenLocalInstanceIsNotAvailable() {
        final ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        JobInstance jobInstance = createJobInstance("192.168.1.2");
        JobRegistry jobRegistry = JobRegistry.getInstance();
        jobRegistry.addJobInstance("test_job", jobInstance);
        List<JobInstance> availJobInst = new ArrayList<>();
        JobInstance jobInstance2 = createJobInstance("192.168.1.3");
        availJobInst.add(jobInstance2);
        when(instanceService.getAvailableJobInstances()).thenReturn(availJobInst);
        
        singleShardingJobFacade.registerJobCompleted(shardingContexts, "127.0.0.1@-@0");
        
        verify(executionService).registerJobCompleted(eq(shardingContexts), any());
        verify(failoverService).updateFailoverComplete(eq(shardingContexts.getShardingItemParameters().keySet()), any());
        verify(jobNodeStorage, never()).fillEphemeralJobNode(ShardingNode.NEXT_JOB_INSTANCE_IP, "192.168.1.3");
        stubRotationFence();
        singleShardingJobFacade.registerRunCompleted("192.168.1.2@-@0");
        verify(jobNodeStorage).fillEphemeralJobNode(ShardingNode.NEXT_JOB_INSTANCE_IP, "192.168.1.3");
    }
    
    @Test
    void assertRegisterRunCompletedSkipsLocalInstanceStillListed() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        JobRegistry.getInstance().shutdown("test_job");
        List<JobInstance> availJobInst = new ArrayList<>();
        availJobInst.add(createJobInstance("192.168.1.2"));
        availJobInst.add(createJobInstance("192.168.1.3"));
        availJobInst.add(createJobInstance("192.168.1.4"));
        when(instanceService.getAvailableJobInstances()).thenReturn(availJobInst);
        // The local instance has left the registry but is still listed as available, so the rotation goes on to the one which follows it.
        stubRotationFence();
        singleShardingJobFacade.registerRunCompleted("192.168.1.3@-@0");
        verify(jobNodeStorage).fillEphemeralJobNode(ShardingNode.NEXT_JOB_INSTANCE_IP, "192.168.1.4");
        verify(jobNodeStorage, never()).fillEphemeralJobNode(ShardingNode.NEXT_JOB_INSTANCE_IP, "192.168.1.3");
    }
    
    @Test
    void assertRegisterRunCompletedMovesOnFromLocalInstance() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        when(instanceService.getAvailableJobInstances())
                .thenReturn(Arrays.asList(createJobInstance("192.168.1.3"), createJobInstance("192.168.1.4"), createJobInstance("192.168.1.5")));
        stubRotationFence();
        singleShardingJobFacade.registerRunCompleted("192.168.1.4@-@0");
        verify(jobNodeStorage).fillEphemeralJobNode(ShardingNode.NEXT_JOB_INSTANCE_IP, "192.168.1.5");
    }
    
    @Test
    void assertRegisterRunCompletedRotatesAmongJobInstancesWithSameServerIp() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("192.168.1.3@-@0", null, "192.168.1.3"),
                new JobInstance("192.168.1.3@-@1", null, "192.168.1.3"), new JobInstance("192.168.1.3@-@2", null, "192.168.1.3")));
        stubRotationFence();
        singleShardingJobFacade.registerRunCompleted("192.168.1.3@-@1");
        verify(jobNodeStorage).compareAndSetJobNode("sharding/0/fence", null, "1:192.168.1.3@-@2", false);
        verify(jobNodeStorage).fillEphemeralJobNode(ShardingNode.NEXT_JOB_INSTANCE_IP, "192.168.1.3");
    }
    
    @Test
    void assertRegisterRunCompletedWrapsAroundToFirstInstance() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        List<JobInstance> availJobInst = new ArrayList<>();
        availJobInst.add(createJobInstance("192.168.1.3"));
        availJobInst.add(createJobInstance("192.168.1.4"));
        when(instanceService.getAvailableJobInstances()).thenReturn(availJobInst);
        stubRotationFence();
        singleShardingJobFacade.registerRunCompleted("192.168.1.4@-@0");
        verify(jobNodeStorage).fillEphemeralJobNode(ShardingNode.NEXT_JOB_INSTANCE_IP, "192.168.1.3");
    }
    
    @Test
    void assertRegisterRunCompletedStartsFromFirstInstanceWithoutLocalJobInstance() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        List<JobInstance> availJobInst = new ArrayList<>();
        availJobInst.add(createJobInstance("192.168.1.3"));
        availJobInst.add(createJobInstance("192.168.1.4"));
        when(instanceService.getAvailableJobInstances()).thenReturn(availJobInst);
        stubRotationFence();
        singleShardingJobFacade.registerRunCompleted(null);
        verify(jobNodeStorage).fillEphemeralJobNode(ShardingNode.NEXT_JOB_INSTANCE_IP, "192.168.1.3");
    }
    
    @Test
    void assertRegisterRunCompletedLeavesRotationWhenOnlyLocalInstanceIsAvailable() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        List<JobInstance> availJobInst = new ArrayList<>();
        availJobInst.add(createJobInstance("192.168.1.3"));
        when(instanceService.getAvailableJobInstances()).thenReturn(availJobInst);
        singleShardingJobFacade.registerRunCompleted("192.168.1.3@-@0");
        verify(jobNodeStorage, never()).fillEphemeralJobNode(anyString(), anyString());
        // Nor is the sharding item assigned to the local instance again, which would fence the executions of its current assignment.
        verify(shardingService, never()).increaseFencingToken();
    }
    
    @Test
    void assertRegisterRunCompletedLeavesRotationWhenNoInstanceIsAvailable() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        when(instanceService.getAvailableJobInstances()).thenReturn(new ArrayList<>());
        singleShardingJobFacade.registerRunCompleted("192.168.1.3@-@0");
        verify(jobNodeStorage, never()).fillEphemeralJobNode(anyString(), anyString());
    }
    
    @Test
    void assertRotationKeepsFenceOfRunStartWhenReshardingAssignsNoItem() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        assertRotationMovesOnFromFenceOfRunStartAfterResharding(Collections.emptyList(), "4:192.168.1.2@-@0");
    }
    
    @Test
    void assertRotationKeepsFenceOfRunStartWhenReshardingNamesAnotherInstance() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        assertRotationMovesOnFromFenceOfRunStartAfterResharding(Collections.singletonList(0), "4:192.168.1.3@-@0");
    }
    
    @Test
    void assertRotationKeepsFenceOfRunStartWhenLocalJobInstanceHasLeftRegistry() {
        // The registry of the jobs is static, so a job instance which another test has left in it is removed.
        JobRegistry.getInstance().shutdown("test_job");
        assertRotationMovesOnFromFenceOfRunStartAfterResharding(Collections.singletonList(0), "4:192.168.1.2@-@0");
    }
    
    private void assertRotationMovesOnFromFenceOfRunStartAfterResharding(final List<Integer> shardingItems, final String fenceAfterResharding) {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        AtomicReference<String> fence = new AtomicReference<>("3:192.168.1.3@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenAnswer(invocation -> fence.get());
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0", null, "192.168.1.3")));
        when(shardingService.isNeedSharding()).thenReturn(true);
        doAnswer(invocation -> {
            fence.set(fenceAfterResharding);
            return null;
        }).when(shardingService).shardingIfNecessary();
        when(shardingService.getLocalShardingItems()).thenReturn(new ArrayList<>(shardingItems));
        when(executionContextService.getJobShardingContext(any())).thenReturn(new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap()));
        singleShardingJobFacade.getShardingContexts();
        when(shardingService.increaseFencingToken()).thenReturn(5L);
        singleShardingJobFacade.registerRunCompleted("192.168.1.2@-@0");
        verify(jobNodeStorage).compareAndSetJobNode("sharding/0/fence", "3:192.168.1.3@-@0", "5:192.168.1.3@-@0", false);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    private void stubRotationFence() {
        when(shardingService.increaseFencingToken()).thenReturn(1L);
        when(jobNodeStorage.compareAndSetJobNode(eq("sharding/0/fence"), isNull(), anyString(), eq(false))).thenReturn(true);
    }
    
    private JobInstance createJobInstance(final String serverIp) {
        return new JobInstance(serverIp + "@-@0", null, serverIp);
    }
    
    @Test
    void assertRegisterRunCompletedRotatesToJobInstanceWithJobLabel() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label("gray").build());
        JobInstance jobInstance = new JobInstance("192.168.1.2@-@0", "gray", "192.168.1.2");
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        JobInstance blueJobInstance = new JobInstance("192.168.1.3@-@0", "blue", "192.168.1.3");
        JobInstance grayJobInstance = new JobInstance("192.168.1.4@-@0", "zone-a,gray", "192.168.1.4");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(jobInstance, blueJobInstance, grayJobInstance));
        stubRotationFence();
        singleShardingJobFacade.registerRunCompleted("192.168.1.2@-@0");
        verify(jobNodeStorage).fillEphemeralJobNode("next-job-instance-ip", "192.168.1.4");
    }
    
    @Test
    void assertRegisterRunCompletedRotatesBackToJobInstanceWithJobLabel() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label("gray").build());
        JobInstance jobInstance = new JobInstance("192.168.1.4@-@0", "gray", "192.168.1.4");
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        JobInstance blueJobInstance = new JobInstance("192.168.1.2@-@0", "blue", "192.168.1.2");
        JobInstance grayJobInstance = new JobInstance("192.168.1.3@-@0", "gray", "192.168.1.3");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(blueJobInstance, grayJobInstance, jobInstance));
        stubRotationFence();
        singleShardingJobFacade.registerRunCompleted("192.168.1.4@-@0");
        verify(jobNodeStorage).fillEphemeralJobNode("next-job-instance-ip", "192.168.1.3");
    }
    
    @Test
    void assertRegisterRunCompletedDoesNotRotateWhenJobInstanceCannotRunJob() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").label("gray").build());
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.3@-@0", "blue", "192.168.1.3"));
        singleShardingJobFacade.registerRunCompleted("192.168.1.3@-@0");
        // A job instance which cannot run the job is not part of the rotation, so the rotation does not look at the job instances at all.
        verify(instanceService, never()).getAvailableJobInstances();
        verify(shardingService, never()).increaseFencingToken();
        verify(jobNodeStorage, never()).fillEphemeralJobNode(anyString(), anyString());
    }
    
    @Test
    void assertGetShardingContextPostsShardingEventWithResharding() {
        when(shardingService.isNeedSharding()).thenReturn(true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0)))
                .thenReturn(new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.singletonMap(0, "")));
        singleShardingJobFacade.getShardingContexts();
        org.mockito.ArgumentCaptor<JobEvent> captor = org.mockito.ArgumentCaptor.forClass(JobEvent.class);
        verify(jobTracingEventBus).post(captor.capture());
        JobShardingEvent actual = (JobShardingEvent) captor.getValue();
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getShardingItemCount(), is(1));
        assertThat(actual.isResharded(), is(true));
    }
    
    @Test
    void assertGetShardingContextPostsShardingEventWithoutResharding() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0)))
                .thenReturn(new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.singletonMap(0, "")));
        singleShardingJobFacade.getShardingContexts();
        org.mockito.ArgumentCaptor<JobEvent> captor = org.mockito.ArgumentCaptor.forClass(JobEvent.class);
        verify(jobTracingEventBus).post(captor.capture());
        assertThat(((JobShardingEvent) captor.getValue()).isResharded(), is(false));
    }
    
    @Test
    void assertGetShardingContextWhenIsFailoverEnableAndFailover() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        when(failoverService.getLocalFailoverItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0), ExecutionType.FAILOVER)).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService, times(0)).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenIsFailoverEnableAndNotFailover() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        when(failoverService.getLocalFailoverItems()).thenReturn(Collections.emptyList());
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0));
        when(failoverService.getLocalTakeOffItems()).thenReturn(Collections.emptyList());
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextForScheduledFireTime() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.isNeedSharding()).thenReturn(true);
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(123456789L), is(shardingContexts));
        verify(shardingService).shardingIfNecessary(123456789L);
    }
    
    @Test
    void assertGetShardingContextForScheduledFireTimeWithTolerance() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.isNeedSharding()).thenReturn(true);
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(123456789L, 900L), is(shardingContexts));
        verify(shardingService).shardingIfNecessary(123456789L, 900L);
    }
    
    @Test
    void assertGetShardingContextWhenIsFailoverDisable() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenHasDisabledItems() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0));
        when(executionService.getDisabledItems(Collections.singletonList(0))).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.emptyList())).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextLeavesOutDisabledItemWhenNextServerIpIsLocal() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2");
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        when(executionService.getDisabledItems(Collections.singletonList(0))).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.emptyList())).thenReturn(shardingContexts);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
    }
    
    @Test
    void assertGetShardingContextReshardsWhenRotationHolderIsUnavailable() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.2@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0")));
        // The resharding flag which this instance sets is what makes the sharding necessary here.
        when(shardingService.isNeedSharding()).thenReturn(true);
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        
        verify(shardingService).setReshardingFlagDirectly();
        verify(shardingService).shardingIfNecessary();
    }
    
    @Test
    void assertRotationOfReshardingRunMovesOnFromItsAssignment() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        // The sharding of the run assigns the item to the local job instance, which replaces the fence.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.3@-@0", "3:192.168.1.3@-@0", "4:192.168.1.2@-@0");
        when(instanceService.getAvailableJobInstances())
                .thenReturn(Arrays.asList(new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"), new JobInstance("192.168.1.3@-@0", null, "192.168.1.3")));
        when(shardingService.isNeedSharding()).thenReturn(true);
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0)))
                .thenReturn(new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.singletonMap(0, "")));
        singleShardingJobFacade.getShardingContexts();
        when(shardingService.increaseFencingToken()).thenReturn(5L);
        singleShardingJobFacade.registerRunCompleted("192.168.1.2@-@0");
        verify(jobNodeStorage).compareAndSetJobNode("sharding/0/fence", "4:192.168.1.2@-@0", "5:192.168.1.3@-@0", false);
    }
    
    @Test
    void assertGetShardingContextDoesNotReshardForHolderWhichHasExecutedLastFire() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.2@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0")));
        // The holder has left after its last fire, which does not reshard the job.
        when(shardingService.isFinished("192.168.1.2@-@0")).thenReturn(true);
        when(shardingService.isNeedSharding()).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null);
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.emptyList());
        when(executionContextService.getJobShardingContext(Collections.emptyList())).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService, never()).setReshardingFlagDirectly();
    }
    
    @Test
    void assertGetShardingContextKeepsReshardingFlagWhenRotationHolderIsAvailable() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.3@-@0");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0")));
        when(shardingService.isNeedSharding()).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null);
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        
        verify(shardingService, never()).setReshardingFlagDirectly();
    }
    
    @Test
    void assertGetShardingContextDoesNotReshardForFenceWithoutJobInstance() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        // A sharding which assigned the item to no job instance has left a fence without one, which does not name a job instance which has left.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:");
        when(shardingService.isNeedSharding()).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null);
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.emptyList());
        when(executionContextService.getJobShardingContext(Collections.emptyList())).thenReturn(shardingContexts);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        
        verify(shardingService, never()).setReshardingFlagDirectly();
    }
    
    @Test
    void assertRotationFollowsFenceWhenNextServerIpNamesOtherJobInstance() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        // A run which completed while the job was sharded has left the server IP of the next job instance behind, while the fence names the one which the sharding assigned the item to.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("2:192.168.1.3@-@0", "2:192.168.1.3@-@0", "3:192.168.1.2@-@0", "4:192.168.1.3@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.3");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"), new JobInstance("192.168.1.3@-@0", null, "192.168.1.3")));
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        when(shardingService.increaseFencingToken()).thenReturn(4L);
        when(jobNodeStorage.compareAndSetJobNode("sharding/0/fence", "3:192.168.1.2@-@0", "4:192.168.1.3@-@0", false)).thenReturn(true);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        singleShardingJobFacade.registerRunCompleted("192.168.1.2@-@0");
        
        InOrder inOrder = inOrder(jobNodeStorage);
        // The fence is read after the server IP, which the rotation writes after the fence.
        inOrder.verify(jobNodeStorage).getJobNodeDataDirectly("next-job-instance-ip");
        inOrder.verify(jobNodeStorage).getJobNodeDataDirectly("sharding/0/fence");
        inOrder.verify(jobNodeStorage).compareAndSetJobNode("sharding/0/fence", "3:192.168.1.2@-@0", "4:192.168.1.3@-@0", false);
        // The server IP is recorded before it is written, along with the one which it replaces, so that neither is taken for one of a version without fences.
        inOrder.verify(jobNodeStorage).fillJobNode("fenced-next-job-instance-ip", "192.168.1.3,192.168.1.3");
        inOrder.verify(jobNodeStorage).fillEphemeralJobNode("next-job-instance-ip", "192.168.1.3");
        verify(jobNodeStorage, never()).removeJobNodeIfEquals(anyString(), anyString());
    }
    
    @Test
    void assertGetShardingContextFollowsNextServerIpWhenFenceIsLeftBehind() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        // A version without fences has rotated the job to this instance since the fence was written, and left the fence on an instance which has left.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.3@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.2@-@0", null, "192.168.1.2")));
        when(shardingService.isFenceLeftBehind(0)).thenReturn(true);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        
        // The holder which the fence names has left, but it does not make the job sharded again.
        verify(shardingService, never()).setReshardingFlagDirectly();
    }
    
    @Test
    void assertGetShardingContextLeavesItemWhichFenceAssignsToOtherJobInstanceThoughNextServerIpIsLocal() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.3@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2");
        // The fence has been written since the sharding, by the rotation or by a failover.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0", null, "192.168.1.3")));
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        when(executionContextService.getJobShardingContext(Collections.emptyList())).thenReturn(shardingContexts);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        
        verify(shardingService, never()).shardingIfNecessary();
    }
    
    @Test
    void assertRotationFollowsFenceWhichJobInstanceTakesBack() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.3@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null);
        when(instanceService.getAvailableJobInstances())
                .thenReturn(Arrays.asList(new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"), new JobInstance("192.168.1.3@-@0", null, "192.168.1.3")));
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(shardingService.takeBackShardingItems(Collections.singletonList(0), "192.168.1.2@-@0")).thenReturn(Collections.singletonMap(0, "4:192.168.1.2@-@0"));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0)))
                .thenReturn(new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap()));
        singleShardingJobFacade.getShardingContexts();
        when(shardingService.increaseFencingToken()).thenReturn(5L);
        singleShardingJobFacade.registerRunCompleted("192.168.1.2@-@0");
        verify(jobNodeStorage).compareAndSetJobNode("sharding/0/fence", "4:192.168.1.2@-@0", "5:192.168.1.3@-@0", false);
    }
    
    @Test
    void assertGetShardingContextTakesItemOverWhenRotationOfVersionWithoutFencesIsNotRecognized() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        // The server IP which a version without fences has written is the one which this version has recorded last, so the fence does not read as left behind.
        givenServerIpOfLocalJobInstance("3", "192.168.1.3");
        when(shardingService.replaceFence(0, "3:192.168.1.3@-@0", "192.168.1.2@-@0")).thenReturn("4:192.168.1.2@-@0");
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
    }
    
    @Test
    void assertGetShardingContextLeavesItemWhoseFenceIsWrittenWhileItIsTakenOver() {
        givenServerIpOfLocalJobInstance("3", "192.168.1.3");
        singleShardingJobFacade.getShardingContexts();
        // The compare-and-set of the take-over has failed, so the item is left to the job instance which the fence names.
        verify(shardingService).replaceFence(0, "3:192.168.1.3@-@0", "192.168.1.2@-@0");
        verify(executionContextService).getJobShardingContext(Collections.emptyList());
    }
    
    @Test
    void assertGetShardingContextDoesNotTakeItemOverWhenFenceDecides() {
        // The fence has been written since the sharding, by the rotation or by a failover.
        givenServerIpOfLocalJobInstance("2", "192.168.1.3");
        singleShardingJobFacade.getShardingContexts();
        // A version without fences has written the instance node.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn(null);
        singleShardingJobFacade.getShardingContexts();
        // The job instance which the fence names runs on the server which the server IP names.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("3");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0", null, "192.168.1.2")));
        singleShardingJobFacade.getShardingContexts();
        // The job is to be sharded once the server IP has been read, the server IP has changed since, or the sharding item is running.
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0", null, "192.168.1.3")));
        when(shardingService.isNeedSharding()).thenReturn(false, true, false);
        singleShardingJobFacade.getShardingContexts();
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2", "192.168.1.3", "192.168.1.2");
        singleShardingJobFacade.getShardingContexts();
        when(executionService.hasRunningItems(Collections.singletonList(0))).thenReturn(true);
        singleShardingJobFacade.getShardingContexts();
        // The fence cannot be read any more, and nothing else would stop the take over.
        lenient().when(executionService.hasRunningItems(Collections.singletonList(0))).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.3@-@0", (String) null);
        singleShardingJobFacade.getShardingContexts();
        verify(shardingService, never()).replaceFence(eq(0), anyString(), anyString());
    }
    
    @Test
    void assertGetShardingContextDoesNotTakeItemOverUnlessServerIpNamesLocalServerInPlaceOfHolder() {
        givenServerIpOfLocalJobInstance("3", "192.168.1.3");
        // The server IP names another server.
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.4");
        singleShardingJobFacade.getShardingContexts();
        // The job instance which the fence names is not available.
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.5@-@0", null, "192.168.1.5")));
        singleShardingJobFacade.getShardingContexts();
        // The fence is left behind, so the server IP decides.
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0", null, "192.168.1.3")));
        when(shardingService.isFenceLeftBehind(0)).thenReturn(true);
        singleShardingJobFacade.getShardingContexts();
        verify(shardingService, never()).replaceFence(eq(0), anyString(), anyString());
    }
    
    @Test
    void assertGetShardingContextDoesNotTakeItemOverWhenLocalJobInstanceCannotRunJob() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).label("gray").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.3@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2");
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        // Another job instance on the local server has the label of the job, and the local one does not.
        lenient().when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("3");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("192.168.1.3@-@0", "gray", "192.168.1.3"),
                new JobInstance("192.168.1.2@-@1", "gray", "192.168.1.2")));
        ShardingContexts withoutItem = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(executionContextService.getJobShardingContext(Collections.emptyList())).thenReturn(withoutItem);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(withoutItem));
        verify(shardingService, never()).replaceFence(eq(0), anyString(), anyString());
    }
    
    @Test
    void assertGetShardingContextLeavesItemOfShardingToServerWhichNextServerIpNames() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.2@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.3");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("3");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0", null, "192.168.1.3")));
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        ShardingContexts withoutItem = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        ShardingContexts withItem = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.singletonMap(0, ""));
        lenient().when(executionContextService.getJobShardingContext(Collections.emptyList())).thenReturn(withoutItem);
        lenient().when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(withItem);
        // The fence is the one of the sharding, while the server IP names another server, whose job instance takes the item over.
        assertThat(singleShardingJobFacade.getShardingContexts(), is(withoutItem));
        // The server IP names the server of the holder.
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.2@-@0", null, "192.168.1.2")));
        assertThat(singleShardingJobFacade.getShardingContexts(), is(withItem));
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.3");
        // No available job instance on that server can take it over.
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.2@-@0", null, "192.168.1.2")));
        assertThat(singleShardingJobFacade.getShardingContexts(), is(withItem));
        // The fence has been written since the sharding, so it decides.
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0", null, "192.168.1.3")));
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("2");
        assertThat(singleShardingJobFacade.getShardingContexts(), is(withItem));
    }
    
    private void givenServerIpOfLocalJobInstance(final String shardingToken, final String holderServerIp) {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("3:192.168.1.3@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn(shardingToken);
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.3@-@0", null, holderServerIp)));
        lenient().when(executionContextService.getJobShardingContext(any())).thenReturn(new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap()));
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
    }
    
    @Test
    void assertGetShardingContextWhenIsFailoverDisableAndNoNeedShardingWithoutNextIP() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.isNeedSharding()).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null);
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        
        verify(shardingService, times(1)).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenIsFailoverDisableAndNoNeedShardingWithNextIP() {
        final ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.isNeedSharding()).thenReturn(false);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2");
        JobInstance jobInstance = createJobInstance("192.168.1.2");
        JobRegistry jobRegistry = JobRegistry.getInstance();
        jobRegistry.addJobInstance("test_job", jobInstance);
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        
        verify(shardingService, times(0)).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenNextJobInstanceHasJobLabel() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).label("gray").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2");
        JobInstance jobInstance = new JobInstance("192.168.1.2@-@0", "gray", "192.168.1.2");
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(jobInstance, new JobInstance("192.168.1.4@-@0", "gray", "192.168.1.4")));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService, times(0)).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenNextJobInstanceIsOtherJobInstanceWithJobLabel() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).label("gray").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.4");
        JobInstance jobInstance = new JobInstance("192.168.1.2@-@0", "gray", "192.168.1.2");
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(jobInstance, new JobInstance("192.168.1.4@-@0", "gray", "192.168.1.4")));
        when(executionContextService.getJobShardingContext(Collections.emptyList())).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService, times(0)).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenNextJobInstanceDoesNotHaveJobLabel() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).label("gray").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.3");
        JobInstance blueJobInstance = new JobInstance("192.168.1.3@-@0", "blue", "192.168.1.3");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("192.168.1.2@-@0", "gray", "192.168.1.2"), blueJobInstance));
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenNextJobInstanceIsOfflineAndJobHasLabel() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).label("gray").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.9");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("192.168.1.2@-@0", "gray", "192.168.1.2")));
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenNextJobInstanceIsOfflineAndJobLabelIsNonBreakingSpace() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).label(NON_BREAKING_SPACE).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.9");
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("192.168.1.2@-@0", null, "192.168.1.2"));
        when(executionContextService.getJobShardingContext(Collections.emptyList())).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService, times(0)).shardingIfNecessary();
        verify(instanceService, times(0)).getAvailableJobInstances();
    }
    
    @Test
    void assertGetShardingContextWhenJobInstanceSharesServerIpWithNextJobInstanceButCannotRunJob() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).label("gray").build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn("192.168.1.2");
        JobInstance blueJobInstance = new JobInstance("192.168.1.2@-@1", "blue", "192.168.1.2");
        JobRegistry.getInstance().addJobInstance("test_job", blueJobInstance);
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(new JobInstance("192.168.1.2@-@0", "gray", "192.168.1.2"), blueJobInstance));
        when(executionContextService.getJobShardingContext(Collections.emptyList())).thenReturn(shardingContexts);
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService, times(0)).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenIsFailoverDisableAndNeedSharding() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Collections.singletonList(0));
        when(shardingService.isNeedSharding()).thenReturn(true);
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        
        assertThat(singleShardingJobFacade.getShardingContexts(), is(shardingContexts));
        
        verify(shardingService).shardingIfNecessary();
    }
    
    @Test
    void assertMisfireIfRunning() {
        when(executionService.misfireIfHasRunningItems(Arrays.asList(0, 1))).thenReturn(true);
        assertThat(singleShardingJobFacade.misfireIfRunning(Arrays.asList(0, 1)), is(true));
    }
    
    @Test
    void assertClearMisfire() {
        singleShardingJobFacade.clearMisfire(Arrays.asList(0, 1));
        verify(executionService).clearMisfire(Arrays.asList(0, 1));
    }
    
    @Test
    void assertIsNeedSharding() {
        when(shardingService.isNeedSharding()).thenReturn(true);
        assertThat(singleShardingJobFacade.isNeedSharding(), is(true));
    }
    
    @Test
    void assertBeforeJobExecuted() {
        singleShardingJobFacade.beforeJobExecuted(new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap()));
        verify(caller, times(2)).before();
        assertThat(orderResult.toString(), is("l2l1"));
    }
    
    @Test
    void assertAfterJobExecuted() {
        singleShardingJobFacade.afterJobExecuted(new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.emptyMap()));
        verify(caller, times(2)).after();
        assertThat(orderResult.toString(), is("l2l1"));
    }
    
    @Test
    void assertPostJobExecutionEvent() {
        singleShardingJobFacade.postJobExecutionEvent(null);
        verify(jobTracingEventBus).post(null);
    }
}
