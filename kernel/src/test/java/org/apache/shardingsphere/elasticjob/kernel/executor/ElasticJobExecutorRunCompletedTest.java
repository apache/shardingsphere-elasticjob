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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.JobErrorHandlerReloader;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.fixture.executor.ClassedFooJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The run of a job is registered as completed once its sharding items have completed, even if an execution throws, and the job is not running any more at the end of its run.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ElasticJobExecutorRunCompletedTest {
    
    // The job is named after this test, as other tests leave the job of their own name in the registry of the jobs.
    private static final String JOB_NAME = "run_completed_test_job";
    
    @Mock
    private FooJob fooJob;
    
    @Mock
    private JobFacade jobFacade;
    
    @Mock
    private JobRuntimeService jobRuntimeService;
    
    @Mock
    private ClassedFooJobExecutor jobItemExecutor;
    
    @Mock
    private JobErrorHandlerReloader jobErrorHandlerReloader;
    
    @Mock
    private JobErrorHandler jobErrorHandler;
    
    private final Collection<ElasticJobExecutor> executors = new LinkedList<>();
    
    private ElasticJobExecutor elasticJobExecutor;
    
    @BeforeEach
    void setUp() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder(JOB_NAME, 3)
                .cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").jobParameter("param").failover(true).misfire(false).jobErrorHandlerType("FOO").description("desc").build();
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(jobConfig);
        when(jobFacade.getJobRuntimeService()).thenReturn(jobRuntimeService);
        lenient().when(jobFacade.registerRunningNode(anyInt(), any())).thenReturn(true);
        elasticJobExecutor = createExecutor(jobConfig);
    }
    
    @AfterEach
    void tearDown() {
        executors.forEach(ElasticJobExecutor::shutdown);
        JobRegistry.getInstance().shutdown(JOB_NAME);
    }
    
    @Test
    void assertExecuteCompletesJobListenersAndKeepsTheFailureWhichAbortedTheExecution() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        IllegalStateException failure = new IllegalStateException("aborted");
        doThrow(failure).when(jobFacade).registerJobBegin(shardingContexts);
        doThrow(new IllegalStateException("listener")).when(jobFacade).completeJobListeners(shardingContexts);
        assertSame(failure, assertThrows(IllegalStateException.class, elasticJobExecutor::execute));
        verify(jobFacade).completeJobListeners(shardingContexts);
    }
    
    @Test
    void assertRegisterRunCompletedWithoutInterruptedFlag() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        AtomicBoolean interruptedWhenRegistered = new AtomicBoolean(true);
        doAnswer(invocation -> {
            interruptedWhenRegistered.set(Thread.currentThread().isInterrupted());
            return null;
        }).when(jobFacade).registerRunCompleted(any());
        Thread.currentThread().interrupt();
        try {
            elasticJobExecutor.execute();
        } finally {
            Thread.interrupted();
        }
        // The registry center is called without the interrupted flag, as the completion of the sharding items is.
        assertFalse(interruptedWhenRegistered.get());
    }
    
    @Test
    void assertExecuteResetsJobRunningWhenRegisteringCompletedItemsFails() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.isExecutionFenced(anyLong(), eq(1), anyLong())).thenReturn(true);
        doThrow(new IllegalStateException("The registry center is unavailable.")).when(jobFacade).registerShardingItemsCompleted(any(), any());
        JobRegistry.getInstance().setJobRunning(JOB_NAME, true);
        assertThrows(IllegalStateException.class, () -> elasticJobExecutor.execute());
        // The job is not left running though the registry center has failed to record the completion, as it would misfire from then on.
        assertFalse(JobRegistry.getInstance().isJobRunning(JOB_NAME));
        // The run is not registered as completed either, as none of its sharding items has been recorded as completed.
        verify(jobFacade, never()).registerRunCompleted(any());
    }
    
    @Test
    void assertFailoverCheckSeesJobNotRunningOnceItsRunHasCompleted() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        AtomicBoolean runningWhenFailoverChecked = new AtomicBoolean(true);
        doAnswer(invocation -> {
            runningWhenFailoverChecked.set(JobRegistry.getInstance().isJobRunning(JOB_NAME));
            return null;
        }).when(jobFacade).failoverIfNecessary();
        JobRegistry.getInstance().setJobRunning(JOB_NAME, true);
        elasticJobExecutor.execute();
        // The failover of the sharding items which the run has not run is checked only while the job is not running, so it must not see the job as running.
        assertFalse(runningWhenFailoverChecked.get());
    }
    
    @Test
    void assertExecuteResetsJobRunningWhenShardingItemsAreEmpty() {
        ShardingContexts shardingContexts = new ShardingContexts(createTaskId(ExecutionType.READY, "0"), JOB_NAME, 1, "", Collections.emptyMap());
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        JobRegistry.getInstance().setJobRunning(JOB_NAME, true);
        elasticJobExecutor.execute();
        // No sharding item is executing, so the job which kept items on an earlier execution is not running any more.
        assertFalse(JobRegistry.getInstance().isJobRunning(JOB_NAME));
    }
    
    @Test
    void assertRegisterRunCompletedAfterMisfiredExecutions() {
        final ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        elasticJobExecutor.execute();
        InOrder inOrder = inOrder(jobFacade);
        inOrder.verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
        inOrder.verify(jobFacade).clearMisfire(shardingContexts.getShardingItemParameters().keySet());
        inOrder.verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
        inOrder.verify(jobFacade).registerRunCompleted(any());
        verify(jobFacade).registerRunCompleted(any());
    }
    
    @Test
    void assertRegisterRunCompletedOnceWhenNoMisfire() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        elasticJobExecutor.execute();
        verify(jobFacade).registerJobCompleted(any(ShardingContexts.class), any());
        verify(jobFacade).registerRunCompleted(any());
    }
    
    @Test
    void assertDoesNotRegisterRunCompletedWhenMisfiredAtStart() {
        final ShardingContexts shardingContexts = createMultipleShardingContexts();
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true);
        elasticJobExecutor.execute();
        verify(jobFacade, never()).registerRunCompleted(any());
    }
    
    @Test
    void assertRegisterRunCompletedWithLocalServerIpReadWhenRunBegins() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        JobInstance jobInstance = new JobInstance();
        jobInstance.setServerIp("192.168.1.2");
        JobRegistry.getInstance().addJobInstance(JOB_NAME, jobInstance);
        // The local instance leaves the registry once the completion is registered, as an instance which is shutting down does.
        doAnswer(invocation -> {
            JobRegistry.getInstance().shutdown(JOB_NAME);
            return null;
        }).when(jobFacade).registerJobCompleted(any(), any());
        elasticJobExecutor.execute();
        // The local instance is read when the run begins, so the rotation can still skip it after it has left the registry.
        verify(jobFacade).registerRunCompleted("192.168.1.2");
    }
    
    @Test
    void assertRegisterRunCompletedWithoutLocalServerIpWhenInstanceIsNotRegistered() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        elasticJobExecutor.execute();
        verify(jobFacade).registerRunCompleted(null);
    }
    
    @Test
    @Timeout(10)
    void assertRegisterRunCompletedWhenSingleShardingItemThrowsWithoutTimeout() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        doThrow(new IllegalStateException("job failure")).when(jobItemExecutor).process(any(), any(), any(), any());
        doThrow(new JobSystemException("error handler failure")).when(jobErrorHandler).handleException(any(), any());
        ElasticJobExecutor executor = createExecutorWithJobErrorHandler();
        assertThrows(JobSystemException.class, executor::execute);
        verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
        // The run is registered even though the execution has thrown, so that the rotation of a single sharding job moves on.
        verify(jobFacade).registerRunCompleted(any());
    }
    
    @Test
    @Timeout(10)
    void assertRegisterRunCompletedFailureIsSuppressedWhenExecutionThrows() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        doThrow(new IllegalStateException("job failure")).when(jobItemExecutor).process(any(), any(), any(), any());
        doThrow(new JobSystemException("error handler failure")).when(jobErrorHandler).handleException(any(), any());
        doThrow(new IllegalStateException("registry center failure")).when(jobFacade).registerRunCompleted(any());
        ElasticJobExecutor executor = createExecutorWithJobErrorHandler();
        JobSystemException actual = assertThrows(JobSystemException.class, executor::execute);
        // The failure of the registry center does not replace the failure of the job, which keeps it as a suppressed exception.
        assertThat(actual.getMessage(), is("error handler failure"));
        assertThat(actual.getSuppressed().length, is(1));
        assertThat(actual.getSuppressed()[0].getMessage(), is("registry center failure"));
    }
    
    @Test
    @Timeout(10)
    void assertRegisterRunCompletedErrorIsSuppressedWhenExecutionThrows() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        doThrow(new IllegalStateException("job failure")).when(jobItemExecutor).process(any(), any(), any(), any());
        doThrow(new JobSystemException("error handler failure")).when(jobErrorHandler).handleException(any(), any());
        doThrow(new AssertionError("registry center failure")).when(jobFacade).registerRunCompleted(any());
        ElasticJobExecutor executor = createExecutorWithJobErrorHandler();
        JobSystemException actual = assertThrows(JobSystemException.class, executor::execute);
        // An error of the registry center is kept as a suppressed exception too, so it does not replace the failure of the job.
        assertThat(actual.getMessage(), is("error handler failure"));
        assertThat(actual.getSuppressed().length, is(1));
        assertThat(actual.getSuppressed()[0].getMessage(), is("registry center failure"));
    }
    
    @Test
    @Timeout(10)
    void assertRegisterRunCompletedOnceWhenMisfiredExecutionThrows() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        doNothing().doThrow(new IllegalStateException("misfired job failure")).when(jobItemExecutor).process(any(), any(), any(), any());
        doThrow(new JobSystemException("error handler failure")).when(jobErrorHandler).handleException(any(), any());
        ElasticJobExecutor executor = createExecutorWithJobErrorHandler();
        assertThrows(JobSystemException.class, executor::execute);
        // The first execution has completed the run, so the run is registered once, though its misfired execution has thrown.
        verify(jobFacade).registerRunCompleted(any());
    }
    
    private ElasticJobExecutor createExecutorWithJobErrorHandler() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder(JOB_NAME, 3).cron("0/1 * * * * ?").failover(false).jobErrorHandlerType("FOO").executionTimeoutMillis(0L).build();
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(jobConfig);
        ElasticJobExecutor result = createExecutor(jobConfig);
        when(jobErrorHandlerReloader.getJobErrorHandler()).thenReturn(jobErrorHandler);
        ReflectionUtils.setFieldValue(result, "jobErrorHandlerReloader", jobErrorHandlerReloader);
        return result;
    }
    
    private ElasticJobExecutor createExecutor(final JobConfiguration jobConfig) {
        ElasticJobExecutor result = new ElasticJobExecutor(fooJob, jobConfig, jobFacade);
        ReflectionUtils.setFieldValue(result, "jobItemExecutor", jobItemExecutor);
        executors.add(result);
        return result;
    }
    
    private String createTaskId(final ExecutionType executionType, final String items) {
        return String.join("@-@", JOB_NAME, items, executionType.name(), "127.0.0.1", "1");
    }
    
    private ShardingContexts createSingleShardingContexts() {
        return createSingleShardingContexts(ExecutionType.READY);
    }
    
    private ShardingContexts createSingleShardingContexts(final ExecutionType executionType) {
        Map<Integer, String> map = new HashMap<>(1, 1);
        map.put(0, "A");
        return new ShardingContexts(createTaskId(executionType, "0"), JOB_NAME, 1, "", map);
    }
    
    private ShardingContexts createMultipleShardingContexts() {
        Map<Integer, String> map = new HashMap<>(2, 1);
        map.put(0, "A");
        map.put(1, "B");
        return new ShardingContexts(createTaskId(ExecutionType.READY, "0,1"), JOB_NAME, 2, "", map);
    }
    
    private void prepareForIsNotMisfire(final JobFacade jobFacade, final ShardingContexts shardingContexts) {
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false);
        lenient().when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false);
    }
}
