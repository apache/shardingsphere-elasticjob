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
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.JobErrorHandlerReloader;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.executor.threadpool.ExecutorServiceReloader;
import org.apache.shardingsphere.elasticjob.kernel.fixture.executor.ClassedFooJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.infra.env.HostException;
import org.apache.shardingsphere.elasticjob.kernel.infra.env.IpUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionEnvironmentException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionTimeoutException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobFailoverEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobMisfireEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent.ExecutionSource;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ElasticJobExecutorTest {
    
    // The execution timeout of the tests which wait for it to elapse. It is counted from before a sharding item is marked as started, and an item which is not marked
    // by then is never run, so it must be long enough for a slow machine.
    private static final long SHORT_TIMEOUT_MILLISECONDS = 1000L;
    
    @Mock
    private FooJob fooJob;
    
    private JobConfiguration jobConfig;
    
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
    
    private final Collection<ElasticJobExecutor> timeoutExecutors = new LinkedList<>();
    
    private ElasticJobExecutor elasticJobExecutor;
    
    @BeforeEach
    void setUp() {
        jobConfig = createJobConfiguration();
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(jobConfig);
        when(jobFacade.getJobRuntimeService()).thenReturn(jobRuntimeService);
        // The running node of a sharding item is registered as it starts, which the tests which do not check it leave to succeed.
        lenient().when(jobFacade.registerRunningNode(anyInt(), any())).thenReturn(true);
        elasticJobExecutor = new ElasticJobExecutor(fooJob, jobConfig, jobFacade);
        ReflectionUtils.setFieldValue(elasticJobExecutor, "jobItemExecutor", jobItemExecutor);
    }
    
    @AfterEach
    void tearDown() throws ReflectiveOperationException {
        timeoutExecutors.forEach(ElasticJobExecutor::shutdown);
        // The executions a test keeps are kept by job name, so the tests which run after it must not see them.
        clearKeptExecutions();
        // The sharding items which a test released may still be leaving their executor. The one which leaves last resets the running state of the job, which
        // the next test may be asserting on, so the executors are given a moment to go idle. A test which keeps an item stuck is not failed here.
        try {
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> !elasticJobExecutor.isProcessingItems(Collections.emptySet())
                    && timeoutExecutors.stream().noneMatch(each -> each.isProcessingItems(Collections.emptySet())));
        } catch (final ConditionTimeoutException ignored) {
            // Some sharding item is still executing, which the test has left stuck on purpose.
        }
        clearExecutionsInProgress();
        ((Map<?, ?>) ReflectionUtils.getStaticFieldValue(ElasticJobExecutor.class, "ACTIVE_EXECUTORS")).clear();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    private JobConfiguration createJobConfiguration() {
        return JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").jobParameter("param").failover(true).misfire(false).jobErrorHandlerType("FOO").description("desc").build();
    }
    
    @Test
    void assertExecuteDoesNotRegisterRunAsBegunWhenItsWaitEndsBeforeJobIsRestored() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        // A shutdown or an interruption has ended the wait of the run, and the job is still being restored.
        when(jobFacade.isAwaitingRegistryCenterReconnection(0L)).thenReturn(true);
        elasticJobExecutor.execute();
        verify(jobFacade, never()).registerJobBegin(any());
    }
    
    @Test
    void assertExecuteLeavesMisfireFlagWhenItsWaitEndsBeforeJobIsRestored() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        lenient().when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        when(jobFacade.isAwaitingRegistryCenterReconnection(0L)).thenReturn(true);
        elasticJobExecutor.execute();
        verify(jobFacade, never()).clearMisfire(any());
    }
    
    @Test
    void assertExecuteLeavesMisfireFlagWhenJobIsShutDownWhileItWaits() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        lenient().when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        // The first wait is the one of the run, the second one the wait of the misfired execution, which the job is shut down during.
        when(jobFacade.awaitRegistryCenterReconnection(0L)).thenReturn(false).thenAnswer(invocation -> {
            elasticJobExecutor.prepareShutdown();
            return true;
        });
        elasticJobExecutor.execute();
        verify(jobFacade, never()).clearMisfire(any());
    }
    
    @Test
    @Timeout(10)
    void assertExecuteDoesNotRestoreInterruptedStatusWhenConnectionChanged() throws InterruptedException {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        AtomicLong connectionVersion = new AtomicLong(0L);
        when(jobFacade.getRegistryCenterConnectionVersion()).thenAnswer(invocation -> connectionVersion.get());
        CountDownLatch started = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            try {
                Thread.sleep(TimeUnit.MINUTES.toMillis(1L));
            } catch (final InterruptedException ignored) {
                // The item keeps the interrupted status, as a job which ignores the interruption does.
                Thread.currentThread().interrupt();
            }
            return null;
        }).when(jobItemExecutor).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        AtomicBoolean interruptedStatusAfterExecute = new AtomicBoolean(true);
        Thread executingThread = new Thread(() -> {
            elasticJobExecutor.execute();
            interruptedStatusAfterExecute.set(Thread.currentThread().isInterrupted());
        });
        executingThread.start();
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        connectionVersion.set(1L);
        elasticJobExecutor.interruptRunningItems();
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(executingThread.isAlive());
        // The interruption came with the change of the connection, so the registry center calls which follow the job are not made with the thread interrupted.
        assertFalse(interruptedStatusAfterExecute.get());
    }
    
    @Test
    @Timeout(10)
    void assertOverlappingExecutionDoesNotRestoreInterruptionOfConnectionLoss() throws InterruptedException {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        // The overlapping execution is misfired, so it returns before it processes any sharding item.
        when(jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false, true);
        AtomicLong connectionVersion = new AtomicLong(0L);
        when(jobFacade.getRegistryCenterConnectionVersion()).thenAnswer(invocation -> connectionVersion.get());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch overlappingExecutionReturned = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            try {
                Thread.sleep(TimeUnit.MINUTES.toMillis(1L));
            } catch (final InterruptedException ignored) {
                // The item ignores the interruption and keeps the interrupted status until the overlapping execution has returned.
                Thread.currentThread().interrupt();
                Uninterruptibles.awaitUninterruptibly(overlappingExecutionReturned);
            }
            return null;
        }).when(jobItemExecutor).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        AtomicBoolean interruptedStatusAfterExecute = new AtomicBoolean(true);
        Thread executingThread = new Thread(() -> {
            elasticJobExecutor.execute();
            interruptedStatusAfterExecute.set(Thread.currentThread().isInterrupted());
        });
        executingThread.start();
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        connectionVersion.set(1L);
        elasticJobExecutor.interruptRunningItems();
        elasticJobExecutor.execute();
        overlappingExecutionReturned.countDown();
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(executingThread.isAlive());
        // The overlapping execution must not reset the interruption of the connection loss, which the executing thread must not restore.
        assertFalse(interruptedStatusAfterExecute.get());
    }
    
    @Test
    void assertInterruptRunningItemsInterruptsExecutingShardingItem() throws InterruptedException {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            try {
                Thread.sleep(TimeUnit.MINUTES.toMillis(1L));
            } catch (final InterruptedException ignored) {
                interrupted.countDown();
            }
            return null;
        }).when(jobItemExecutor).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        Thread executingThread = new Thread(elasticJobExecutor::execute);
        executingThread.start();
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        elasticJobExecutor.interruptRunningItems();
        assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
    }
    
    @Test
    void assertExecuteWhenCheckMaxTimeDiffSecondsIntolerable() {
        assertThrows(JobSystemException.class, () -> {
            doThrow(JobExecutionEnvironmentException.class).when(jobFacade).checkJobExecutionEnvironment();
            try {
                elasticJobExecutor.execute();
            } finally {
                verify(jobItemExecutor, times(0)).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
            }
        });
    }
    
    @Test
    void assertExecuteWhenPreviousJobStillRunning() {
        ShardingContexts shardingContexts = new ShardingContexts("test_job@-@@-@READY@-@127.0.0.1@-@1", "test_job", 3, "", Collections.emptyMap());
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true);
        elasticJobExecutor.execute();
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_STAGING, "Job 'test_job' execute begin.");
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED,
                "Previous job 'test_job' - shardingItems '[]' is still running, misfired job will start after previous job completed.");
        verify(jobItemExecutor, times(0)).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
    }
    
    @Test
    void assertExecutePostsMisfireEventWhenPreviousJobStillRunning() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true);
        elasticJobExecutor.execute();
        ArgumentCaptor<JobMisfireEvent> captor = ArgumentCaptor.forClass(JobMisfireEvent.class);
        verify(jobFacade).postJobMisfireEvent(captor.capture());
        assertThat(captor.getValue().getJobName(), is("test_job"));
        verify(jobFacade, never()).postJobFailoverEvent(any());
    }
    
    @Test
    void assertExecuteDoesNotPostMisfireEventWithoutMisfire() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        elasticJobExecutor.execute();
        verify(jobFacade, never()).postJobMisfireEvent(any());
        verify(jobFacade, never()).postJobFailoverEvent(any());
    }
    
    @Test
    void assertExecutePostsFailoverEvent() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.FAILOVER));
        elasticJobExecutor.execute();
        ArgumentCaptor<JobFailoverEvent> captor = ArgumentCaptor.forClass(JobFailoverEvent.class);
        verify(jobFacade).postJobFailoverEvent(captor.capture());
        assertThat(captor.getValue().getJobName(), is("test_job"));
        assertThat(captor.getValue().getFailoverItemCount(), is(1));
    }
    
    @Test
    void assertExecuteDoesNotPostFailoverEventWithoutShardingItems() {
        ShardingContexts shardingContexts = new ShardingContexts("test_job@-@@-@FAILOVER@-@127.0.0.1@-@1", "test_job", 3, "", Collections.emptyMap());
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        elasticJobExecutor.execute();
        verify(jobFacade, never()).postJobFailoverEvent(any());
    }
    
    @Test
    void assertExecutePostsJobStateEvent() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        elasticJobExecutor.execute();
        verify(jobFacade).postJobStateEvent();
    }
    
    @Test
    void assertExecuteWhenShardingItemsIsEmpty() {
        ShardingContexts shardingContexts = new ShardingContexts("test_job@-@@-@READY@-@127.0.0.1@-@1", "test_job", 3, "", Collections.emptyMap());
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        elasticJobExecutor.execute();
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_STAGING, "Job 'test_job' execute begin.");
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "Sharding item for job 'test_job' is empty.");
        verify(jobItemExecutor, times(0)).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
    }
    
    @Test
    void assertExecuteFailureWhenThrowExceptionForSingleShardingItem() {
        assertThrows(JobSystemException.class, () -> assertExecuteFailureWhenThrowException(createSingleShardingContexts()));
    }
    
    @Test
    void assertExecuteFailureWhenThrowExceptionForMultipleShardingItems() {
        assertExecuteFailureWhenThrowException(createMultipleShardingContexts());
    }
    
    private void assertExecuteFailureWhenThrowException(final ShardingContexts shardingContexts) {
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        doThrow(RuntimeException.class).when(jobItemExecutor).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        try {
            elasticJobExecutor.execute();
        } finally {
            verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_STAGING, "Job 'test_job' execute begin.");
            verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_RUNNING, "");
            verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), argThat(msg -> isValidErrorMessage(msg, shardingContexts)));
            verify(jobFacade).registerJobBegin(shardingContexts);
            verify(jobItemExecutor, times(shardingContexts.getShardingTotalCount())).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
            verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
        }
    }
    
    private boolean isValidErrorMessage(final String errorMessage, final ShardingContexts shardingContexts) {
        if (1 == shardingContexts.getShardingItemParameters().size()) {
            return ("{0=java.lang.RuntimeException" + System.lineSeparator() + "}").equals(errorMessage);
        } else {
            String pattern1 = "{0=java.lang.RuntimeException" + System.lineSeparator() + ", 1=java.lang.RuntimeException" + System.lineSeparator() + "}";
            String pattern2 = "{1=java.lang.RuntimeException" + System.lineSeparator() + ", 0=java.lang.RuntimeException" + System.lineSeparator() + "}";
            return errorMessage.equals(pattern1) || errorMessage.equals(pattern2);
        }
    }
    
    @Test
    void assertExecuteSuccessForSingleShardingItems() {
        assertExecuteSuccess(createSingleShardingContexts());
    }
    
    @Test
    void assertExecuteSuccessForMultipleShardingItems() {
        assertExecuteSuccess(createMultipleShardingContexts());
    }
    
    private void assertExecuteSuccess(final ShardingContexts shardingContexts) {
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        elasticJobExecutor.execute();
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_STAGING, "Job 'test_job' execute begin.");
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "");
        verifyForIsNotMisfire(jobFacade, shardingContexts);
        verify(jobItemExecutor, times(shardingContexts.getShardingTotalCount())).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
    }
    
    @Test
    void assertSingleShardingItemRunsWhenExecutorServiceIsShutdown() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, null);
        ((ExecutorServiceReloader) ReflectionUtils.getFieldValue(executor, "executorServiceReloader")).getExecutorService().shutdown();
        executor.execute();
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "");
        verify(jobFacade, never()).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), anyString());
        verify(jobItemExecutor).process(eq(fooJob), any(JobConfiguration.class), eq(jobRuntimeService), any());
    }
    
    @Test
    void assertShutdownSingleShardingItemFailureIsPreserved() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, null);
        ((ExecutorServiceReloader) ReflectionUtils.getFieldValue(executor, "executorServiceReloader")).getExecutorService().shutdown();
        doThrow(new IllegalStateException("item failure")).when(jobItemExecutor).process(any(), any(), any(), any());
        executor.execute();
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR),
                argThat(message -> message.contains("item failure") || message.contains("IllegalStateException")));
    }
    
    @Test
    void assertRejectedSubmissionDoesNotPostFinished() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        ExecutorService rejectedExecutor = mock(ExecutorService.class);
        when(rejectedExecutor.submit(any(Runnable.class))).thenThrow(new RejectedExecutionException("rejected"));
        ExecutorServiceReloader reloader = (ExecutorServiceReloader) ReflectionUtils.getFieldValue(elasticJobExecutor, "executorServiceReloader");
        ReflectionUtils.setFieldValue(reloader, "executorService", rejectedExecutor);
        elasticJobExecutor.execute();
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR),
                argThat(message -> message.contains("Job executor task submission was rejected.")));
        verify(jobFacade, never()).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "");
    }
    
    @Test
    void assertExecuteWithMisfireIsEmpty() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        elasticJobExecutor.execute();
        verifyForIsNotMisfire(jobFacade, shardingContexts);
        verify(jobItemExecutor, times(2)).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
    }
    
    @Test
    void assertExecuteWithMisfireIsNotEmptyButIsNotEligibleForJobRunning() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        elasticJobExecutor.execute();
        verifyForIsNotMisfire(jobFacade, shardingContexts);
        verify(jobItemExecutor, times(2)).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        verify(jobFacade, times(0)).clearMisfire(shardingContexts.getShardingItemParameters().keySet());
    }
    
    @Test
    void assertExecuteWithMisfire() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        elasticJobExecutor.execute();
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_STAGING, "Job 'test_job' execute begin.");
        verify(jobFacade, times(2)).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_RUNNING, "");
        verify(jobFacade).misfireIfRunning(shardingContexts.getShardingItemParameters().keySet());
        verify(jobFacade, times(2)).registerJobBegin(shardingContexts);
        verify(jobItemExecutor, times(4)).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
        verify(jobFacade, times(2)).registerJobCompleted(eq(shardingContexts), any());
    }
    
    @Test
    void assertMisfiredExecutionOfDependentJobChecksReadyShardingItemsAgain() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        JobConfiguration dependentJobConfig = JobConfiguration.newBuilder("test_job", 1).dependsOn("upstream_job").build();
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(dependentJobConfig);
        ElasticJobExecutor executor = new ElasticJobExecutor(fooJob, dependentJobConfig, jobFacade);
        ReflectionUtils.setFieldValue(executor, "jobItemExecutor", jobItemExecutor);
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        // The round of the item has been consumed by another instance meanwhile, so the misfired execution must not complete it again.
        when(jobFacade.retainReadyShardingContexts(shardingContexts))
                .thenReturn(new ShardingContexts("test_job@-@0@-@READY@-@127.0.0.1@-@1", "test_job", 1, "", Collections.emptyMap()));
        executor.execute();
        verify(jobFacade).retainReadyShardingContexts(shardingContexts);
        verify(jobItemExecutor, times(1)).process(any(), any(), any(), any());
    }
    
    @Test
    void assertDependentJobWithoutReadyShardingItemStillChecksFailover() {
        JobConfiguration dependentJobConfig = JobConfiguration.newBuilder("test_job", 1).dependsOn("upstream_job").build();
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(dependentJobConfig);
        ElasticJobExecutor executor = new ElasticJobExecutor(fooJob, dependentJobConfig, jobFacade);
        ReflectionUtils.setFieldValue(executor, "jobItemExecutor", jobItemExecutor);
        when(jobFacade.getShardingContexts())
                .thenReturn(new ShardingContexts("test_job@-@0@-@READY@-@127.0.0.1@-@1", "test_job", 1, "", Collections.emptyMap()));
        executor.execute();
        verify(jobFacade).failoverIfNecessary();
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
    }
    
    @Test
    @Timeout(10)
    void assertExecuteDoesNotRegisterTimedOutShardingItemAsSucceededWhenItReturnsLater() throws InterruptedException {
        prepareForIsNotMisfire(jobFacade, createMultipleShardingContexts());
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            executor.execute();
            assertTrue(stuckJob.awaitInterrupted());
            verify(jobFacade).registerShardingItemSucceeded(1);
            verify(jobFacade, never()).registerShardingItemSucceeded(0);
        } finally {
            stuckJob.release();
        }
        // The sharding item returns successfully after its timeout, which has been reported as its failure, so its round is not completed.
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> !executor.isProcessingItems(Collections.emptySet()));
        verify(jobFacade, never()).registerShardingItemSucceeded(0);
        verify(jobFacade, times(1)).registerShardingItemSucceeded(anyInt());
    }
    
    @Test
    void assertExecuteWithNormalTriggerExecutionSource() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        elasticJobExecutor.execute();
        assertThat(getPostedExecutionSources(2), is(Arrays.asList(ExecutionSource.NORMAL_TRIGGER, ExecutionSource.NORMAL_TRIGGER)));
    }
    
    @Test
    void assertExecuteWithFailoverExecutionSource() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.FAILOVER));
        elasticJobExecutor.execute();
        assertThat(getPostedExecutionSources(2), is(Arrays.asList(ExecutionSource.FAILOVER, ExecutionSource.FAILOVER)));
    }
    
    @Test
    void assertExecuteWithMisfireExecutionSource() {
        final ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        elasticJobExecutor.execute();
        assertThat(getPostedExecutionSources(4), is(Arrays.asList(ExecutionSource.NORMAL_TRIGGER, ExecutionSource.NORMAL_TRIGGER, ExecutionSource.MISFIRE, ExecutionSource.MISFIRE)));
    }
    
    @Test
    void assertExecuteManuallyWithManualTriggerExecutionSource() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        elasticJobExecutor.executeManually();
        assertThat(getPostedExecutionSources(2), is(Arrays.asList(ExecutionSource.MANUAL_TRIGGER, ExecutionSource.MANUAL_TRIGGER)));
    }
    
    @Test
    void assertExecuteManuallyWithManualTriggerExecutionSourceOfFixedRateJob() {
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(JobConfiguration.newBuilder("test_job", 1).fixedRateMillis(1000L).build());
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        elasticJobExecutor.executeManually();
        assertThat(getPostedExecutionSources(2), is(Arrays.asList(ExecutionSource.MANUAL_TRIGGER, ExecutionSource.MANUAL_TRIGGER)));
    }
    
    @Test
    void assertExecuteManuallyWithNormalTriggerExecutionSourceOfOneOffJob() {
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        elasticJobExecutor.executeManually();
        assertThat(getPostedExecutionSources(2), is(Arrays.asList(ExecutionSource.NORMAL_TRIGGER, ExecutionSource.NORMAL_TRIGGER)));
    }
    
    @Test
    void assertExecuteManuallyWithFailoverExecutionSource() {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.FAILOVER));
        elasticJobExecutor.executeManually();
        assertThat(getPostedExecutionSources(2), is(Arrays.asList(ExecutionSource.FAILOVER, ExecutionSource.FAILOVER)));
    }
    
    @Test
    void assertExecuteManuallyWithMisfireExecutionSource() {
        ShardingContexts shardingContexts = createSingleShardingContexts(ExecutionType.READY);
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        elasticJobExecutor.executeManually();
        assertThat(getPostedExecutionSources(4), is(Arrays.asList(ExecutionSource.MANUAL_TRIGGER, ExecutionSource.MANUAL_TRIGGER, ExecutionSource.MISFIRE, ExecutionSource.MISFIRE)));
    }
    
    private List<ExecutionSource> getPostedExecutionSources(final int expectedEventCount) {
        final ArgumentCaptor<JobExecutionEvent> eventCaptor = ArgumentCaptor.forClass(JobExecutionEvent.class);
        verify(jobFacade, times(expectedEventCount)).postJobExecutionEvent(eventCaptor.capture());
        return eventCaptor.getAllValues().stream().map(JobExecutionEvent::getSource).collect(Collectors.toList());
    }
    
    @Test
    void assertBeforeJobExecutedFailure() {
        assertThrows(JobSystemException.class, () -> {
            ShardingContexts shardingContexts = createMultipleShardingContexts();
            when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
            doThrow(RuntimeException.class).when(jobFacade).beforeJobExecuted(shardingContexts);
            try {
                elasticJobExecutor.execute();
            } finally {
                verify(jobItemExecutor, times(0)).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
            }
        });
    }
    
    @Test
    void assertAfterJobExecutedFailure() {
        assertThrows(JobSystemException.class, () -> {
            ShardingContexts shardingContexts = createMultipleShardingContexts();
            when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
            doThrow(RuntimeException.class).when(jobFacade).afterJobExecuted(shardingContexts);
            try {
                elasticJobExecutor.execute();
            } finally {
                verify(jobItemExecutor, times(2)).process(eq(fooJob), eq(jobConfig), eq(jobRuntimeService), any());
            }
        });
    }
    
    @Test
    void assertExecuteSingleShardingItemInCallingThreadWithoutTimeout() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        AtomicReference<Thread> actualThread = new AtomicReference<>();
        doAnswer(invocation -> {
            actualThread.set(Thread.currentThread());
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        elasticJobExecutor.execute();
        assertThat(actualThread.get(), is(Thread.currentThread()));
    }
    
    @Test
    @Timeout(10)
    void assertExecuteSingleShardingItemInExecutorThreadWithTimeout() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        AtomicReference<Thread> actualThread = new AtomicReference<>();
        doAnswer(invocation -> {
            actualThread.set(Thread.currentThread());
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        createExecutorWithTimeout(60_000L, null).execute();
        assertThat(actualThread.get(), not(Thread.currentThread()));
        assertThat(actualThread.get().getName(), startsWith("elasticjob-test_job"));
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "");
        verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
        verify(jobErrorHandler, never()).handleException(any(), any());
        List<JobExecutionEvent> completeEvents = getPostedCompleteEvents();
        assertThat(completeEvents.size(), is(1));
        assertTrue(completeEvents.get(0).isSuccess());
    }
    
    @Test
    @Timeout(10)
    void assertExecuteWithMaxTimeoutIsNeverTimeout() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        createExecutorWithTimeout(Long.MAX_VALUE, null).execute();
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "");
        verify(jobErrorHandler, never()).handleException(any(), any());
        assertThat(getPostedCompleteEvents().stream().filter(JobExecutionEvent::isSuccess).count(), is(2L));
    }
    
    @Test
    @Timeout(10)
    void assertExecuteFailureWithTimeoutConfigured() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        RuntimeException expectedCause = new IllegalStateException("job failure");
        doThrow(expectedCause).when(jobItemExecutor).process(any(), any(), any(), any());
        createExecutorWithTimeout(60_000L, null).execute();
        verify(jobErrorHandler).handleException("test_job", expectedCause);
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), argThat(message -> message.startsWith("{0=java.lang.IllegalStateException: job failure")));
        verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
        List<JobExecutionEvent> completeEvents = getPostedCompleteEvents();
        assertThat(completeEvents.size(), is(1));
        assertFalse(completeEvents.get(0).isSuccess());
    }
    
    @Test
    @Timeout(10)
    void assertExecuteFailureOfSingleShardingItemWithThrowingJobErrorHandler() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        doThrow(new IllegalStateException("job failure")).when(jobItemExecutor).process(any(), any(), any(), any());
        doThrow(new JobSystemException("error handler failure")).when(jobErrorHandler).handleException(any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, null);
        assertThrows(JobSystemException.class, executor::execute);
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), anyString());
        verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
        // The run is still registered, so that the rotation of a single sharding job moves on even though the execution has thrown.
        verify(jobFacade).registerRunCompleted(any());
        verify(jobFacade, never()).afterJobExecuted(shardingContexts);
    }
    
    @Test
    @Timeout(10)
    void assertExecuteFailureOfSeveralShardingItemsWithThrowingJobErrorHandler() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        doThrow(new IllegalStateException("job failure")).when(jobItemExecutor).process(any(), any(), any(), any());
        doThrow(new JobSystemException("error handler failure")).when(jobErrorHandler).handleException(any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, null);
        assertDoesNotThrow(executor::execute);
        verify(jobErrorHandler, times(2)).handleException(any(), any());
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), anyString());
        verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
        verify(jobFacade).failoverIfNecessary();
        verify(jobFacade).afterJobExecuted(shardingContexts);
    }
    
    @Test
    @Timeout(10)
    void assertExecuteTimeoutOfSeveralShardingItemsWithThrowingJobErrorHandler() throws InterruptedException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0, 1);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        doThrow(new JobSystemException("error handler failure")).when(jobErrorHandler).handleException(any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            assertDoesNotThrow(executor::execute);
            assertTrue(stuckJob.awaitInterrupted());
            assertThat(getHandledTimeoutExceptions().stream().map(JobExecutionTimeoutException::getShardingItem).collect(Collectors.toList()), containsInAnyOrder(0, 1));
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
            verify(jobFacade).failoverIfNecessary();
            verify(jobFacade).afterJobExecuted(shardingContexts);
        } finally {
            stuckJob.release();
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteWhenSingleShardingItemTimeout() throws InterruptedException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            executor.execute();
            assertTrue(stuckJob.awaitInterrupted());
            // The thread of the sharding item keeps running, so the sharding item is kept, and neither the job nor the sharding item is completed yet.
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
            verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
            verify(jobFacade).afterJobExecuted(shardingContexts);
            verify(jobFacade, never()).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "");
            verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR),
                    argThat(message -> message.startsWith("{0=") && message.contains("timed out after " + SHORT_TIMEOUT_MILLISECONDS + " milliseconds")));
            List<JobExecutionEvent> completeEvents = getPostedCompleteEvents();
            assertThat(completeEvents.size(), is(1));
            assertFalse(completeEvents.get(0).isSuccess());
            assertThat(completeEvents.get(0).getShardingItem(), is(0));
            assertThat(completeEvents.get(0).getFailureCause(), containsString("timed out after " + SHORT_TIMEOUT_MILLISECONDS + " milliseconds"));
            JobExecutionTimeoutException actualCause = getHandledTimeoutExceptions().get(0);
            assertThat(actualCause.getShardingItem(), is(0));
            assertThat(actualCause.getTimeoutMillis(), is(SHORT_TIMEOUT_MILLISECONDS));
        } finally {
            stuckJob.release();
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteKeepsRunningNodeOfTimedOutShardingItemUntilItReturns() throws InterruptedException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        String jobInstanceId = addJobInstanceToRegistry();
        // The running flag is set by the registration of the execution, which the facade mock does not do.
        JobRegistry.getInstance().setJobRunning("test_job", true);
        try {
            // The failover variant, as only a failover job completes the failover of a sharding item which returns.
            ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null, true);
            try {
                executor.execute();
                assertTrue(stuckJob.awaitInterrupted());
                verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
                verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
                verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), anyString());
                verify(jobFacade, never()).updateFailoverCompleteIfOwned(anyInt(), anyString());
                // The thread still runs the sharding item, so the job is still running, and nobody runs the sharding item while its running node exists.
                assertTrue(JobRegistry.getInstance().isJobRunning("test_job"));
            } finally {
                stuckJob.release();
            }
            // The sharding item returns after its timeout, so its running node and its failover are completed then, and the job is not running any more.
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).untilAsserted(() -> {
                verify(jobFacade).releaseRunningNodeIfOwned(0, jobInstanceId);
                verify(jobFacade).updateFailoverCompleteIfOwned(0, jobInstanceId);
            });
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> !JobRegistry.getInstance().isJobRunning("test_job"));
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    void assertExecuteLeavesNoKeptExecutionsOfJobWhichHasKeptNone() throws ReflectiveOperationException {
        prepareForIsNotMisfire(jobFacade, createSingleShardingContexts(ExecutionType.READY));
        elasticJobExecutor.execute();
        Field field = ElasticJobExecutor.class.getDeclaredField("KEPT_EXECUTIONS");
        field.setAccessible(true);
        // A job name which stays in the static map is never removed again, so every job name which has run would take memory until the JVM exits.
        assertFalse(((Map<?, ?>) field.get(null)).containsKey("test_job"));
    }
    
    @Test
    void assertTimedOutExecutionAbandonedAsFencedIsNotKept() throws ReflectiveOperationException {
        ShardingItemExecution execution = new ShardingItemExecution(0, new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", ExecutionSource.NORMAL_TRIGGER, 0));
        execution.start(new LinkedBlockingQueue<>());
        execution.setFuture(CompletableFuture.completedFuture(null));
        // The fencing check abandons the sharding item before its timeout, so its thread returns without executing it, and the timeout must not keep it.
        assertTrue(execution.abandonAsFenced());
        ElasticJobExecutor executor = new ElasticJobExecutor(fooJob, jobConfig, jobFacade);
        Method reportTimeout = ElasticJobExecutor.class.getDeclaredMethod("reportTimeout", ShardingItemExecution.class, JobExecutionTimeoutException.class, Map.class);
        reportTimeout.setAccessible(true);
        reportTimeout.invoke(executor, execution, new JobExecutionTimeoutException("test_job", 0, 50L), new HashMap<Integer, String>());
        assertTrue(findAllKeptExecutions().stream().noneMatch(each -> each == execution));
    }
    
    @Test
    @Timeout(10)
    void assertTriggerIsMissedForEveryShardingItemWhileKeptItemIsExecuting() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            executor.execute();
            assertTrue(stuckJob.awaitInterrupted());
            // The other sharding item of the trigger is missed as well, as the kept sharding item may be sharded away from this instance before the misfired execution.
            executor.execute();
            verify(jobFacade).setMisfire(shardingContexts.getShardingItemParameters().keySet());
        } finally {
            stuckJob.release();
        }
        awaitExecutorIdle(executor);
    }
    
    @Test
    @Timeout(10)
    void assertExecutorCreatedAgainInSameJvmDoesNotRunKeptItemWhileItsThreadRunsIt() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            executor.execute();
            assertTrue(stuckJob.awaitInterrupted());
            // The job is running, as registering its begin does in the registry center, which the mock of the job facade does not do.
            JobRegistry.getInstance().setJobRunning("test_job", true);
            // The scheduler of the job is created again in this JVM, so it has a new executor, which must not run the stuck sharding item on another thread.
            ElasticJobExecutor createdAgainExecutor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
            createdAgainExecutor.execute();
            verify(jobFacade).setMisfire(shardingContexts.getShardingItemParameters().keySet());
            verify(jobItemExecutor, times(1)).process(any(), any(), any(), argThat(context -> 0 == context.getShardingItem()));
            // The thread still runs the stuck sharding item, so the job stays running, and a reconnection does not clear the running node of the item.
            assertTrue(JobRegistry.getInstance().isJobRunning("test_job"));
        } finally {
            stuckJob.release();
        }
        awaitExecutorIdle(executor);
    }
    
    @Test
    void assertExecutorEndingDoesNotResetRunningStateWhileAnotherExecutorOfTheJobRuns() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicBoolean firstItem = new AtomicBoolean(true);
        // Only the first sharding item blocks, so the first executor is still in progress while the second one runs the job to its end.
        doAnswer(invocation -> {
            if (firstItem.compareAndSet(true, false)) {
                entered.countDown();
                released.await(5L, TimeUnit.SECONDS);
            }
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor firstExecutor = createExecutorWithTimeout(0L, null);
        ElasticJobExecutor secondExecutor = createExecutorWithTimeout(0L, null);
        CompletableFuture<Void> firstExecution = CompletableFuture.runAsync(firstExecutor::execute);
        try {
            assertTrue(entered.await(5L, TimeUnit.SECONDS));
            // The job is running, as registering its begin does in the registry center, which the mock of the job facade does not do.
            JobRegistry.getInstance().setJobRunning("test_job", true);
            secondExecutor.execute();
            // The first execution is still in progress, so the end of the second one does not reset the running state of the job.
            assertTrue(JobRegistry.getInstance().isJobRunning("test_job"));
        } finally {
            released.countDown();
        }
        firstExecution.get(5L, TimeUnit.SECONDS);
        assertFalse(JobRegistry.getInstance().isJobRunning("test_job"));
    }
    
    private void clearExecutionsInProgress() throws ReflectiveOperationException {
        Field lockField = ElasticJobExecutor.class.getDeclaredField("RUNNING_LOCK");
        lockField.setAccessible(true);
        Field field = ElasticJobExecutor.class.getDeclaredField("EXECUTIONS_IN_PROGRESS");
        field.setAccessible(true);
        synchronized (lockField.get(null)) {
            ((Map<?, ?>) field.get(null)).clear();
        }
    }
    
    private void clearKeptExecutions() throws ReflectiveOperationException {
        Field field = ElasticJobExecutor.class.getDeclaredField("KEPT_EXECUTIONS");
        field.setAccessible(true);
        ((Map<?, ?>) field.get(null)).clear();
    }
    
    @SuppressWarnings("unchecked")
    private Collection<Object> findAllKeptExecutions() throws ReflectiveOperationException {
        Field field = ElasticJobExecutor.class.getDeclaredField("KEPT_EXECUTIONS");
        field.setAccessible(true);
        return ((Map<String, Set<Object>>) field.get(null)).values().stream().flatMap(Collection::stream).collect(Collectors.toList());
    }
    
    @SuppressWarnings("unchecked")
    private Set<Integer> findKeptItems(final ElasticJobExecutor executor) throws ReflectiveOperationException {
        Method method = ElasticJobExecutor.class.getDeclaredMethod("findKeptItems");
        method.setAccessible(true);
        return (Set<Integer>) method.invoke(executor);
    }
    
    @Test
    @Timeout(10)
    void assertTimedOutShardingItemWhichHasNotStartedIsNeverRun() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        CountDownLatch fenceCheckStarted = new CountDownLatch(1);
        CountDownLatch fenceCheckReleased = new CountDownLatch(1);
        // The fencing check, which is made before the sharding item starts, outlasts the timeout, and its thread does not stop for the interruption.
        when(jobFacade.isExecutionFenced(anyLong(), anyInt(), anyLong())).thenAnswer(invocation -> {
            fenceCheckStarted.countDown();
            Uninterruptibles.awaitUninterruptibly(fenceCheckReleased);
            return false;
        });
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            executor.execute();
            assertTrue(fenceCheckStarted.await(5L, TimeUnit.SECONDS));
            assertThat(getHandledTimeoutExceptions().get(0).getShardingItem(), is(0));
            // The sharding item was abandoned by its timeout, so it is never run, and the job is not completed as if it had run.
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
        } finally {
            fenceCheckReleased.countDown();
        }
        // The thread of the sharding item leaves the processing threads once it has returned from the fencing check, so it cannot process the item after that.
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> !executor.isProcessingItems(Collections.emptySet()));
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        awaitExecutorIdle(executor);
    }
    
    @Test
    @Timeout(10)
    void assertMisfireIsNotRunWhileKeptShardingItemIsStillExecuting() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        // A misfire is pending from triggers which were missed meanwhile, but the sharding item of this execution times out and its thread keeps running.
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            executor.execute();
            assertTrue(stuckJob.awaitInterrupted());
            // The misfired execution must wait for the thread to return, as it would run the sharding item on a second thread.
            verify(jobItemExecutor, times(1)).process(any(), any(), any(), any());
            verify(jobFacade, never()).clearMisfire(shardingContexts.getShardingItemParameters().keySet());
        } finally {
            stuckJob.release();
        }
        awaitExecutorIdle(executor);
    }
    
    @Test
    @Timeout(10)
    void assertTriggerIsMissedWhileKeptItemIsExecutingWithoutMonitorExecution() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false)
                .jobErrorHandlerType("FOO").executionTimeoutMillis(SHORT_TIMEOUT_MILLISECONDS).build());
        try {
            executor.execute();
            assertTrue(stuckJob.awaitInterrupted());
            // Without monitorExecution there are no running nodes, so the kept sharding item is seen by the executor of this instance instead.
            executor.execute();
            verify(jobFacade).setMisfire(shardingContexts.getShardingItemParameters().keySet());
            verify(jobItemExecutor, times(1)).process(any(), any(), any(), any());
        } finally {
            stuckJob.release();
        }
        awaitExecutorIdle(executor);
    }
    
    @Test
    @Timeout(10)
    void assertTimeoutExceptionHasStackTraceOfExecutingThread() throws InterruptedException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            executor.execute();
            assertTrue(stuckJob.awaitInterrupted());
            JobExecutionTimeoutException actualCause = getHandledTimeoutExceptions().get(0);
            assertTrue(Arrays.stream(actualCause.getStackTrace()).anyMatch(each -> each.getClassName().contains("StuckJob")));
            assertThat(getPostedCompleteEvents().get(0).getFailureCause(), containsString("StuckJob"));
        } finally {
            stuckJob.release();
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteWhenSomeShardingItemsTimeout() throws InterruptedException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            executor.execute();
            assertTrue(stuckJob.awaitInterrupted());
            // Sharding item 1 has returned, so it is completed, while sharding item 0 keeps running, so the job is not completed.
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
            verify(jobFacade).registerShardingItemsCompleted(argThat(each -> each.getShardingItemParameters().keySet().equals(Collections.singleton(1))), any());
            verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR),
                    argThat(message -> message.startsWith("{0=") && message.contains("timed out after " + SHORT_TIMEOUT_MILLISECONDS + " milliseconds") && !message.contains(", 1=")));
            Map<Integer, JobExecutionEvent> completeEvents = getPostedCompleteEvents().stream().collect(Collectors.toMap(JobExecutionEvent::getShardingItem, each -> each));
            assertThat(completeEvents.size(), is(2));
            assertFalse(completeEvents.get(0).isSuccess());
            assertTrue(completeEvents.get(1).isSuccess());
            List<JobExecutionTimeoutException> actualCauses = getHandledTimeoutExceptions();
            assertThat(actualCauses.size(), is(1));
            assertThat(actualCauses.get(0).getShardingItem(), is(0));
            verify(jobErrorHandler, times(1)).handleException(any(), any());
        } finally {
            stuckJob.release();
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteWhenAllShardingItemsTimeout() throws InterruptedException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0, 1);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            executor.execute();
            assertTrue(stuckJob.awaitInterrupted());
            // Both sharding items keep running, so neither is completed yet.
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
            verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
            verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), argThat(message -> message.contains("0=") && message.contains(", 1=")));
            assertThat(getPostedCompleteEvents().stream().filter(each -> !each.isSuccess()).count(), is(2L));
            assertThat(getHandledTimeoutExceptions().stream().map(JobExecutionTimeoutException::getShardingItem).collect(Collectors.toList()), containsInAnyOrder(0, 1));
        } finally {
            stuckJob.release();
        }
    }
    
    @Test
    @Timeout(10)
    void assertTimeoutIsCountedFromStartOfExecution() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        CountDownLatch neverReleased = new CountDownLatch(1);
        doAnswer(invocation -> {
            ShardingContext shardingContext = invocation.getArgument(3);
            if (0 == shardingContext.getShardingItem()) {
                neverReleased.await();
            }
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, "SINGLE_THREAD");
        executor.execute();
        List<JobExecutionTimeoutException> actualCauses = getHandledTimeoutExceptions();
        assertThat(actualCauses.size(), is(1));
        assertThat(actualCauses.get(0).getShardingItem(), is(0));
        Map<Integer, JobExecutionEvent> completeEvents = getPostedCompleteEvents().stream().collect(Collectors.toMap(JobExecutionEvent::getShardingItem, each -> each));
        assertFalse(completeEvents.get(0).isSuccess());
        assertTrue(completeEvents.get(1).isSuccess());
    }
    
    @Test
    @Timeout(10)
    void assertHandleTimeoutWhileStuckShardingItemKeepsOtherItemsQueued() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, "SINGLE_THREAD");
        CompletableFuture<Void> round = CompletableFuture.runAsync(executor::execute);
        try {
            verify(jobErrorHandler, timeout(5000L)).handleException(eq("test_job"), any(JobExecutionTimeoutException.class));
        } finally {
            stuckJob.release();
        }
        round.get(5L, TimeUnit.SECONDS);
        verify(jobErrorHandler, times(1)).handleException(any(), any());
    }
    
    @Test
    @Timeout(20)
    void assertSlowErrorHandlerDoesNotDelayTimeoutOfShardingItemStartedLater() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        CountDownLatch releaseHandler = new CountDownLatch(1);
        CountDownLatch secondInterrupted = new CountDownLatch(1);
        doAnswer(invocation -> {
            ShardingContext shardingContext = invocation.getArgument(3);
            if (0 == shardingContext.getShardingItem()) {
                // Ignores the interruption for a while, long enough for the second sharding item to stay queued for a whole timeout.
                Uninterruptibles.sleepUninterruptibly(3L * SHORT_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS);
                return null;
            }
            try {
                Thread.sleep(60_000L);
            } catch (final InterruptedException ex) {
                secondInterrupted.countDown();
            }
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        doAnswer(invocation -> {
            releaseHandler.await();
            return null;
        }).when(jobErrorHandler).handleException(any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, "SINGLE_THREAD");
        CompletableFuture<Void> round = CompletableFuture.runAsync(executor::execute);
        try {
            assertTrue(secondInterrupted.await(10L, TimeUnit.SECONDS), "the second sharding item was not interrupted at its deadline, the error handler delays it");
        } finally {
            releaseHandler.countDown();
        }
        round.get(10L, TimeUnit.SECONDS);
    }
    
    @Test
    @Timeout(20)
    void assertShutdownWhileErrorHandlerSwallowsInterruption() throws InterruptedException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        CountDownLatch handlerEntered = new CountDownLatch(1);
        doAnswer(invocation -> {
            handlerEntered.countDown();
            try {
                Thread.sleep(500L);
            } catch (final InterruptedException ignored) {
            }
            return null;
        }).when(jobErrorHandler).handleException(any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, "SINGLE_THREAD");
        Thread schedulerThread = new Thread(executor::execute);
        schedulerThread.setDaemon(true);
        schedulerThread.start();
        assertTrue(handlerEntered.await(5L, TimeUnit.SECONDS));
        // As the shutdown of a job does: the scheduler thread is interrupted, then the executor is shut down.
        schedulerThread.interrupt();
        Thread.sleep(100L);
        executor.shutdown();
        stuckJob.release();
        schedulerThread.join(5000L);
        assertFalse(schedulerThread.isAlive(), "the execution never ends");
    }
    
    @Test
    @Timeout(10)
    void assertExecuteSingleShardingItemWhenExecutorServiceIsShutDownByJvmExit() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        // Name the type of the pool, so that the pool shut down here is not replaced at the next execution.
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, "SINGLE_THREAD");
        ((ExecutorServiceReloader) ReflectionUtils.getFieldValue(executor, "executorServiceReloader")).getExecutorService().shutdown();
        executor.execute();
        verify(jobItemExecutor).process(any(), any(), any(), any());
    }
    
    @Test
    @Timeout(10)
    void assertLateSuccessOfTimedOutShardingItemIsDiscarded() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, "SINGLE_THREAD");
        try {
            executor.execute();
        } finally {
            stuckJob.release();
        }
        awaitExecutorIdle(executor);
        List<JobExecutionEvent> completeEvents = getPostedCompleteEvents();
        assertThat(completeEvents.size(), is(1));
        assertFalse(completeEvents.get(0).isSuccess());
        verify(jobErrorHandler, times(1)).handleException(any(), any());
    }
    
    @Test
    @Timeout(10)
    void assertLateFailureOfTimedOutShardingItemIsDiscarded() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(true, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, "SINGLE_THREAD");
        try {
            executor.execute();
        } finally {
            stuckJob.release();
        }
        awaitExecutorIdle(executor);
        assertThat(getPostedCompleteEvents().size(), is(1));
        assertThat(getHandledTimeoutExceptions().size(), is(1));
        verify(jobErrorHandler, times(1)).handleException(any(), any());
    }
    
    @Test
    @Timeout(10)
    void assertLateFailureOfTimedOutShardingItemDoesNotAffectNextRound() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(true, 0);
        doAnswer(stuckJob).doAnswer(invocation -> null).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, "SINGLE_THREAD");
        executor.execute();
        verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), anyString());
        stuckJob.release();
        // The timed-out sharding item returns after the release, and a trigger which comes before its thread has returned is missed, so the next round starts after it.
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> !executor.isProcessingItems(Collections.emptySet()));
        CompletableFuture<Void> nextRound = CompletableFuture.runAsync(executor::execute);
        nextRound.get(5, TimeUnit.SECONDS);
        verify(jobFacade, times(1)).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), anyString());
        verify(jobFacade, times(1)).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "");
        verify(jobErrorHandler, times(1)).handleException(any(), any());
    }
    
    @Test
    @Timeout(10)
    void assertSlowJobErrorHandlerDoesNotDelayTimeoutOfOtherShardingItems() throws InterruptedException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0, 1);
        AtomicBoolean firstItemFailed = new AtomicBoolean();
        doAnswer(invocation -> {
            if (firstItemFailed.compareAndSet(false, true)) {
                throw new IllegalStateException("job failure");
            }
            return stuckJob.answer(invocation);
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        CountDownLatch slowErrorHandlerReleased = new CountDownLatch(1);
        CountDownLatch timeoutHandled = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (invocation.getArgument(1) instanceof JobExecutionTimeoutException) {
                timeoutHandled.countDown();
            } else {
                slowErrorHandlerReleased.await();
            }
            return null;
        }).when(jobErrorHandler).handleException(any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        Thread executeThread = new Thread(executor::execute);
        executeThread.start();
        try {
            assertTrue(timeoutHandled.await(5L, TimeUnit.SECONDS));
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
            slowErrorHandlerReleased.countDown();
            executeThread.join(TimeUnit.SECONDS.toMillis(5L));
            assertFalse(executeThread.isAlive());
            // The timed out sharding item is still running, so the job is not completed while it runs, whether the failed one has returned yet or not.
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
            verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), argThat(message -> message.contains("0=") && message.contains("1=")));
        } finally {
            slowErrorHandlerReleased.countDown();
            stuckJob.release();
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteStopsWaitingWhenInterrupted() throws InterruptedException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, null);
        JobRegistry.getInstance().setJobRunning(shardingContexts.getJobName(), true);
        AtomicBoolean interruptedStatusRestored = new AtomicBoolean();
        Thread executeThread = new Thread(() -> {
            executor.execute();
            interruptedStatusRestored.set(Thread.currentThread().isInterrupted());
        });
        executeThread.start();
        try {
            assertTrue(stuckJob.awaitStarted());
            executeThread.interrupt();
            executeThread.join(TimeUnit.SECONDS.toMillis(5L));
            assertFalse(executeThread.isAlive());
            assertTrue(interruptedStatusRestored.get());
            assertTrue(stuckJob.awaitInterrupted());
            assertTrue(JobRegistry.getInstance().isJobRunning(shardingContexts.getJobName()), "the sharding item is still executing, so the job is still running");
            // The sharding item has not returned, so it keeps its running node and nothing is reported as completed.
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
            verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
            verify(jobFacade, never()).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "");
            verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), argThat(message -> message.startsWith("{0=java.lang.InterruptedException")));
            List<JobExecutionEvent> completeEvents = getPostedCompleteEvents();
            assertThat(completeEvents.size(), is(1));
            assertFalse(completeEvents.get(0).isSuccess());
            verify(jobErrorHandler, never()).handleException(any(), any());
        } finally {
            stuckJob.release();
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteCancelsQueuedShardingItemsWhenInterrupted() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, "SINGLE_THREAD");
        Thread executeThread = new Thread(executor::execute);
        executeThread.start();
        try {
            assertTrue(stuckJob.awaitStarted());
            executeThread.interrupt();
            executeThread.join(TimeUnit.SECONDS.toMillis(5L));
            assertFalse(executeThread.isAlive());
            verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), argThat(message -> message.contains("0=") && message.contains("1=")));
            assertThat(getPostedCompleteEvents().stream().filter(each -> !each.isSuccess()).count(), is(2L));
        } finally {
            stuckJob.release();
        }
        awaitExecutorIdle(executor);
        verify(jobItemExecutor, times(1)).process(any(), any(), any(), any());
    }
    
    @Test
    @Timeout(10)
    void assertExecuteWhenJobErrorHandlerThrowsForTimeout() throws InterruptedException {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        doThrow(new JobSystemException("error handler failure")).when(jobErrorHandler).handleException(eq("test_job"), any(JobExecutionTimeoutException.class));
        ElasticJobExecutor executor = createExecutorWithTimeout(SHORT_TIMEOUT_MILLISECONDS, null);
        try {
            assertThrows(JobSystemException.class, executor::execute);
            assertTrue(stuckJob.awaitInterrupted());
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
            verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), anyString());
        } finally {
            stuckJob.release();
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteRegistersOnlyFinishedShardingItemsWhenInterrupted() throws InterruptedException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        String jobInstanceId = addJobInstanceToRegistry();
        StuckJob stuckJob = new StuckJob(false, 1);
        CountDownLatch firstItemStarted = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (0 == ((ShardingContext) invocation.getArgument(3)).getShardingItem()) {
                firstItemStarted.countDown();
            }
            return stuckJob.answer(invocation);
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        AtomicBoolean registrationInterrupted = new AtomicBoolean(true);
        doAnswer(invocation -> {
            registrationInterrupted.set(Thread.currentThread().isInterrupted());
            return null;
        }).when(jobFacade).registerShardingItemsCompleted(any(), any());
        AtomicBoolean interruptedStatusRestored = new AtomicBoolean();
        Thread executeThread = new Thread(() -> {
            elasticJobExecutor.execute();
            interruptedStatusRestored.set(Thread.currentThread().isInterrupted());
        });
        executeThread.start();
        try {
            assertTrue(firstItemStarted.await(5L, TimeUnit.SECONDS));
            assertTrue(stuckJob.awaitStarted());
            // Sharding item 0 returns at once, so it has finished once no other thread than the one of sharding item 1 is processing sharding items.
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> !elasticJobExecutor.isProcessingItems(Collections.singletonList(stuckJob.getStuckThread())));
            executeThread.interrupt();
            executeThread.join(TimeUnit.SECONDS.toMillis(5L));
            assertFalse(executeThread.isAlive());
            assertTrue(interruptedStatusRestored.get());
            assertFalse(registrationInterrupted.get());
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
            verify(jobFacade).registerShardingItemsCompleted(argThat(each -> each.getShardingItemParameters().keySet().equals(Collections.singleton(0))), eq(jobInstanceId));
            verify(jobFacade, never()).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "");
            verify(jobFacade).postJobStatusTraceEvent(eq(shardingContexts.getTaskId()), eq(State.TASK_ERROR), argThat(message -> message.startsWith("{1=java.lang.InterruptedException")));
        } finally {
            stuckJob.release();
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteRegistersOnlyFinishedShardingItemsWhenInterruptedWithTimeout() throws InterruptedException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        String jobInstanceId = addJobInstanceToRegistry();
        StuckJob stuckJob = new StuckJob(false, 1);
        CountDownLatch firstItemStarted = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (0 == ((ShardingContext) invocation.getArgument(3)).getShardingItem()) {
                firstItemStarted.countDown();
            }
            return stuckJob.answer(invocation);
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, null);
        Thread executeThread = new Thread(executor::execute);
        executeThread.start();
        try {
            assertTrue(firstItemStarted.await(5L, TimeUnit.SECONDS));
            assertTrue(stuckJob.awaitStarted());
            // Sharding item 0 returns at once. Sharding item 1 is cancelled by the interruption, but it has not returned, so it keeps its running node.
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> !executor.isProcessingItems(Collections.singletonList(stuckJob.getStuckThread())));
            executeThread.interrupt();
            executeThread.join(TimeUnit.SECONDS.toMillis(5L));
            assertFalse(executeThread.isAlive());
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
            verify(jobFacade).registerShardingItemsCompleted(argThat(each -> each.getShardingItemParameters().keySet().equals(Collections.singleton(0))), eq(jobInstanceId));
        } finally {
            stuckJob.release();
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteReleasesRunningNodeOfShardingItemWhichReturnsAfterInterruption() throws InterruptedException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 1);
        CountDownLatch firstItemStarted = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (0 == ((ShardingContext) invocation.getArgument(3)).getShardingItem()) {
                firstItemStarted.countDown();
            }
            return stuckJob.answer(invocation);
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        String jobInstanceId = addJobInstanceToRegistry();
        // The running flag is set by the registration of the execution, which the facade mock does not do.
        JobRegistry.getInstance().setJobRunning("test_job", true);
        try {
            Thread executeThread = new Thread(elasticJobExecutor::execute);
            executeThread.start();
            try {
                assertTrue(firstItemStarted.await(5L, TimeUnit.SECONDS));
                assertTrue(stuckJob.awaitStarted());
                Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> !elasticJobExecutor.isProcessingItems(Collections.singletonList(stuckJob.getStuckThread())));
                executeThread.interrupt();
                executeThread.join(TimeUnit.SECONDS.toMillis(5L));
                assertFalse(executeThread.isAlive());
                verify(jobFacade).registerShardingItemsCompleted(argThat(each -> each.getShardingItemParameters().keySet().equals(Collections.singleton(0))), eq(jobInstanceId));
                verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), anyString());
                // The job is still running, as the sharding item it kept is executing.
                assertTrue(JobRegistry.getInstance().isJobRunning("test_job"));
            } finally {
                stuckJob.release();
            }
            // Sharding item 1 returns after the execution has ended, so nobody runs it on this instance any more, and its running node is released. As it has
            // returned, its failover is completed too, so that it is not taken over again, and the job is not running any more.
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).untilAsserted(() -> {
                verify(jobFacade).releaseRunningNodeIfOwned(1, jobInstanceId);
                verify(jobFacade).updateFailoverCompleteIfOwned(1, jobInstanceId);
            });
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> !JobRegistry.getInstance().isJobRunning("test_job"));
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteReleasesRunningNodeOfQueuedShardingItemWhenInterrupted() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        String jobInstanceId = addJobInstanceToRegistry();
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, "SINGLE_THREAD");
        try {
            Thread executeThread = new Thread(executor::execute);
            executeThread.start();
            try {
                assertTrue(stuckJob.awaitStarted());
                executeThread.interrupt();
                executeThread.join(TimeUnit.SECONDS.toMillis(5L));
                assertFalse(executeThread.isAlive());
                // Sharding item 1 is queued behind the stuck sharding item 0, so it is abandoned and never runs, and its running node is released.
                verify(jobFacade).releaseRunningNodeIfOwned(1, jobInstanceId);
                verify(jobFacade, never()).releaseRunningNodeIfOwned(eq(0), anyString());
            } finally {
                stuckJob.release();
            }
            awaitExecutorIdle(executor);
            verify(jobItemExecutor, times(1)).process(any(), any(), any(), any());
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteReleasesRunningNodeOfQueuedShardingItemWhenInterruptedWithoutTimeout() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        String jobInstanceId = addJobInstanceToRegistry();
        ElasticJobExecutor executor = createExecutorWithTimeout(0L, "SINGLE_THREAD");
        try {
            Thread executeThread = new Thread(executor::execute);
            executeThread.start();
            try {
                assertTrue(stuckJob.awaitStarted());
                executeThread.interrupt();
                executeThread.join(TimeUnit.SECONDS.toMillis(5L));
                assertFalse(executeThread.isAlive());
                // Sharding item 1 is queued behind the stuck sharding item 0, so it is never run by this job instance, and its running node is released at once.
                verify(jobFacade).releaseRunningNodeIfOwned(1, jobInstanceId);
                // Sharding item 0 is still executing, so its running node is kept until it returns.
                verify(jobFacade, never()).releaseRunningNodeIfOwned(eq(0), anyString());
            } finally {
                stuckJob.release();
            }
            awaitExecutorIdle(executor);
            verify(jobItemExecutor, times(1)).process(any(), any(), any(), any());
            verify(jobFacade, times(1)).releaseRunningNodeIfOwned(1, jobInstanceId);
            // Sharding item 0 returns after the execution has ended, so its running node is released then.
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).untilAsserted(() -> verify(jobFacade).releaseRunningNodeIfOwned(0, jobInstanceId));
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteReleasesRunningNodesOfShardingItemsWhenPoolIsShutDownWithoutTimeout() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        String jobInstanceId = addJobInstanceToRegistry();
        ElasticJobExecutor executor = createExecutorWithTimeout(0L, null);
        try {
            executor.shutdown();
            executor.execute();
            verify(jobItemExecutor, never()).process(any(), any(), any(), any());
            // Neither sharding item is submitted to the shut down pool, so nobody runs them on this job instance, and their running nodes are released.
            verify(jobFacade).releaseRunningNodeIfOwned(0, jobInstanceId);
            verify(jobFacade).releaseRunningNodeIfOwned(1, jobInstanceId);
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteReleasesRunningNodesOfShardingItemsWhenPoolIsShutDownWithTimeout() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        String jobInstanceId = addJobInstanceToRegistry();
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, null);
        try {
            executor.shutdown();
            executor.execute();
            verify(jobItemExecutor, never()).process(any(), any(), any(), any());
            verify(jobFacade).releaseRunningNodeIfOwned(0, jobInstanceId);
            verify(jobFacade).releaseRunningNodeIfOwned(1, jobInstanceId);
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteKeepsRunningNodesOfQueuedShardingItemsOfFailoverJobWhenInterrupted() throws InterruptedException, ExecutionException, TimeoutException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        String jobInstanceId = addJobInstanceToRegistry();
        ElasticJobExecutor executor = createExecutorWithTimeout(0L, "SINGLE_THREAD", true);
        try {
            Thread executeThread = new Thread(executor::execute);
            executeThread.start();
            try {
                assertTrue(stuckJob.awaitStarted());
                executeThread.interrupt();
                executeThread.join(TimeUnit.SECONDS.toMillis(5L));
                assertFalse(executeThread.isAlive());
                // Sharding item 1 is queued behind the stuck sharding item 0. It is never run by this job instance, and a job with failover keeps its running node,
                // so that the failover of another instance takes it over. The node is kept deterministically, whatever the registry center does with an interrupted thread.
                verify(jobFacade, never()).registerShardingItemsCompleted(argThat(each -> each.getShardingItemParameters().keySet().equals(Collections.singleton(1))), any());
                verify(jobFacade, never()).releaseRunningNodeIfOwned(eq(1), anyString());
            } finally {
                stuckJob.release();
            }
            awaitExecutorIdle(executor);
            verify(jobItemExecutor, times(1)).process(any(), any(), any(), any());
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).untilAsserted(() -> verify(jobFacade).releaseRunningNodeIfOwned(0, jobInstanceId));
            verify(jobFacade, never()).releaseRunningNodeIfOwned(eq(1), anyString());
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteKeepsRunningNodesOfShardingItemsOfFailoverJobWhenPoolIsShutDown() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        addJobInstanceToRegistry();
        ElasticJobExecutor executor = createExecutorWithTimeout(0L, null, true);
        try {
            executor.shutdown();
            executor.execute();
            verify(jobItemExecutor, never()).process(any(), any(), any(), any());
            // Neither sharding item runs on this job instance. A job with failover keeps their running nodes for the failover of another instance.
            verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
            verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), anyString());
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteReleasesRunningNodesOfShardingItemsWhenPoolRejectsSubmissionWithoutTimeout() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        String jobInstanceId = addJobInstanceToRegistry();
        ElasticJobExecutor executor = createExecutorWithTimeout(0L, null);
        replaceExecutorService(executor, createRejectingExecutorService());
        try {
            executor.execute();
            verify(jobItemExecutor, never()).process(any(), any(), any(), any());
            // The pool was shut down after it was checked, so no sharding item is submitted, and nobody runs them on this job instance.
            verify(jobFacade).releaseRunningNodeIfOwned(0, jobInstanceId);
            verify(jobFacade).releaseRunningNodeIfOwned(1, jobInstanceId);
            verify(jobFacade, never()).registerJobCompleted(eq(shardingContexts), any());
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteSingleShardingItemInCallingThreadWhenPoolRejectsSubmissionWithTimeout() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, null);
        replaceExecutorService(executor, createRejectingExecutorService());
        executor.execute();
        verify(jobItemExecutor).process(any(), any(), any(), any());
        verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
    }
    
    @Test
    @Timeout(10)
    void assertRegisterJobCompletedWithJobInstanceWhichExecutedItems() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        String jobInstanceId = addJobInstanceToRegistry();
        ElasticJobExecutor executor = createExecutorWithTimeout(60_000L, null);
        replaceExecutorService(executor, createRejectingExecutorService());
        try {
            executor.execute();
            // The running nodes are removed only if they still belong to the instance which executed the item.
            verify(jobFacade).registerJobCompleted(shardingContexts, jobInstanceId);
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    @Timeout(10)
    void assertExecuteDoesNotStartMisfiredExecutionOnceShutdownIsPrepared() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        ElasticJobExecutor executor = createExecutorWithTimeout(0L, null);
        executor.prepareShutdown();
        executor.execute();
        // The misfired items are left to the next run of the job, instead of being started again while the job is shut down.
        verify(jobItemExecutor, times(2)).process(any(), any(), any(), any());
        verify(jobFacade, never()).clearMisfire(shardingContexts.getShardingItemParameters().keySet());
        verify(jobFacade).registerRunCompleted(any());
    }
    
    @Test
    @Timeout(10)
    void assertExecuteDoesNotStartItemsOnceProcessingItemsAreSnapshotted() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        ElasticJobExecutor executor = createExecutorWithTimeout(0L, null);
        // The graceful shutdown node lists the items which are processing when it is written, so an item which starts afterwards would be missing from it.
        assertTrue(executor.getProcessingItems().isEmpty());
        executor.execute();
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        // The refused sharding item is not reported as completed together with the others, which would remove the running nodes of all of them.
        verify(jobFacade, never()).registerJobCompleted(any(), any());
    }
    
    @Test
    @Timeout(10)
    void assertExecuteRegistersJobCompletedWhenInterruptedAfterAllItemsReturned() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        final String jobInstanceId = addJobInstanceToRegistry();
        ElasticJobExecutor executor = createExecutorWithTimeout(0L, null);
        replaceExecutorService(executor, createInterruptingCallerRunsExecutorService());
        try {
            executor.execute();
            assertTrue(Thread.currentThread().isInterrupted(), "the interrupted status of the thread is restored");
        } finally {
            Thread.interrupted();
            JobRegistry.getInstance().shutdown("test_job");
        }
        verify(jobItemExecutor, times(2)).process(any(), any(), any(), any());
        // Every sharding item has returned when the thread waiting for them is interrupted, so the job is completed as a whole, and not item by item.
        verify(jobFacade).registerJobCompleted(shardingContexts, jobInstanceId);
        verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
        verify(jobFacade, never()).releaseRunningNodeIfOwned(anyInt(), anyString());
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, "");
    }
    
    @Test
    @Timeout(10)
    void assertExecuteRegistersJobCompletedWithJobInstanceWhenShardingItemCannotBeCreated() {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        String jobInstanceId = addJobInstanceToRegistry();
        try (MockedStatic<IpUtils> ipUtils = mockStatic(IpUtils.class)) {
            ipUtils.when(IpUtils::getIp).thenThrow(new HostException("ip is null"));
            assertThrows(HostException.class, elasticJobExecutor::execute);
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        // The running nodes have been written for the job instance, so the completion removes them, and the job is not left running.
        verify(jobFacade).registerJobCompleted(shardingContexts, jobInstanceId);
        verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
    }
    
    @Test
    void assertExecuteRegistersJobCompletedWithoutJobInstanceWhenJobHasNoJobInstance() {
        // The JobRegistry is static, and a test which has run before may have left a job instance of the job in it. This test needs a job without a job instance.
        JobRegistry.getInstance().shutdown("test_job");
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        try (MockedStatic<IpUtils> ipUtils = mockStatic(IpUtils.class)) {
            ipUtils.when(IpUtils::getIp).thenThrow(new HostException("ip is null"));
            assertThrows(HostException.class, elasticJobExecutor::execute);
        }
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
        // No job instance has written a running node, so no running node is removed, but the job is not left running.
        verify(jobFacade).registerJobCompleted(shardingContexts, null);
        verify(jobFacade, never()).registerShardingItemsCompleted(any(), any());
    }
    
    @Test
    @Timeout(10)
    void assertIsProcessingItemsExcludesGivenThreadsOnly() throws InterruptedException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0, 1);
        Collection<Thread> itemThreads = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            itemThreads.add(Thread.currentThread());
            return stuckJob.answer(invocation);
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        Thread executeThread = new Thread(elasticJobExecutor::execute);
        executeThread.start();
        try {
            assertTrue(stuckJob.awaitStarted());
            assertThat(itemThreads.size(), is(2));
            assertTrue(elasticJobExecutor.isProcessingItems(Collections.emptyList()));
            assertTrue(elasticJobExecutor.isProcessingItems(Collections.singletonList(Thread.currentThread())));
            // Both sharding items are executing, so excluding the thread of one of them does not mean that nothing is processed.
            assertTrue(elasticJobExecutor.isProcessingItems(Collections.singletonList(itemThreads.iterator().next())));
            assertFalse(elasticJobExecutor.isProcessingItems(itemThreads));
        } finally {
            stuckJob.release();
        }
        executeThread.join(TimeUnit.SECONDS.toMillis(5L));
        assertFalse(executeThread.isAlive());
        assertFalse(elasticJobExecutor.isProcessingItems(Collections.emptyList()));
    }
    
    @Test
    @Timeout(10)
    void assertGetProcessingItemsListsShardingItemsWhichAreExecuting() throws InterruptedException {
        ShardingContexts shardingContexts = createMultipleShardingContexts();
        prepareForIsNotMisfire(jobFacade, shardingContexts);
        StuckJob stuckJob = new StuckJob(false, 0, 1);
        doAnswer(stuckJob).when(jobItemExecutor).process(any(), any(), any(), any());
        Thread executeThread = new Thread(elasticJobExecutor::execute);
        executeThread.start();
        try {
            assertTrue(stuckJob.awaitStarted());
            assertThat(elasticJobExecutor.getProcessingItems(), containsInAnyOrder(0, 1));
        } finally {
            stuckJob.release();
        }
        executeThread.join(TimeUnit.SECONDS.toMillis(5L));
        assertFalse(executeThread.isAlive());
        // The sharding items have returned, so none of them is listed any more.
        assertTrue(elasticJobExecutor.getProcessingItems().isEmpty());
    }
    
    private ExecutorService createRejectingExecutorService() {
        ExecutorService result = mock(ExecutorService.class);
        when(result.submit(any(Runnable.class))).thenThrow(new RejectedExecutionException("The pool has been shut down."));
        return result;
    }
    
    private ExecutorService createInterruptingCallerRunsExecutorService() {
        ExecutorService result = mock(ExecutorService.class);
        when(result.submit(any(Runnable.class))).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            // The calling thread is interrupted once a sharding item has returned, so it is interrupted when it starts to wait for the sharding items, which have all returned by then.
            Thread.currentThread().interrupt();
            return CompletableFuture.completedFuture(null);
        });
        return result;
    }
    
    private void replaceExecutorService(final ElasticJobExecutor executor, final ExecutorService executorService) {
        ExecutorServiceReloader executorServiceReloader = (ExecutorServiceReloader) ReflectionUtils.getFieldValue(executor, "executorServiceReloader");
        ReflectionUtils.setFieldValue(executorServiceReloader, "executorService", executorService);
    }
    
    private String addJobInstanceToRegistry() {
        JobRegistry.getInstance().addJobInstance("test_job", JobInstance.createLocalInstance());
        return JobRegistry.getInstance().getJobInstance("test_job").getJobInstanceId();
    }
    
    private ShardingContexts createSingleShardingContexts() {
        return createSingleShardingContexts(ExecutionType.READY);
    }
    
    private ShardingContexts createSingleShardingContexts(final ExecutionType executionType) {
        Map<Integer, String> map = new HashMap<>(1, 1);
        map.put(0, "A");
        return new ShardingContexts("test_job@-@0@-@" + executionType.name() + "@-@127.0.0.1@-@1", "test_job", 1, "", map);
    }
    
    private ShardingContexts createMultipleShardingContexts() {
        Map<Integer, String> map = new HashMap<>(2, 1);
        map.put(0, "A");
        map.put(1, "B");
        return new ShardingContexts("test_job@-@0,1@-@READY@-@127.0.0.1@-@1", "test_job", 2, "", map);
    }
    
    private void prepareForIsNotMisfire(final JobFacade jobFacade, final ShardingContexts shardingContexts) {
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false);
        lenient().when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false);
    }
    
    private ElasticJobExecutor createExecutorWithTimeout(final long executionTimeoutMillis, final String threadPoolType) {
        return createExecutorWithTimeout(executionTimeoutMillis, threadPoolType, false);
    }
    
    private ElasticJobExecutor createExecutorWithTimeout(final long executionTimeoutMillis, final String threadPoolType, final boolean failover) {
        return createExecutorWithTimeout(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(failover)
                .jobErrorHandlerType("FOO").jobExecutorThreadPoolSizeProviderType(threadPoolType).executionTimeoutMillis(executionTimeoutMillis).build());
    }
    
    private ElasticJobExecutor createExecutorWithTimeout(final JobConfiguration timeoutJobConfig) {
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(timeoutJobConfig);
        ElasticJobExecutor result = new ElasticJobExecutor(fooJob, timeoutJobConfig, jobFacade);
        ReflectionUtils.setFieldValue(result, "jobItemExecutor", jobItemExecutor);
        when(jobErrorHandlerReloader.getJobErrorHandler()).thenReturn(jobErrorHandler);
        ReflectionUtils.setFieldValue(result, "jobErrorHandlerReloader", jobErrorHandlerReloader);
        timeoutExecutors.add(result);
        return result;
    }
    
    private List<JobExecutionEvent> getPostedCompleteEvents() {
        ArgumentCaptor<JobExecutionEvent> captor = ArgumentCaptor.forClass(JobExecutionEvent.class);
        verify(jobFacade, atLeastOnce()).postJobExecutionEvent(captor.capture());
        return captor.getAllValues().stream().filter(each -> null != each.getCompleteTime()).collect(Collectors.toList());
    }
    
    private List<JobExecutionTimeoutException> getHandledTimeoutExceptions() {
        ArgumentCaptor<Throwable> captor = ArgumentCaptor.forClass(Throwable.class);
        verify(jobErrorHandler, atLeastOnce()).handleException(eq("test_job"), captor.capture());
        captor.getAllValues().forEach(each -> assertThat(each, instanceOf(JobExecutionTimeoutException.class)));
        return captor.getAllValues().stream().map(JobExecutionTimeoutException.class::cast).collect(Collectors.toList());
    }
    
    private void awaitExecutorIdle(final ElasticJobExecutor executor) throws InterruptedException, ExecutionException, TimeoutException {
        ExecutorServiceReloader executorServiceReloader = (ExecutorServiceReloader) ReflectionUtils.getFieldValue(executor, "executorServiceReloader");
        executorServiceReloader.getExecutorService().submit(() -> {
        }).get(5L, TimeUnit.SECONDS);
    }
    
    private void verifyForIsNotMisfire(final JobFacade jobFacade, final ShardingContexts shardingContexts) {
        try {
            verify(jobFacade).checkJobExecutionEnvironment();
        } catch (final JobExecutionEnvironmentException ex) {
            throw new RuntimeException(ex);
        }
        verify(jobFacade).postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_STAGING, "Job 'test_job' execute begin.");
        verify(jobFacade).beforeJobExecuted(shardingContexts);
        verify(jobFacade).registerJobBegin(shardingContexts);
        verify(jobFacade).registerJobCompleted(eq(shardingContexts), any());
        verify(jobFacade).afterJobExecuted(shardingContexts);
    }
}
