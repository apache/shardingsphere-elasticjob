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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.executor.threadpool.ExecutorServiceReloader;
import org.apache.shardingsphere.elasticjob.kernel.fixture.executor.ClassedFooJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent.ExecutionSource;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ElasticJobExecutorRunningNodeTest {
    
    // The job is named after this test, as other tests leave the job of their own name in the registry of the jobs.
    private static final String JOB_NAME = "running_node_test_job";
    
    private static final String JOB_INSTANCE_ID = "127.0.0.1@-@running-node-test";
    
    @Mock
    private FooJob fooJob;
    
    @Mock
    private JobFacade jobFacade;
    
    @Mock
    private JobRuntimeService jobRuntimeService;
    
    @Mock
    private ClassedFooJobExecutor jobItemExecutor;
    
    private final Collection<ElasticJobExecutor> executors = new LinkedList<>();
    
    @BeforeEach
    void setUp() {
        when(jobFacade.getJobRuntimeService()).thenReturn(jobRuntimeService);
        when(jobFacade.registerRunningNode(anyInt(), any())).thenReturn(true);
    }
    
    @AfterEach
    void tearDown() {
        executors.forEach(ElasticJobExecutor::shutdown);
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> executors.stream().noneMatch(each -> each.isProcessingItems(Collections.emptySet())));
        JobRegistry.getInstance().shutdown(JOB_NAME);
        findKeptExecutionsByJobName().remove(JOB_NAME);
        synchronized (ReflectionUtils.getStaticFieldValue(ElasticJobExecutor.class, "RUNNING_LOCK")) {
            ((Map<?, ?>) ReflectionUtils.getStaticFieldValue(ElasticJobExecutor.class, "EXECUTIONS_IN_PROGRESS")).remove(JOB_NAME);
            ((Map<?, ?>) ReflectionUtils.getStaticFieldValue(ElasticJobExecutor.class, "ACTIVE_EXECUTORS")).remove(JOB_NAME);
        }
    }
    
    @Test
    void assertExecuteThrowsWhenRegisterRunCompletedFailsAndRunHasNotFailed() {
        final ShardingContexts shardingContexts = prepareShardingContexts(ExecutionType.READY, 0);
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(false, true, 0L));
        IllegalStateException expected = new IllegalStateException("The registry center is unavailable.");
        doThrow(expected).when(jobFacade).registerRunCompleted(any());
        JobRegistry.getInstance().setJobRunning(JOB_NAME, true);
        IllegalStateException actual = assertThrows(IllegalStateException.class, executor::execute);
        assertSame(expected, actual);
        assertThat(actual.getSuppressed().length, is(0));
        verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
        verify(jobFacade).registerRunCompleted(any());
        assertFalse(JobRegistry.getInstance().isJobRunning(JOB_NAME));
    }
    
    @Test
    void assertExecuteDoesNotWriteRunningNodesWithoutMonitorExecution() {
        prepareShardingContexts(ExecutionType.READY, 0, 1);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, false, 0L));
        executor.prepareShutdown();
        executor.shutdown();
        executor.execute();
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        verify(jobFacade, never()).isItemAssignedTo(anyInt(), any());
        verify(jobFacade, never()).registerRunningNode(anyInt(), any());
        verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), any());
    }
    
    @Test
    void assertExecuteRegistersRunningNodeOfNextShardingItemWhenAssignmentCheckFailsAsRunBegins() {
        prepareShardingContexts(ExecutionType.READY, 0, 1);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
        when(jobFacade.isItemAssignedTo(0, JOB_INSTANCE_ID)).thenThrow(new IllegalStateException("The registry center is unavailable."));
        when(jobFacade.isItemAssignedTo(1, JOB_INSTANCE_ID)).thenReturn(true);
        executor.shutdown();
        assertDoesNotThrow(executor::execute);
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        verify(jobFacade, never()).registerRunningNode(eq(0), any());
        verify(jobFacade).registerRunningNode(1, JOB_INSTANCE_ID);
    }
    
    @Test
    void assertShutdownReleasesRunningNodeOfShardingItemWhenAssignmentCheckFails() {
        prepareShardingContexts(ExecutionType.READY, 0, 1);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
        // The first check is made as the run begins, and the second one when the shutdown decides on the running node of the sharding item which has not started.
        when(jobFacade.isItemAssignedTo(0, JOB_INSTANCE_ID)).thenReturn(true).thenThrow(new IllegalStateException("The registry center is unavailable."));
        when(jobFacade.isItemAssignedTo(1, JOB_INSTANCE_ID)).thenReturn(true);
        executor.prepareShutdown();
        executor.shutdown();
        executor.execute();
        verify(jobFacade).registerRunningNode(0, JOB_INSTANCE_ID);
        verify(jobFacade).registerRunningNode(1, JOB_INSTANCE_ID);
        // The assignment of sharding item 0 cannot be confirmed, so its running node is released, as the one of a fenced sharding item is. Sharding item 1 is still assigned.
        verify(jobFacade).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        verify(jobFacade, never()).releaseRunningNodeIfOwned(eq(1), any());
    }
    
    @Test
    void assertShutdownDoesNotCheckAssignmentOfShardingItemsWithoutJobInstance() {
        prepareShardingContexts(ExecutionType.READY, 0, 1);
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
        executor.prepareShutdown();
        executor.shutdown();
        executor.execute();
        // No job instance was registered as the run began, so no running node was written for the sharding items, and no job instance can be asked about their assignment.
        verify(jobFacade, never()).isItemAssignedTo(anyInt(), any());
        verify(jobFacade, never()).registerRunningNode(anyInt(), any());
        verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), any());
    }
    
    @Test
    void assertExecuteDoesNotRunShardingItemWhenRunningNodeIsNotRegistered() {
        final ShardingContexts shardingContexts = prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
        when(jobFacade.registerRunningNode(0, JOB_INSTANCE_ID)).thenReturn(false);
        executor.execute();
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        verify(jobFacade).registerRunningNode(0, JOB_INSTANCE_ID);
        // The fencing is checked once, as the sharding item is abandoned when its running node is refused, and the node of another job instance is only released if it is owned.
        verify(jobFacade).isExecutionFenced(anyLong(), eq(0), anyLong());
        verify(jobFacade).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        verify(jobFacade, never()).registerJobCompleted(any(), any());
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), contains("Sharding item 0 of job '" + JOB_NAME + "' is not run"));
    }
    
    @ParameterizedTest
    @CsvSource({"ar, EG", "fa, IR", "bn, BD"})
    void assertAbandonedAsFencedMessageUsesAsciiDigits(final String language, final String country) {
        Locale previousLocale = Locale.getDefault(Locale.Category.FORMAT);
        Locale.setDefault(Locale.Category.FORMAT, new Locale(language, country));
        try {
            final ShardingContexts shardingContexts = prepareShardingContexts(ExecutionType.READY, 0);
            registerJobInstance();
            ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
            when(jobFacade.registerRunningNode(0, JOB_INSTANCE_ID)).thenReturn(false);
            executor.execute();
            verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), contains("Sharding item 0 of job '" + JOB_NAME + "' is not run"));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previousLocale);
        }
    }
    
    @Test
    void assertExecuteDoesNotRunShardingItemWhichIsFencedAfterItsRunningNodeIsRegistered() {
        final ShardingContexts shardingContexts = prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
        when(jobFacade.isExecutionFenced(anyLong(), eq(0), anyLong())).thenReturn(false, true);
        executor.execute();
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        verify(jobFacade).registerRunningNode(0, JOB_INSTANCE_ID);
        verify(jobFacade, times(2)).isExecutionFenced(anyLong(), eq(0), anyLong());
        verify(jobFacade, atLeastOnce()).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        verify(jobFacade, never()).registerJobCompleted(any(), any());
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), contains("Sharding item 0 of job '" + JOB_NAME + "' is not run"));
    }
    
    @Test
    @Timeout(30)
    void assertAbandonedShardingItemReleasesRunningNodeWhichItRegisteredAfterAbandonment() throws InterruptedException, ExecutionException, TimeoutException {
        prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 60_000L));
        CountDownLatch registrationReleased = new CountDownLatch(1);
        try {
            executeAbandoningShardingItemWhileItRegistersRunningNode(executor, registrationReleased);
            // The sharding item has not started, and its run is over, so nothing has released the running node which the thread of the sharding item is writing.
            verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), any());
        } finally {
            registrationReleased.countDown();
        }
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> !executor.isProcessingItems(Collections.emptySet()));
        // The sharding item was abandoned before it started, so it never runs, and the running node which it wrote is released by its own thread.
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        verify(jobFacade, times(1)).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
    }
    
    @Test
    @Timeout(30)
    void assertAbandonedShardingItemReleasesRunningNodeWhenItIsFencedAfterAbandonment() throws InterruptedException, ExecutionException, TimeoutException {
        prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 60_000L));
        when(jobFacade.isExecutionFenced(anyLong(), eq(0), anyLong())).thenReturn(false, true);
        CountDownLatch registrationReleased = new CountDownLatch(1);
        try {
            executeAbandoningShardingItemWhileItRegistersRunningNode(executor, registrationReleased);
            verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), any());
        } finally {
            registrationReleased.countDown();
        }
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> !executor.isProcessingItems(Collections.emptySet()));
        // The sharding item is fenced by the second check, after the run has been over, so the node which its thread wrote is released once, and nothing else is written.
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        verify(jobFacade, times(2)).isExecutionFenced(anyLong(), eq(0), anyLong());
        verify(jobFacade, times(1)).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        verify(jobFacade, never()).registerJobCompleted(any(), any());
    }
    
    @Test
    void assertExecuteDoesNotRunShardingItemWhenFencingCannotBeChecked() {
        final ShardingContexts shardingContexts = prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
        when(jobFacade.isExecutionFenced(anyLong(), anyInt(), anyLong())).thenThrow(new IllegalStateException("The registry center is unavailable."));
        assertDoesNotThrow(executor::execute);
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        verify(jobFacade, never()).registerRunningNode(anyInt(), any());
        verify(jobFacade).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        verify(jobFacade, never()).registerJobCompleted(any(), any());
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), contains("Sharding item 0 of job '" + JOB_NAME + "' is not run"));
    }
    
    @Test
    void assertExecuteReleasesRunningNodeAndThrowsWhenRegisteringRunningNodeFails() {
        final ShardingContexts shardingContexts = prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
        IllegalStateException expected = new IllegalStateException("The registry center is unavailable.");
        when(jobFacade.registerRunningNode(0, JOB_INSTANCE_ID)).thenThrow(expected);
        assertSame(expected, assertThrows(IllegalStateException.class, executor::execute));
        // The running node may have been written before the failure, so it is released as far as it belongs to the job instance.
        verify(jobFacade).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        verify(jobFacade, never()).registerJobCompleted(any(), any());
        // The failure is reported for the sharding item, not that the sharding item has not finished.
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), contains("The registry center is unavailable."));
    }
    
    @Test
    @Timeout(30)
    void assertExecuteLogsAndReportsFailureToRegisterRunningNodeOfOneOfSeveralShardingItems() {
        final ShardingContexts shardingContexts = prepareShardingContexts(ExecutionType.READY, 0, 1);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
        when(jobFacade.registerRunningNode(1, JOB_INSTANCE_ID)).thenThrow(new IllegalStateException("The registry center is unavailable."));
        List<String> warnings = collectWarnings(() -> assertDoesNotThrow(executor::execute));
        // Only the failure of the only sharding item of a job reaches the caller, so the failure of one of several is logged, as the task of the sharding item has no reader.
        assertTrue(warnings.contains("Job '" + JOB_NAME + "' sharding item 1 threw an exception, ignore it."));
        verify(jobItemExecutor, times(1)).process(any(), any(), any(), any());
        verify(jobFacade).releaseRunningNodeIfOwned(1, JOB_INSTANCE_ID);
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), contains("The registry center is unavailable."));
    }
    
    @Test
    @Timeout(30)
    void assertExecuteLogsErrorWhichOneOfSeveralShardingItemsThrows() {
        final ShardingContexts shardingContexts = prepareShardingContexts(ExecutionType.READY, 0, 1);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
        when(jobFacade.registerRunningNode(1, JOB_INSTANCE_ID)).thenThrow(new NoClassDefFoundError("org.example.RegistryCenterClient"));
        List<String> warnings = collectWarnings(() -> assertDoesNotThrow(executor::execute));
        // The task of the sharding item has no reader, so an error is logged and does not reach the caller, like an exception.
        assertTrue(warnings.contains("Job '" + JOB_NAME + "' sharding item 1 threw an exception, ignore it."));
        verify(jobItemExecutor, times(1)).process(any(), any(), any(), any());
        // The running node may have been written before the error, so it is released, and the error is reported for the sharding item, like an exception.
        verify(jobFacade).releaseRunningNodeIfOwned(1, JOB_INSTANCE_ID);
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), contains("org.example.RegistryCenterClient"));
    }
    
    @Test
    @Timeout(30)
    void assertExecuteWithTimeoutLogsAndReportsFailureToRegisterRunningNodeOfOneOfSeveralShardingItems() {
        final ShardingContexts shardingContexts = prepareShardingContexts(ExecutionType.READY, 0, 1);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 60_000L));
        when(jobFacade.registerRunningNode(1, JOB_INSTANCE_ID)).thenThrow(new IllegalStateException("The registry center is unavailable."));
        List<String> warnings = collectWarnings(() -> assertDoesNotThrow(executor::execute));
        assertTrue(warnings.contains("Job '" + JOB_NAME + "' sharding item 1 threw an exception, ignore it."));
        verify(jobItemExecutor, times(1)).process(any(), any(), any(), any());
        verify(jobFacade).releaseRunningNodeIfOwned(1, JOB_INSTANCE_ID);
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), contains("The registry center is unavailable."));
    }
    
    @Test
    @Timeout(30)
    void assertReturnedKeptShardingItemIgnoresFailureToCompleteItsFailoverAndRestoresInterruption() throws InterruptedException, ExecutionException, TimeoutException {
        prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 60_000L));
        AtomicBoolean interruptedAfterReturn = new AtomicBoolean();
        CountDownLatch taskReturned = new CountDownLatch(1);
        replaceExecutorService(executor, new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
            
            @Override
            protected void afterExecute(final Runnable task, final Throwable cause) {
                interruptedAfterReturn.set(Thread.currentThread().isInterrupted());
                taskReturned.countDown();
            }
        });
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(released);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        AtomicBoolean interruptedWhenCompleting = new AtomicBoolean(true);
        doAnswer(invocation -> {
            interruptedWhenCompleting.set(Thread.currentThread().isInterrupted());
            throw new IllegalStateException("The registry center is unavailable.");
        }).when(jobFacade).updateFailoverCompleteIfOwned(0, JOB_INSTANCE_ID);
        List<String> warnings = collectWarnings(() -> assertDoesNotThrow(() -> {
            try {
                executeInterruptingThreadWhichWaitsForShardingItem(executor, started);
            } finally {
                released.countDown();
            }
            assertTrue(taskReturned.await(30L, TimeUnit.SECONDS));
        }));
        assertTrue(warnings.contains("Failed to complete the failover of sharding item 0, which may be run again."));
        verify(jobFacade).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        verify(jobFacade).updateFailoverCompleteIfOwned(0, JOB_INSTANCE_ID);
        // The registry center is called without the interrupted flag, which the job has left set, and the flag is set again afterwards.
        assertFalse(interruptedWhenCompleting.get());
        assertTrue(interruptedAfterReturn.get());
        // The failure does not keep the thread from leaving the sharding item, which is no longer kept.
        assertTrue(findKeptExecutions().isEmpty());
    }
    
    @Test
    @Timeout(30)
    void assertReturnedKeptFailoverItemInterruptedByConnectionLossIsHandedBack() throws InterruptedException, ExecutionException, TimeoutException {
        prepareShardingContexts(ExecutionType.FAILOVER, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 60_000L));
        CountDownLatch taskReturned = new CountDownLatch(1);
        replaceExecutorService(executor, new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
            
            @Override
            protected void afterExecute(final Runnable task, final Throwable cause) {
                taskReturned.countDown();
            }
        });
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(released);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        AtomicBoolean interruptedWhenHandingBack = new AtomicBoolean(true);
        doAnswer(invocation -> {
            interruptedWhenHandingBack.set(Thread.currentThread().isInterrupted());
            return null;
        }).when(jobFacade).rearmFailoverItemIfOwned(0, JOB_INSTANCE_ID);
        try {
            executeInterruptingThreadWhichWaitsForShardingItem(executor, started);
            // The connection is lost while the thread of the kept sharding item is still executing it.
            executor.interruptRunningItems();
        } finally {
            released.countDown();
        }
        assertTrue(taskReturned.await(30L, TimeUnit.SECONDS));
        verify(jobFacade).rearmFailoverItemIfOwned(0, JOB_INSTANCE_ID);
        verify(jobFacade, never()).updateFailoverCompleteIfOwned(0, JOB_INSTANCE_ID);
        // The hand back waits for the registry center, which a thread with the interrupted flag set would not wait for.
        assertFalse(interruptedWhenHandingBack.get());
    }
    
    @Test
    @Timeout(30)
    void assertReturnedKeptFailoverItemLogsFailureToHandItBack() throws InterruptedException, ExecutionException, TimeoutException {
        prepareShardingContexts(ExecutionType.FAILOVER, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 60_000L));
        CountDownLatch taskReturned = new CountDownLatch(1);
        replaceExecutorService(executor, new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
            
            @Override
            protected void afterExecute(final Runnable task, final Throwable cause) {
                taskReturned.countDown();
            }
        });
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(released);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        doThrow(new IllegalStateException("The registry center failed.")).when(jobFacade).rearmFailoverItemIfOwned(0, JOB_INSTANCE_ID);
        List<String> warnings = collectWarnings(() -> assertDoesNotThrow(() -> {
            try {
                executeInterruptingThreadWhichWaitsForShardingItem(executor, started);
                executor.interruptRunningItems();
            } finally {
                released.countDown();
            }
            assertTrue(taskReturned.await(30L, TimeUnit.SECONDS));
        }));
        assertTrue(warnings.contains("Failed to hand back the failover of sharding item 0, which may stay claimed by this job instance."));
        // The failure does not keep the thread from leaving the sharding item, which is no longer kept.
        assertTrue(findKeptExecutions().isEmpty());
    }
    
    @Test
    @Timeout(30)
    void assertExecuteCompletesOtherShardingItemsWhenHandingBackFailoverFails() {
        prepareShardingContexts(ExecutionType.FAILOVER, 0, 1);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 60_000L));
        replaceExecutorService(executor, new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()));
        doAnswer(invocation -> {
            // The connection is lost while sharding item 0 is executing. Sharding item 1 has not started then, and completes by itself afterwards.
            if (0 == ((ShardingContext) invocation.getArgument(3)).getShardingItem()) {
                executor.interruptRunningItems();
            }
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        doThrow(new IllegalStateException("The registry center failed.")).when(jobFacade).rearmFailoverItemIfOwned(0, JOB_INSTANCE_ID);
        List<String> warnings = collectWarnings(executor::execute);
        assertTrue(warnings.contains("Failed to hand back the failover of sharding item 0, which may stay claimed by this job instance."));
        verify(jobFacade).registerShardingItemsCompleted(argThat(each -> Collections.singleton(1).equals(each.getShardingItemParameters().keySet())), eq(JOB_INSTANCE_ID));
    }
    
    @Test
    @Timeout(30)
    void assertReturnedKeptShardingItemWithoutJobInstanceCompletesNothing() throws InterruptedException, ExecutionException, TimeoutException {
        prepareShardingContexts(ExecutionType.READY, 0);
        // No job instance is registered as the run begins, so neither a running node nor a failover node was written for the sharding item.
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 60_000L));
        CountDownLatch taskReturned = new CountDownLatch(1);
        replaceExecutorService(executor, new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
            
            @Override
            protected void afterExecute(final Runnable task, final Throwable cause) {
                taskReturned.countDown();
            }
        });
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(released);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        try {
            executeInterruptingThreadWhichWaitsForShardingItem(executor, started);
        } finally {
            released.countDown();
        }
        assertTrue(taskReturned.await(30L, TimeUnit.SECONDS));
        verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), any());
        verify(jobFacade, never()).updateFailoverCompleteIfOwned(anyInt(), any());
        assertTrue(findKeptExecutions().isEmpty());
    }
    
    // Failover nodes which are left from before failover was disabled would mislead the failover once it is enabled again.
    @Test
    @Timeout(30)
    void assertReturnedKeptShardingItemCompletesItsFailoverWithoutFailover() throws InterruptedException, ExecutionException, TimeoutException {
        prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(false, true, 60_000L));
        CountDownLatch taskReturned = new CountDownLatch(1);
        replaceExecutorService(executor, new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
            
            @Override
            protected void afterExecute(final Runnable task, final Throwable cause) {
                taskReturned.countDown();
            }
        });
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(released);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        try {
            executeInterruptingThreadWhichWaitsForShardingItem(executor, started);
        } finally {
            released.countDown();
        }
        assertTrue(taskReturned.await(30L, TimeUnit.SECONDS));
        verify(jobFacade).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        verify(jobFacade).updateFailoverCompleteIfOwned(0, JOB_INSTANCE_ID);
    }
    
    @Test
    void assertShutdownCompletesFailoverOfShardingItemsWhichHaveNotStartedWithoutFailover() {
        prepareShardingContexts(ExecutionType.READY, 0, 1);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(false, true, 0L));
        executor.prepareShutdown();
        executor.shutdown();
        executor.execute();
        verify(jobFacade).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        verify(jobFacade).releaseRunningNodeIfOwned(1, JOB_INSTANCE_ID);
        verify(jobFacade).updateFailoverCompleteIfOwned(0, JOB_INSTANCE_ID);
        verify(jobFacade).updateFailoverCompleteIfOwned(1, JOB_INSTANCE_ID);
    }
    
    @Test
    @Timeout(30)
    void assertLossOfConnectionDoesNotInterruptReleaseOfRunningNode() {
        prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(false, true, 0L));
        // The sharding item is assigned away while its running node is written, so the execution releases the node which it has written.
        when(jobFacade.registerRunningNode(0, JOB_INSTANCE_ID)).thenReturn(true);
        when(jobFacade.isExecutionFenced(anyLong(), eq(0), anyLong())).thenReturn(false, true);
        // The node is released by the thread of the sharding item first, and again once the run completes.
        AtomicBoolean interruptedWhenReleasing = new AtomicBoolean();
        doAnswer(invocation -> {
            // The registry center connection is lost while the node is released, as reported by the thread which watches the connection.
            Thread listener = new Thread(executor::interruptRunningItems);
            listener.start();
            Uninterruptibles.joinUninterruptibly(listener);
            interruptedWhenReleasing.compareAndSet(false, Thread.currentThread().isInterrupted());
            return null;
        }).when(jobFacade).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        try {
            executor.execute();
        } finally {
            Thread.interrupted();
        }
        verify(jobFacade, atLeastOnce()).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        assertFalse(interruptedWhenReleasing.get());
    }
    
    @Test
    void assertInterruptRunningItemsDoesNotInterruptThreadWhichCallsIt() {
        prepareShardingContexts(ExecutionType.READY, 0);
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(false, true, 0L));
        AtomicBoolean interruptedAfterCall = new AtomicBoolean(true);
        doAnswer(invocation -> {
            executor.interruptRunningItems();
            interruptedAfterCall.set(Thread.currentThread().isInterrupted());
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        try {
            executor.execute();
        } finally {
            Thread.interrupted();
        }
        // The sharding item runs on the thread which calls it, which is not interrupted, as it is the one reporting the loss of the connection.
        assertFalse(interruptedAfterCall.get());
    }
    
    @Test
    @Timeout(30)
    void assertExecuteDoesNotResetJobRunningWhenRunIsIncompleteWhileAnotherExecutionOfJobIsInProgress() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts firstContexts = createShardingContexts(ExecutionType.READY, 0);
        ShardingContexts secondContexts = createShardingContexts(ExecutionType.READY, 0, 1);
        when(jobFacade.getShardingContexts()).thenReturn(firstContexts, secondContexts);
        when(jobFacade.isExecutionFenced(anyLong(), eq(1), anyLong())).thenReturn(true);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicBoolean firstItem = new AtomicBoolean(true);
        // Only the first sharding item blocks, so the first execution is still in progress while the second one is over.
        doAnswer(invocation -> {
            if (firstItem.compareAndSet(true, false)) {
                entered.countDown();
                Uninterruptibles.awaitUninterruptibly(released);
            }
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor firstExecutor = createExecutor(createJobConfiguration(false, true, 0L));
        // Both executors are created before any thread uses the facade, as a mock is not to be stubbed while another thread calls it.
        final ElasticJobExecutor secondExecutor = createExecutor(createJobConfiguration(false, true, 0L));
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<?> firstExecution = caller.submit(firstExecutor::execute);
            try {
                assertTrue(entered.await(30L, TimeUnit.SECONDS));
                // The job is running, as registering its begin does in the registry center, which the mock of the job facade does not do.
                JobRegistry.getInstance().setJobRunning(JOB_NAME, true);
                secondExecutor.execute();
                // Sharding item 1 is fenced, so the second run is incomplete, and it must not reset the running state while the first execution is still in progress.
                verify(jobFacade).registerShardingItemsCompleted(argThat(each -> Collections.singleton(0).equals(each.getShardingItemParameters().keySet())), any());
                assertTrue(JobRegistry.getInstance().isJobRunning(JOB_NAME));
            } finally {
                released.countDown();
            }
            firstExecution.get(30L, TimeUnit.SECONDS);
        } finally {
            caller.shutdownNow();
        }
        assertFalse(JobRegistry.getInstance().isJobRunning(JOB_NAME));
    }
    
    @Test
    void assertExecuteDropsKeptExecutionWhichIsNoLongerExecuting() {
        prepareShardingContexts(ExecutionType.READY, 0);
        ShardingItemExecution returnedExecution = createExecution(1);
        returnedExecution.markStarted();
        returnedExecution.markReturned();
        findKeptExecutions().add(returnedExecution);
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(false, true, 0L));
        executor.execute();
        // The thread of the kept sharding item has returned, so it no longer makes the trigger miss.
        verify(jobFacade, never()).setMisfire(any());
        verify(jobFacade, never()).postJobMisfireEvent(any());
        verify(jobItemExecutor).process(any(), any(), any(), any());
        assertTrue(findKeptExecutions().isEmpty());
    }
    
    @Test
    void assertExecuteResetsJobRunningWhenKeptExecutionReturnsWhileItRuns() {
        prepareShardingContexts(ExecutionType.READY, 0);
        JobRegistry.getInstance().setJobRunning(JOB_NAME, true);
        ShardingItemExecution keptExecution = createExecution(1);
        doAnswer(invocation -> {
            // A sharding item which another executor of the job keeps starts to be kept while this one runs, as its thread still executes it.
            keptExecution.markStarted();
            findKeptExecutions().add(keptExecution);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        doAnswer(invocation -> {
            // The thread of the kept sharding item returns once the run has looked for misfired executions, so that it is no longer executing at the end of the run.
            keptExecution.markReturned();
            return null;
        }).when(jobFacade).registerRunCompleted(any());
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(false, true, 0L));
        executor.execute();
        verify(jobFacade).registerRunCompleted(any());
        assertFalse(JobRegistry.getInstance().isJobRunning(JOB_NAME));
        assertTrue(findKeptExecutions().isEmpty());
    }
    
    @Test
    void assertExecuteKeepsJobRunningWhileExecutionKeptByAnotherExecutorIsExecuting() {
        prepareShardingContexts(ExecutionType.READY, 0);
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(false, true, 0L));
        JobRegistry.getInstance().setJobRunning(JOB_NAME, true);
        ShardingItemExecution keptExecution = createExecution(1);
        doAnswer(invocation -> {
            // A sharding item which another executor of the job keeps starts to be kept while this one runs, as its thread still executes it.
            keptExecution.markStarted();
            findKeptExecutions().add(keptExecution);
            return null;
        }).doNothing().when(jobItemExecutor).process(any(), any(), any(), any());
        executor.execute();
        assertTrue(JobRegistry.getInstance().isJobRunning(JOB_NAME));
        // The thread of the kept sharding item returns, so the next run, which no longer misses the trigger because of it, leaves the job not running.
        keptExecution.markReturned();
        executor.execute();
        assertFalse(JobRegistry.getInstance().isJobRunning(JOB_NAME));
        verify(jobItemExecutor, times(2)).process(any(), any(), any(), any());
    }
    
    @Test
    @Timeout(30)
    void assertReturnedKeptShardingItemChecksSkippedFailoverOnceJobStopsRunning() throws InterruptedException, ExecutionException, TimeoutException {
        prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        markJobRunningAtBegin();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 60_000L));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(released);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        CompletableFuture<Boolean> interruptedWhenChecking = new CompletableFuture<>();
        doAnswer(invocation -> {
            interruptedWhenChecking.complete(Thread.currentThread().isInterrupted());
            return null;
        }).when(jobFacade).failoverIfNoneClaimed();
        try {
            executeInterruptingThreadWhichWaitsForShardingItem(executor, started);
            // The run is over while the sharding item still executes, so the job is still running, and nothing is claimed.
            verify(jobFacade, never()).failoverIfNoneClaimed();
        } finally {
            released.countDown();
        }
        // Waits for the answer of the stub, as Mockito records the invocation before it answers it.
        assertFalse(interruptedWhenChecking.get(20L, TimeUnit.SECONDS));
        verify(jobFacade).failoverIfNoneClaimed();
        assertFalse(JobRegistry.getInstance().isJobRunning(JOB_NAME));
    }
    
    @Test
    @Timeout(30)
    void assertReturnedKeptShardingItemChecksSkippedFailoverWhileAnotherOneKeepsJobRunning() throws InterruptedException, ExecutionException, TimeoutException {
        prepareShardingContexts(ExecutionType.READY, 0, 1);
        registerJobInstance();
        markJobRunningAtBegin();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 60_000L));
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch firstReleased = new CountDownLatch(1);
        CountDownLatch secondReleased = new CountDownLatch(1);
        AtomicBoolean firstCall = new AtomicBoolean(true);
        doAnswer(invocation -> {
            CountDownLatch released = firstCall.compareAndSet(true, false) ? firstReleased : secondReleased;
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(released);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        try {
            executeInterruptingThreadWhichWaitsForShardingItem(executor, started);
            firstReleased.countDown();
            // The job is still running, as the other sharding item still executes.
            verify(jobFacade, timeout(20_000L)).failoverIfNoneClaimed();
            assertTrue(JobRegistry.getInstance().isJobRunning(JOB_NAME));
        } finally {
            firstReleased.countDown();
            secondReleased.countDown();
        }
        verify(jobFacade, timeout(20_000L).times(2)).failoverIfNoneClaimed();
        assertFalse(JobRegistry.getInstance().isJobRunning(JOB_NAME));
    }
    
    @Test
    void assertExecuteChecksSkippedFailoverWhenKeptExecutionReturnsAfterFailoverCheck() {
        prepareShardingContexts(ExecutionType.READY, 0);
        markJobRunningAtBegin();
        ShardingItemExecution keptExecution = createExecution(1);
        doAnswer(invocation -> {
            keptExecution.markStarted();
            findKeptExecutions().add(keptExecution);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        doAnswer(invocation -> {
            // The thread of the kept sharding item returns after the run has checked the failover, while the job was still running because of it.
            keptExecution.markReturned();
            return null;
        }).when(jobFacade).afterJobExecuted(any());
        createExecutor(createJobConfiguration(true, true, 0L)).execute();
        verify(jobFacade).failoverIfNoneClaimed();
        assertFalse(JobRegistry.getInstance().isJobRunning(JOB_NAME));
    }
    
    @Test
    void assertExecuteDoesNotCheckSkippedFailoverAgainWhenRunCompletes() {
        prepareShardingContexts(ExecutionType.READY, 0);
        markJobRunningAtBegin();
        createExecutor(createJobConfiguration(true, true, 0L)).execute();
        verify(jobFacade).failoverIfNecessary();
        verify(jobFacade, never()).failoverIfNoneClaimed();
    }
    
    @Test
    void assertExecuteChecksSkippedFailoverWhenRunThrows() {
        when(jobFacade.getShardingContexts()).thenThrow(new IllegalStateException("The run has failed."));
        doThrow(new IllegalStateException("The registry center is unavailable.")).when(jobFacade).failoverIfNoneClaimed();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(true, true, 0L));
        // The failure of the check is logged, and the failure of the run reaches the caller.
        assertThat(assertThrows(IllegalStateException.class, executor::execute).getMessage(), is("The run has failed."));
        verify(jobFacade).failoverIfNoneClaimed();
    }
    
    @Test
    @Timeout(30)
    void assertExecuteWarnsWhenRunningNodeCannotBeReleased() {
        prepareShardingContexts(ExecutionType.READY, 0);
        registerJobInstance();
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(false, true, 0L));
        // The sharding item is assigned away while its running node is written, so the execution releases the node which it has written.
        when(jobFacade.isExecutionFenced(anyLong(), eq(0), anyLong())).thenReturn(false, true);
        doThrow(new IllegalStateException("The registry center failed.")).when(jobFacade).releaseRunningNodeIfOwned(0, JOB_INSTANCE_ID);
        List<String> warnings = collectWarnings(executor::execute);
        assertTrue(warnings.contains("Failed to release the running node of sharding item 0, which may be left behind."));
    }
    
    @Test
    void assertExecuteRegistersBeginOfRunWhichHasWaitedForReconnection() {
        ShardingContexts shardingContexts = prepareShardingContexts(ExecutionType.READY, 0);
        when(jobFacade.awaitRegistryCenterReconnection(anyLong())).thenReturn(true);
        createExecutor(createJobConfiguration(false, true, 0L)).execute();
        verify(jobFacade).registerJobBegin(shardingContexts);
    }
    
    @Test
    void assertExecuteDoesNotRegisterBeginOfRunWhoseWaitForReconnectionEndsWithShutdown() {
        prepareShardingContexts(ExecutionType.READY, 0);
        ElasticJobExecutor executor = createExecutor(createJobConfiguration(false, true, 0L));
        when(jobFacade.awaitRegistryCenterReconnection(anyLong())).thenAnswer(invocation -> {
            executor.prepareShutdown();
            return true;
        });
        executor.execute();
        verify(jobFacade, never()).registerJobBegin(any());
    }
    
    @Test
    void assertExecuteMarksJobRunningBeforeFenceCheckOfRunWhichIsNotRegisteredAsBegun() {
        prepareShardingContexts(ExecutionType.READY, 0);
        // The connection is interrupted again right after the wait of the run, and the fence check of the sharding item waits for the restoration.
        when(jobFacade.isAwaitingRegistryCenterReconnection(0L)).thenReturn(true);
        AtomicBoolean running = new AtomicBoolean();
        when(jobFacade.isExecutionFenced(anyLong(), eq(0), anyLong())).thenAnswer(invocation -> {
            running.set(JobRegistry.getInstance().isJobRunning(JOB_NAME));
            return false;
        });
        createExecutor(createJobConfiguration(false, true, 0L)).execute();
        assertTrue(running.get());
        assertFalse(JobRegistry.getInstance().isJobRunning(JOB_NAME));
        verify(jobFacade, never()).registerJobBegin(any());
    }
    
    // The job facade marks the job as running as a run begins.
    private void markJobRunningAtBegin() {
        doAnswer(invocation -> {
            JobRegistry.getInstance().setJobRunning(JOB_NAME, true);
            return null;
        }).when(jobFacade).registerJobBegin(any());
    }
    
    // Executes the only sharding item with an execution timeout, and abandons the sharding item while its thread writes the running node, by interrupting the thread
    // which waits for it, as the timeout does. The thread of the sharding item stays in the write until the caller releases it.
    private void executeAbandoningShardingItemWhileItRegistersRunningNode(final ElasticJobExecutor executor,
                                                                          final CountDownLatch registrationReleased) throws InterruptedException, ExecutionException, TimeoutException {
        CountDownLatch registering = new CountDownLatch(1);
        when(jobFacade.registerRunningNode(0, JOB_INSTANCE_ID)).thenAnswer(invocation -> {
            registering.countDown();
            Uninterruptibles.awaitUninterruptibly(registrationReleased);
            return true;
        });
        executeInterruptingThreadWhichWaitsForShardingItem(executor, registering);
    }
    
    // Executes the job on another thread, and interrupts it once the sharding item has reached the given point, so that the cancellation of the execution decides
    // on the sharding item at that point.
    private void executeInterruptingThreadWhichWaitsForShardingItem(final ElasticJobExecutor executor, final CountDownLatch reached) throws InterruptedException, ExecutionException, TimeoutException {
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<?> execution = caller.submit(executor::execute);
            assertTrue(reached.await(30L, TimeUnit.SECONDS));
            caller.shutdownNow();
            execution.get(30L, TimeUnit.SECONDS);
        } finally {
            caller.shutdownNow();
        }
    }
    
    private List<String> collectWarnings(final Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(ElasticJobExecutor.class);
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
    
    private JobConfiguration createJobConfiguration(final boolean failover, final boolean monitorExecution, final long executionTimeoutMillis) {
        return JobConfiguration.newBuilder(JOB_NAME, 3).cron("0/1 * * * * ?").failover(failover).monitorExecution(monitorExecution).executionTimeoutMillis(executionTimeoutMillis).build();
    }
    
    private ElasticJobExecutor createExecutor(final JobConfiguration jobConfig) {
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(jobConfig);
        ElasticJobExecutor result = new ElasticJobExecutor(fooJob, jobConfig, jobFacade);
        ReflectionUtils.setFieldValue(result, "jobItemExecutor", jobItemExecutor);
        executors.add(result);
        return result;
    }
    
    private void replaceExecutorService(final ElasticJobExecutor executor, final ExecutorService executorService) {
        ExecutorServiceReloader executorServiceReloader = (ExecutorServiceReloader) ReflectionUtils.getFieldValue(executor, "executorServiceReloader");
        executorServiceReloader.getExecutorService().shutdownNow();
        ReflectionUtils.setFieldValue(executorServiceReloader, "executorService", executorService);
    }
    
    private void registerJobInstance() {
        JobRegistry.getInstance().addJobInstance(JOB_NAME, new JobInstance(JOB_INSTANCE_ID));
    }
    
    private ShardingContexts prepareShardingContexts(final ExecutionType executionType, final int... items) {
        ShardingContexts result = createShardingContexts(executionType, items);
        when(jobFacade.getShardingContexts()).thenReturn(result);
        return result;
    }
    
    private ShardingContexts createShardingContexts(final ExecutionType executionType, final int... items) {
        Map<Integer, String> shardingItemParameters = new LinkedHashMap<>(items.length, 1);
        for (int each : items) {
            shardingItemParameters.put(each, String.valueOf(each));
        }
        String taskId = String.join("@-@", JOB_NAME, Arrays.stream(items).mapToObj(String::valueOf).collect(Collectors.joining(",")), executionType.name(), "127.0.0.1", "1");
        return new ShardingContexts(taskId, JOB_NAME, items.length, "", shardingItemParameters);
    }
    
    private ShardingItemExecution createExecution(final int item) {
        return new ShardingItemExecution(item, new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", JOB_NAME, ExecutionSource.NORMAL_TRIGGER, item));
    }
    
    private Set<ShardingItemExecution> findKeptExecutions() {
        return findKeptExecutionsByJobName().computeIfAbsent(JOB_NAME, key -> ConcurrentHashMap.newKeySet());
    }
    
    @SuppressWarnings("unchecked")
    private Map<String, Set<ShardingItemExecution>> findKeptExecutionsByJobName() {
        return (Map<String, Set<ShardingItemExecution>>) ReflectionUtils.getStaticFieldValue(ElasticJobExecutor.class, "KEPT_EXECUTIONS");
    }
}
