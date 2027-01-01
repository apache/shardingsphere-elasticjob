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
import org.apache.shardingsphere.elasticjob.kernel.executor.threadpool.ExecutorServiceReloader;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.JobErrorHandlerReloader;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.fixture.executor.ClassedFooJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// A scheduler which another one of the same job has replaced has its own executor, whose sharding items may still be running.
@ExtendWith(MockitoExtension.class)
class ElasticJobExecutorReplacementTest {
    
    private final CountDownLatch started = new CountDownLatch(2);
    
    private final CountDownLatch released = new CountDownLatch(1);
    
    private final CountDownLatch interrupted = new CountDownLatch(2);
    
    // The executors of a job share static state, and the threads of a test may still be running when the next one starts, so each test has its own job.
    private final String jobName = "replacement_job_" + UUID.randomUUID();
    
    @Mock
    private FooJob fooJob;
    
    @Mock
    private JobFacade jobFacade;
    
    @Mock
    private ClassedFooJobExecutor jobItemExecutor;
    
    private ElasticJobExecutor replacedExecutor;
    
    private ElasticJobExecutor newerExecutor;
    
    @BeforeEach
    void setUp() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 2).cron("0/1 * * * * ?").build();
        when(jobFacade.loadJobConfiguration(true)).thenReturn(jobConfig);
        replacedExecutor = new ElasticJobExecutor(fooJob, jobConfig, jobFacade);
        ReflectionUtils.setFieldValue(replacedExecutor, "jobItemExecutor", jobItemExecutor);
        newerExecutor = new ElasticJobExecutor(fooJob, jobConfig, jobFacade);
        Map<Integer, String> items = new HashMap<>();
        items.put(0, "A");
        items.put(1, "B");
        lenient().when(jobFacade.getShardingContexts()).thenReturn(new ShardingContexts(
                jobName + "@-@0,1@-@READY@-@" + new JobInstance("127.0.0.1@-@1").getJobInstanceId(), jobName, 2, "", items));
        lenient().when(jobFacade.registerRunningNode(anyInt(), any())).thenReturn(true);
        lenient().doAnswer(invocation -> {
            started.countDown();
            try {
                released.await();
            } catch (final InterruptedException ignored) {
                interrupted.countDown();
            }
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
    }
    
    @Test
    @Timeout(30)
    void assertNewerExecutorSeesAndInterruptsShardingItemsOfReplacedOne() throws InterruptedException {
        Thread executingThread = new Thread(replacedExecutor::execute);
        executingThread.start();
        try {
            assertTrue(started.await(10L, TimeUnit.SECONDS));
            assertTrue(newerExecutor.isProcessingItems(Collections.emptySet()));
            assertThat(newerExecutor.getProcessingItems(), containsInAnyOrder(0, 1));
            newerExecutor.interruptRunningItems();
            assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        } finally {
            released.countDown();
        }
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(newerExecutor.isProcessingItems(Collections.emptySet()));
        assertTrue(newerExecutor.getProcessingItems().isEmpty());
    }
    
    // The graceful shutdown of the newer scheduler lists the items which are being processed, and no item may start afterwards.
    @Test
    @Timeout(30)
    void assertNoItemOfReplacedExecutorStartsAfterSnapshotWhichDidNotListIt() throws InterruptedException {
        CountDownLatch inListener = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        doAnswer(invocation -> {
            inListener.countDown();
            go.await();
            return null;
        }).when(jobFacade).beforeJobExecuted(any());
        released.countDown();
        Thread executingThread = new Thread(replacedExecutor::execute);
        executingThread.start();
        assertTrue(inListener.await(10L, TimeUnit.SECONDS));
        assertTrue(newerExecutor.getProcessingItems().isEmpty());
        go.countDown();
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
    }
    
    // An execution which was fired before its scheduler was replaced may begin after the executor has been closed as idle.
    @Test
    @Timeout(30)
    void assertExecutionWhichBeginsAfterReplacedExecutorIsClosedRunsItsItems() {
        released.countDown();
        replacedExecutor.retire();
        replacedExecutor.execute();
        verify(jobItemExecutor, times(2)).process(any(), any(), any(), any());
        assertFalse(newerExecutor.hasRetiredExecutions());
    }
    
    @Test
    @Timeout(30)
    void assertShutdownStopsExecutionOfReplacedExecutor() throws InterruptedException {
        Thread executingThread = new Thread(replacedExecutor::execute);
        executingThread.start();
        try {
            assertTrue(started.await(10L, TimeUnit.SECONDS));
            replacedExecutor.retire();
            assertTrue(newerExecutor.hasRetiredExecutions());
            assertThat(interrupted.getCount(), is(2L));
            newerExecutor.shutdown();
            assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        } finally {
            released.countDown();
        }
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
        // The interrupted execution does not wait for the threads of its sharding items, which return on their own.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !newerExecutor.hasRetiredExecutions());
    }
    
    // The thread which closes the idle retired executor is held up before it closes, while an execution which was fired before the replacement begins.
    @Test
    @Timeout(30)
    void assertCloseOfRetiredExecutorDoesNotCloseResourcesOfExecutionWhichOpensThemAgain() throws InterruptedException {
        released.countDown();
        ExecutorServiceReloader reloader = spy((ExecutorServiceReloader) ReflectionUtils.getFieldValue(replacedExecutor, "executorServiceReloader"));
        ReflectionUtils.setFieldValue(replacedExecutor, "executorServiceReloader", reloader);
        CountDownLatch closing = new CountDownLatch(1);
        CountDownLatch mayClose = new CountDownLatch(1);
        CountDownLatch closeReturned = new CountDownLatch(1);
        CountDownLatch inListener = new CountDownLatch(1);
        doAnswer(invocation -> {
            closing.countDown();
            mayClose.await();
            invocation.callRealMethod();
            closeReturned.countDown();
            return null;
        }).doCallRealMethod().when(reloader).close();
        doAnswer(invocation -> {
            inListener.countDown();
            closeReturned.await();
            return null;
        }).when(jobFacade).beforeJobExecuted(any());
        Thread retiringThread = new Thread(replacedExecutor::retire);
        retiringThread.start();
        assertTrue(closing.await(10L, TimeUnit.SECONDS));
        Thread executingThread = new Thread(replacedExecutor::execute);
        executingThread.start();
        // The execution either waits for the close to end, or it has opened the resources again already.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.BLOCKED == executingThread.getState() || 0L == inListener.getCount());
        mayClose.countDown();
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
        retiringThread.join(TimeUnit.SECONDS.toMillis(10L));
        verify(jobItemExecutor, times(2)).process(any(), any(), any(), any());
    }
    
    @Test
    @Timeout(30)
    void assertExecutionWhichCannotOpenResourcesAgainIsNotCounted() {
        JobErrorHandlerReloader reloader = spy((JobErrorHandlerReloader) ReflectionUtils.getFieldValue(replacedExecutor, "jobErrorHandlerReloader"));
        ReflectionUtils.setFieldValue(replacedExecutor, "jobErrorHandlerReloader", reloader);
        doThrow(new IllegalStateException("Cannot create the error handler.")).when(reloader).reopen(any());
        replacedExecutor.retire();
        assertThrows(IllegalStateException.class, replacedExecutor::execute);
        assertFalse(((Map<?, ?>) ReflectionUtils.getStaticFieldValue(ElasticJobExecutor.class, "EXECUTIONS_IN_PROGRESS")).containsKey(jobName));
    }
    
    @Test
    @Timeout(30)
    void assertExecutionOfReplacedExecutorDoesNotBeginOnceJobIsShutDown() {
        released.countDown();
        replacedExecutor.retire();
        newerExecutor.shutdown();
        replacedExecutor.execute();
        verify(jobFacade, never()).beforeJobExecuted(any());
    }
    
    @Test
    @Timeout(30)
    void assertExecutionOfReplacedExecutorDoesNotBeginOnceProcessingItemsAreListed() {
        released.countDown();
        replacedExecutor.retire();
        assertTrue(newerExecutor.getProcessingItems().isEmpty());
        replacedExecutor.execute();
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
    }
    
    // The scheduler may be shut down from the registry center first, and shut down again by the application once a newer scheduler of the job is registered.
    @Test
    @Timeout(30)
    void assertRetireExecutorWhichIsShutDownDoesNotOpenItsResourcesAgain() {
        released.countDown();
        replacedExecutor.shutdown();
        replacedExecutor.retire();
        replacedExecutor.execute();
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
    }
    
    @Test
    @Timeout(30)
    void assertShutDownExecutorDoesNotCreateResourcesAgain() {
        released.countDown();
        ExecutorServiceReloader executorServiceReloader = spy((ExecutorServiceReloader) ReflectionUtils.getFieldValue(replacedExecutor, "executorServiceReloader"));
        ReflectionUtils.setFieldValue(replacedExecutor, "executorServiceReloader", executorServiceReloader);
        replacedExecutor.shutdown();
        replacedExecutor.execute();
        verify(executorServiceReloader, never()).reloadIfNecessary(any());
    }
    
    // The interruption of an execution which can still submit sharding items to its thread pool would be consumed, and the items dropped.
    @Test
    @Timeout(30)
    void assertShutdownClosesThreadPoolOfReplacedExecutorBeforeItInterrupts() throws InterruptedException {
        ExecutorServiceReloader executorServiceReloader = spy((ExecutorServiceReloader) ReflectionUtils.getFieldValue(replacedExecutor, "executorServiceReloader"));
        ReflectionUtils.setFieldValue(replacedExecutor, "executorServiceReloader", executorServiceReloader);
        // The execution consumes its interruption at once, so the call is recorded rather than the flag of the thread.
        AtomicBoolean executionInterrupted = new AtomicBoolean();
        Thread executingThread = new Thread(replacedExecutor::execute) {
            
            @Override
            public void interrupt() {
                executionInterrupted.set(true);
                super.interrupt();
            }
        };
        AtomicBoolean interruptedBeforeClose = new AtomicBoolean();
        doAnswer(invocation -> {
            interruptedBeforeClose.set(executionInterrupted.get());
            return invocation.callRealMethod();
        }).when(executorServiceReloader).close();
        // The sharding items outlive the shutdown of their thread pool, or the execution may be over before it is to be interrupted.
        doAnswer(invocation -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(released);
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        executingThread.start();
        try {
            assertTrue(started.await(10L, TimeUnit.SECONDS));
            replacedExecutor.retire();
            newerExecutor.shutdown();
            assertTrue(executionInterrupted.get());
            assertFalse(interruptedBeforeClose.get());
        } finally {
            released.countDown();
        }
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
    }
}
