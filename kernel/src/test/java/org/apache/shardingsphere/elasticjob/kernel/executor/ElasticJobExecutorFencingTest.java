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

package org.apache.shardingsphere.elasticjob.kernel.executor;

import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.fixture.executor.ClassedFooJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ElasticJobExecutorFencingTest {
    
    @Mock
    private FooJob fooJob;
    
    private JobConfiguration jobConfig;
    
    @Mock
    private JobFacade jobFacade;
    
    @Mock
    private JobRuntimeService jobRuntimeService;
    
    @Mock
    private ClassedFooJobExecutor jobItemExecutor;
    
    private ElasticJobExecutor elasticJobExecutor;
    
    @BeforeEach
    void setUp() {
        // The registry of the jobs is static, so a job instance which another test has left in it would make the executor write running nodes here.
        JobRegistry.getInstance().shutdown("test_job");
        jobConfig = createJobConfiguration();
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(jobConfig);
        when(jobFacade.getJobRuntimeService()).thenReturn(jobRuntimeService);
        // The running node of a sharding item is registered as it starts, which the tests which do not check it leave to succeed.
        lenient().when(jobFacade.registerRunningNode(anyInt(), any())).thenReturn(true);
        elasticJobExecutor = new ElasticJobExecutor(fooJob, jobConfig, jobFacade);
        ReflectionUtils.setFieldValue(elasticJobExecutor, "jobItemExecutor", jobItemExecutor);
    }
    
    @AfterEach
    void tearDown() {
        // The registry of the jobs is static, so the job instance which a test has registered is removed.
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    private JobConfiguration createJobConfiguration() {
        return JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").jobParameter("param").failover(true).misfire(false).jobErrorHandlerType("FOO").description("desc").build();
    }
    
    @Test
    void assertExecuteChecksFencingWithConnectionVersionOfExecution() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        AtomicLong connectionVersion = new AtomicLong(7L);
        when(jobFacade.getRegistryCenterConnectionVersion()).thenAnswer(invocation -> connectionVersion.get());
        // The connection changes once the run has begun, so the checks tell the version of the execution from the current one.
        doAnswer(invocation -> {
            connectionVersion.incrementAndGet();
            return null;
        }).when(jobFacade).registerJobBegin(shardingContexts);
        // The job instance is registered, so the execution is monitored, and the fence is checked before the running node is written and again after it.
        addJobInstanceToRegistry();
        elasticJobExecutor.execute();
        verify(jobFacade, times(2)).isExecutionFenced(eq(7L), eq(shardingContexts.getShardingItemParameters().keySet().iterator().next()), anyLong());
        verify(jobItemExecutor).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
    }
    
    @Test
    void assertMisfiredExecutionIsFencedByConnectionOfItsStart() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        AtomicLong connectionVersion = new AtomicLong(7L);
        when(jobFacade.getRegistryCenterConnectionVersion()).thenAnswer(invocation -> connectionVersion.get());
        // The connection is lost and re-established while the run executes, then the misfired execution follows.
        doAnswer(invocation -> {
            connectionVersion.set(9L);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        elasticJobExecutor.execute();
        verify(jobFacade).isExecutionFenced(eq(9L), eq(0), anyLong());
        verify(jobItemExecutor, times(2)).process(any(), any(), any(), any());
    }
    
    @Test
    void assertMisfireFlagIsLeftWhileConnectionIsUnavailable() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        AtomicLong connectionVersion = new AtomicLong(7L);
        when(jobFacade.getRegistryCenterConnectionVersion()).thenAnswer(invocation -> connectionVersion.get());
        // The connection is lost while the run executes, and is not re-established yet.
        doAnswer(invocation -> {
            connectionVersion.set(JobFacade.UNAVAILABLE_CONNECTION_VERSION);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        elasticJobExecutor.execute();
        verify(jobFacade, never()).clearMisfire(any());
        verify(jobItemExecutor).process(any(), any(), any(), any());
    }
    
    @Test
    void assertMisfireFlagIsLeftWhenSessionIsLostWhileMisfiredExecutionWaits() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        AtomicLong connectionVersion = new AtomicLong(7L);
        when(jobFacade.getRegistryCenterConnectionVersion()).thenAnswer(invocation -> connectionVersion.get());
        // The first wait is the one of the run, the second one the wait of the misfired execution, which the session is lost during.
        when(jobFacade.awaitRegistryCenterReconnection(7L)).thenReturn(false).thenAnswer(invocation -> {
            connectionVersion.set(JobFacade.UNAVAILABLE_CONNECTION_VERSION);
            return true;
        });
        elasticJobExecutor.execute();
        verify(jobFacade, never()).clearMisfire(any());
    }
    
    @Test
    void assertExecuteChecksAndCarriesFencingTokenOfEachShardingItem() {
        Map<Integer, String> shardingItemParameters = new HashMap<>(2, 1);
        shardingItemParameters.put(0, "A");
        shardingItemParameters.put(1, "B");
        ShardingContexts shardingContexts = new ShardingContexts("test_job@-@0,1@-@READY@-@127.0.0.1@-@1", "test_job", 3, "param", shardingItemParameters);
        Map<Integer, Long> fencingTokens = new HashMap<>(2, 1);
        fencingTokens.put(0, 4L);
        fencingTokens.put(1, 9L);
        shardingContexts.setFencingTokens(fencingTokens);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        elasticJobExecutor.execute();
        // The sharding items were assigned at different times, so each execution is checked with the token of its own sharding item, and carries it to the job.
        verify(jobFacade).isExecutionFenced(anyLong(), eq(0), eq(4L));
        verify(jobFacade).isExecutionFenced(anyLong(), eq(1), eq(9L));
        verify(jobItemExecutor).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), argThat(each -> 0 == each.getShardingItem() && 4L == each.getFencingToken()));
        verify(jobItemExecutor).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), argThat(each -> 1 == each.getShardingItem() && 9L == each.getFencingToken()));
    }
    
    @Test
    void assertExecuteDoesNotRunFencedShardingItem() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.isExecutionFenced(anyLong(), anyInt(), anyLong())).thenReturn(true);
        elasticJobExecutor.execute();
        verify(jobItemExecutor, never()).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), anyString());
    }
    
    @Test
    void assertExecuteHandsFencedFailoverItemBackToFailoverItems() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.FAILOVER);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.isExecutionFenced(anyLong(), anyInt(), anyLong())).thenReturn(true);
        String jobInstanceId = addJobInstanceToRegistry();
        elasticJobExecutor.execute();
        verify(jobFacade).rearmFailoverItemIfOwned(0, jobInstanceId);
    }
    
    @Test
    void assertExecuteHandsBackFailoverItemInterruptedByConnectionLoss() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.FAILOVER);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        final String jobInstanceId = addJobInstanceToRegistry();
        // The connection is lost while the sharding item executes, which interrupts it.
        doAnswer(invocation -> {
            elasticJobExecutor.interruptRunningItems();
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        elasticJobExecutor.execute();
        verify(jobFacade).rearmFailoverItemIfOwned(0, jobInstanceId);
        verify(jobFacade, never()).registerJobCompleted(any(), any());
        verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
        verify(jobFacade).releaseRunningNodeIfOwned(0, jobInstanceId);
    }
    
    @Test
    void assertExecuteCompletesReadyItemInterruptedByConnectionLoss() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        final String jobInstanceId = addJobInstanceToRegistry();
        doAnswer(invocation -> {
            elasticJobExecutor.interruptRunningItems();
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        elasticJobExecutor.execute();
        verify(jobFacade, never()).rearmFailoverItemIfOwned(anyInt(), any());
        verify(jobFacade).registerJobCompleted(shardingContexts, jobInstanceId);
    }
    
    @Test
    void assertExecuteRestoresInterruptionOfShutdownAfterConnectionLossInterruptedTheRun() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        AtomicBoolean interruptedByLoss = new AtomicBoolean();
        doAnswer(invocation -> {
            // The connection is lost, which interrupts the sharding item. It carries on, and then the shutdown of the job interrupts it.
            Thread listener = new Thread(elasticJobExecutor::interruptRunningItems);
            listener.start();
            Uninterruptibles.joinUninterruptibly(listener);
            interruptedByLoss.set(Thread.interrupted());
            elasticJobExecutor.prepareShutdown();
            Thread.currentThread().interrupt();
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        try {
            elasticJobExecutor.execute();
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertTrue(interruptedByLoss.get());
    }
    
    @Test
    void assertExecuteDoesNotHandBackFencedReadyItem() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        when(jobFacade.isExecutionFenced(anyLong(), anyInt(), anyLong())).thenReturn(true);
        elasticJobExecutor.execute();
        verify(jobFacade, never()).rearmFailoverItemIfOwned(anyInt(), any());
    }
    
    @Test
    void assertExecuteDoesNotRegisterJobCompletedForFencedShardingItem() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.isExecutionFenced(anyLong(), anyInt(), anyLong())).thenReturn(true);
        elasticJobExecutor.execute();
        // The running node of a fenced sharding item may belong to another instance by now, so the job must not remove the nodes of all its items.
        verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
        verify(jobFacade, never()).registerRunCompleted(any());
    }
    
    @Test
    void assertExecuteDoesNotRegisterFencedShardingItemAsSucceeded() {
        ShardingContexts shardingContexts = createTwoShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.isExecutionFenced(anyLong(), eq(0), anyLong())).thenReturn(true);
        elasticJobExecutor.execute();
        // The fenced sharding item is not run, so its round is not completed, and the other one completes its round once.
        verify(jobFacade, never()).registerShardingItemSucceeded(0);
        verify(jobFacade).registerShardingItemSucceeded(1);
    }
    
    @Test
    void assertExecuteDoesNotRegisterShardingItemWhichDoesNotStartAsSucceeded() {
        ShardingContexts shardingContexts = createTwoShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        elasticJobExecutor.shutdown();
        elasticJobExecutor.execute();
        verify(jobItemExecutor, never()).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        verify(jobFacade, never()).registerShardingItemSucceeded(anyInt());
    }
    
    @Test
    void assertExecuteDoesNotRegisterJobBeginWhenConnectionChangedBeforeBegin() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.getRegistryCenterConnectionVersion()).thenReturn(0L, 1L);
        when(jobFacade.isExecutionFenced(anyLong(), anyInt(), anyLong())).thenReturn(true);
        elasticJobExecutor.execute();
        // Another instance may have written the running nodes of the sharding items since the execution began, so they are not overwritten, and the items do not run.
        verify(jobFacade, never()).registerJobBegin(shardingContexts);
        verify(jobItemExecutor, never()).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
    }
    
    @Test
    void assertExecuteDoesNotRegisterJobBeginWhenConnectionIsUnavailable() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.getRegistryCenterConnectionVersion()).thenReturn(JobFacade.UNAVAILABLE_CONNECTION_VERSION);
        when(jobFacade.isExecutionFenced(anyLong(), anyInt(), anyLong())).thenReturn(true);
        elasticJobExecutor.execute();
        // The running nodes cannot be written while the registry center is unavailable, and the sharding items of the execution are fenced.
        verify(jobFacade, never()).registerJobBegin(shardingContexts);
        verify(jobItemExecutor, never()).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
    }
    
    @Test
    void assertExecuteRegistersRunningNodesOfShardingItemsWhichDoNotStartWhenRunBegins() {
        ShardingContexts shardingContexts = createTwoShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        String jobInstanceId = addJobInstanceToRegistry();
        when(jobFacade.isItemAssignedTo(0, jobInstanceId)).thenReturn(true);
        when(jobFacade.isItemAssignedTo(1, jobInstanceId)).thenReturn(true);
        elasticJobExecutor.shutdown();
        elasticJobExecutor.execute();
        // The pool is shut down, so neither sharding item starts. Under failover their running nodes are written as the run begins, so that they are there for the
        // failover of another instance once the sharding items are dropped.
        verify(jobItemExecutor, never()).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        verify(jobFacade).registerRunningNode(0, jobInstanceId);
        verify(jobFacade).registerRunningNode(1, jobInstanceId);
    }
    
    @Test
    void assertExecuteDoesNotRegisterRunningNodeOfShardingItemWhichIsNotAssignedWhenRunBegins() {
        ShardingContexts shardingContexts = createTwoShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        String jobInstanceId = addJobInstanceToRegistry();
        when(jobFacade.isItemAssignedTo(0, jobInstanceId)).thenReturn(false);
        when(jobFacade.isItemAssignedTo(1, jobInstanceId)).thenReturn(true);
        elasticJobExecutor.shutdown();
        elasticJobExecutor.execute();
        // Sharding item 0 is assigned to another job instance, so its running node is left to that instance, and the one of sharding item 1 is written.
        verify(jobFacade, never()).registerRunningNode(eq(0), any());
        verify(jobFacade).registerRunningNode(1, jobInstanceId);
    }
    
    @Test
    void assertShutdownKeepsRunningNodesOfShardingItemsWhichAreNotStartedUnderFailover() {
        ShardingContexts shardingContexts = createTwoShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        String jobInstanceId = addJobInstanceToRegistry();
        when(jobFacade.isItemAssignedTo(0, jobInstanceId)).thenReturn(true);
        when(jobFacade.isItemAssignedTo(1, jobInstanceId)).thenReturn(true);
        elasticJobExecutor.prepareShutdown();
        elasticJobExecutor.shutdown();
        elasticJobExecutor.execute();
        verify(jobItemExecutor, never()).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        // The job is shut down, so the sharding items which have not started are dropped, and their running nodes are kept for the failover of another instance.
        // Their failover is not completed either, as a sharding item which this job instance had taken over by failover is taken over again through its failover
        // node, once this job instance has left.
        verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), anyString());
        verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
        verify(jobFacade, never()).updateFailoverCompleteIfOwned(anyInt(), anyString());
    }
    
    @Test
    void assertExecuteKeepsRunningNodesAndFailoverOfShardingItemsWhichAreNotStartedWhenJobIsNotShutDown() {
        ShardingContexts shardingContexts = createTwoShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        addJobInstanceToRegistry();
        // Only the pool is shut down, not the job. A job with failover keeps the running nodes, and the failover nodes, of the sharding items which have not
        // started, even though neither sharding item is assigned to this job instance, which the facade answers by default. Only a job which is shut down releases
        // the running nodes of the sharding items which are no longer assigned to it.
        elasticJobExecutor.shutdown();
        elasticJobExecutor.execute();
        verify(jobItemExecutor, never()).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), anyString());
        verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
        verify(jobFacade, never()).updateFailoverCompleteIfOwned(anyInt(), anyString());
    }
    
    @Test
    void assertShutdownReleasesRunningNodesOfShardingItemsWhichAreNotStartedAndNoLongerAssigned() {
        ShardingContexts shardingContexts = createTwoShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        final String jobInstanceId = addJobInstanceToRegistry();
        // Both sharding items have been assigned to other job instances since the run began, so the running nodes of this job instance are released.
        elasticJobExecutor.prepareShutdown();
        elasticJobExecutor.shutdown();
        elasticJobExecutor.execute();
        verify(jobFacade).releaseRunningNodeIfOwned(0, jobInstanceId);
        verify(jobFacade).releaseRunningNodeIfOwned(1, jobInstanceId);
        // Only the running nodes are released. The failover nodes of the sharding items stay, so that the failover of another instance still takes them over.
        verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
        verify(jobFacade, never()).updateFailoverCompleteIfOwned(anyInt(), anyString());
    }
    
    private ShardingContexts createTwoShardingContexts() {
        Map<Integer, String> map = new HashMap<>(2, 1);
        map.put(0, "A");
        map.put(1, "B");
        return new ShardingContexts("test_job@-@0@-@READY@-@127.0.0.1@-@1", "test_job", 2, "", map);
    }
    
    private String addJobInstanceToRegistry() {
        JobRegistry.getInstance().addJobInstance("test_job", JobInstance.createLocalInstance());
        return JobRegistry.getInstance().getJobInstance("test_job").getJobInstanceId();
    }
    
    private ShardingContexts createSingleShardingContexts(final ExecutionType executionType) {
        Map<Integer, String> map = new HashMap<>(1, 1);
        map.put(0, "A");
        return new ShardingContexts("test_job@-@0@-@" + executionType.name() + "@-@127.0.0.1@-@1", "test_job", 1, "", map);
    }
    
    private void prepareForIsNotMisfire(final JobFacade jobFacade, final ShardingContexts shardingContexts) {
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false);
        lenient().when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false);
    }
}
