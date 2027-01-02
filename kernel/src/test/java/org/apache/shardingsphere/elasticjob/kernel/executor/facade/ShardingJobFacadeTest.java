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

import com.google.common.collect.Lists;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionEnvironmentException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.dependency.DependencyService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionContextService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.ElasticJobListenerCaller;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.TestElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.tracing.event.JobTracingEventBus;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobFailoverEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobMisfireEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobShardingEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStateEvent;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ItemFence;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobEvent;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShardingJobFacadeTest {
    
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
    private DependencyService dependencyService;
    
    @Mock
    private JobTracingEventBus jobTracingEventBus;
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private ElasticJobListenerCaller caller;
    
    private ShardingJobFacade shardingJobFacade;
    
    private StringBuilder orderResult;
    
    @BeforeEach
    void setUp() {
        orderResult = new StringBuilder();
        shardingJobFacade = new ShardingJobFacade(null, "test_job",
                Arrays.asList(new TestElasticJobListener(caller, "l1", 2, orderResult), new TestElasticJobListener(caller, "l2", 1, orderResult)), null);
        ReflectionUtils.setSuperclassFieldValue(shardingJobFacade, "configService", configService);
        ReflectionUtils.setSuperclassFieldValue(shardingJobFacade, "shardingService", shardingService);
        ReflectionUtils.setSuperclassFieldValue(shardingJobFacade, "executionContextService", executionContextService);
        ReflectionUtils.setSuperclassFieldValue(shardingJobFacade, "executionService", executionService);
        ReflectionUtils.setSuperclassFieldValue(shardingJobFacade, "failoverService", failoverService);
        ReflectionUtils.setSuperclassFieldValue(shardingJobFacade, "dependencyService", dependencyService);
        ReflectionUtils.setSuperclassFieldValue(shardingJobFacade, "jobTracingEventBus", jobTracingEventBus);
        ReflectionUtils.setSuperclassFieldValue(shardingJobFacade, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(shardingJobFacade, "configService", configService);
        ReflectionUtils.setFieldValue(shardingJobFacade, "shardingService", shardingService);
        ReflectionUtils.setFieldValue(shardingJobFacade, "executionContextService", executionContextService);
        ReflectionUtils.setFieldValue(shardingJobFacade, "executionService", executionService);
        ReflectionUtils.setFieldValue(shardingJobFacade, "failoverService", failoverService);
    }
    
    @AfterEach
    void tearDown() {
        // The registry of the jobs is static, so what a test has registered in it is removed, also when the test fails.
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertRegisterRunCompletedRegistersNothing() {
        shardingJobFacade.registerRunCompleted("127.0.0.1@-@0");
        verifyNoInteractions(configService, shardingService, executionContextService, executionService, failoverService, jobNodeStorage);
    }
    
    @Test
    // A wait for a reconnection which never ends must fail the test, not hang it.
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertIsExecutionFencedWhenConnectionVersionIsChanged() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        JobRegistry.getInstance().markRegistryCenterSessionLost("test_job");
        assertTrue(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 0L));
    }
    
    @Test
    @Timeout(10)
    void assertIsExecutionFencedWithoutWaitingForReconnectionWhenShutdownHasStarted() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        when(jobScheduleController.isShutdownStarted()).thenReturn(true);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        assertTrue(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 0L));
    }
    
    @Test
    @Timeout(10)
    void assertIsExecutionFencedWhenShutdownEndsItsWaitBeforeJobIsRestored() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        when(jobScheduleController.isShutdownStarted()).thenReturn(true);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        lenient().when(shardingService.getItemFence(0)).thenReturn(new ItemFence(0L, "127.0.0.1@-@0"));
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        // The connection is available again, and the job is still being restored.
        Runnable restorationEnd = JobRegistry.getInstance().beginRegistryCenterRestoration("test_job");
        assertTrue(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 0L));
        restorationEnd.run();
        assertFalse(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 0L));
    }
    
    @Test
    void assertIsExecutionFencedWhenShardingItemIsAssignedToAnotherInstance() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        when(shardingService.getItemFence(0)).thenReturn(new ItemFence(0L, "127.0.0.1@-@1"));
        assertTrue(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 0L));
    }
    
    @Test
    void assertIsNotExecutionFencedWhenShardingItemIsAssignedToLocalInstance() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        when(shardingService.getItemFence(0)).thenReturn(new ItemFence(0L, "127.0.0.1@-@0"));
        assertFalse(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 0L));
    }
    
    @Test
    void assertIsExecutionFencedWhenConnectionChangesWhileOwnerIsRead() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        when(shardingService.getItemFence(0)).thenAnswer(invocation -> {
            // The session is lost after the owner has been read, so the execution is fenced all the same.
            JobRegistry.getInstance().markRegistryCenterSessionLost("test_job");
            return new ItemFence(0L, "127.0.0.1@-@0");
        });
        assertTrue(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 0L));
    }
    
    @Test
    void assertIsNotExecutionFencedWhenShardingItemIsAssignedToLocalInstanceWithoutFence() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        when(shardingService.getItemFence(0)).thenReturn(new ItemFence(2L, "127.0.0.1@-@1"));
        // A version without fences has assigned the item to this instance, and left the fence as it was.
        when(shardingService.isAssignedWithoutFence(0, "127.0.0.1@-@0", "127.0.0.1")).thenReturn(true);
        assertFalse(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 2L));
        assertTrue(shardingJobFacade.isItemAssignedTo(0, "127.0.0.1@-@0"));
        // A token which was taken after the execution read its own still fences it.
        assertTrue(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 1L));
        // So does a fence which a sharding has replaced while the nodes of the version without fences were read.
        when(shardingService.getItemFence(0)).thenReturn(new ItemFence(2L, "127.0.0.1@-@1"), new ItemFence(3L, "127.0.0.1@-@1"));
        assertTrue(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 2L));
    }
    
    @Test
    void assertIsExecutionFencedWhenShardingItemIsAssignedAgainAfterTheTokenWasRead() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        when(shardingService.getItemFence(0)).thenReturn(new ItemFence(2L, "127.0.0.1@-@0"));
        assertTrue(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 1L));
        assertFalse(shardingJobFacade.isExecutionFenced(connectionVersion, 0, 2L));
    }
    
    @Test
    void assertIsExecutionFencedWhenExecutionBeganWithUnavailableConnection() {
        String jobName = "unavailable_connection_facade_job";
        ShardingJobFacade facade = createFacadeOfJob(jobName);
        JobRegistry.getInstance().addJobInstance(jobName, new JobInstance("127.0.0.1@-@0"));
        try {
            JobRegistry.getInstance().markRegistryCenterUnavailable(jobName);
            long connectionVersion = facade.getRegistryCenterConnectionVersion();
            assertThat(connectionVersion, is(JobFacade.UNAVAILABLE_CONNECTION_VERSION));
            // The version has not changed since the execution began, as the connection was unavailable then too, but the execution must not run on it.
            assertTrue(facade.isExecutionFenced(connectionVersion, 0, 0L));
            verifyNoInteractions(shardingService);
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertIsExecutionFencedWhenJobInstanceIsNotRegistered() {
        ShardingJobFacade facade = createFacadeOfJob("unregistered_instance_facade_job");
        assertTrue(facade.isExecutionFenced(facade.getRegistryCenterConnectionVersion(), 0, 0L));
        verifyNoInteractions(shardingService);
    }
    
    @Test
    void assertRegisterRunningNode() {
        when(executionService.registerRunningNode(0, "127.0.0.1@-@0")).thenReturn(true);
        when(executionService.registerRunningNode(1, "127.0.0.1@-@0")).thenReturn(false);
        assertTrue(shardingJobFacade.registerRunningNode(0, "127.0.0.1@-@0"));
        assertFalse(shardingJobFacade.registerRunningNode(1, "127.0.0.1@-@0"));
    }
    
    @Test
    void assertIsItemAssignedTo() {
        when(shardingService.getItemFence(2)).thenReturn(new ItemFence(3L, "127.0.0.1@-@0"));
        assertTrue(shardingJobFacade.isItemAssignedTo(2, "127.0.0.1@-@0"));
        assertFalse(shardingJobFacade.isItemAssignedTo(2, "127.0.0.1@-@1"));
    }
    
    @Test
    void assertGetFencingTokens() {
        when(shardingService.getItemFence(1)).thenReturn(new ItemFence(9L, "127.0.0.1@-@0"));
        when(shardingService.getItemFence(2)).thenReturn(new ItemFence(4L, "127.0.0.1@-@1"));
        Map<Integer, Long> expected = new LinkedHashMap<>(2, 1);
        expected.put(1, 9L);
        expected.put(2, 4L);
        // The token of a sharding item is the one of its fence, so each sharding item has its own.
        assertThat(shardingJobFacade.getFencingTokens(Arrays.asList(1, 2)), is(expected));
    }
    
    @Test
    void assertUpdateFailoverCompleteIfOwned() {
        shardingJobFacade.updateFailoverCompleteIfOwned(1, "127.0.0.1@-@0");
        verify(failoverService).updateFailoverCompleteIfOwned(1, "127.0.0.1@-@0");
    }
    
    @Test
    void assertRearmFailoverItemIfOwned() {
        shardingJobFacade.rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        verify(failoverService).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
    }
    
    @Test
    @Timeout(10)
    void assertRearmFailoverItemIfOwnedIsSkippedWhenShutdownStartsWhileConnectionIsLost() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        when(jobScheduleController.isShutdownStarted()).thenReturn(true);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        shardingJobFacade.rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        verify(failoverService, never()).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
    }
    
    @Test
    @Timeout(10)
    void assertRearmFailoverItemIfOwnedWaitsForConnection() throws InterruptedException {
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        Thread handBack = new Thread(() -> shardingJobFacade.rearmFailoverItemIfOwned(2, "127.0.0.1@-@0"));
        startAndAwaitWaiting(handBack);
        handBack.join(300L);
        assertTrue(handBack.isAlive());
        verify(failoverService, never()).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        JobRegistry.getInstance().beginRegistryCenterRestoration("test_job").run();
        handBack.join();
        verify(failoverService).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
    }
    
    @Test
    void assertRearmFailoverItemIfOwnedWhileJobShutsDownWithAvailableRegistryCenter() {
        registerJobShutDownWhen(new AtomicBoolean(true));
        AtomicBoolean handedBack = new AtomicBoolean();
        // The hand back takes longer than one wait for its thread, and it is not given up, as the registry center is available.
        doAnswer(invocation -> {
            Thread.sleep(300L);
            handedBack.set(true);
            return null;
        }).when(failoverService).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        shardingJobFacade.rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        assertTrue(handedBack.get());
    }
    
    @Test
    // The default thread mode only interrupts the test, which does not end a wait that ignores the interruption.
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertRearmFailoverItemIfOwnedGivesUpWhenShutdownStartsAndConnectionIsLostWhileItWaitsForLeaderLatch() throws InterruptedException {
        AtomicBoolean shutdownStarted = new AtomicBoolean();
        registerJobShutDownWhen(shutdownStarted);
        CountDownLatch waitEnded = new CountDownLatch(1);
        AtomicReference<Thread> waiting = new AtomicReference<>();
        doAnswer(invocation -> {
            waiting.set(Thread.currentThread());
            return waitForLeaderLatchWhileShutDown(shutdownStarted, waitEnded);
        }).when(failoverService).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        shardingJobFacade.rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        assertTrue(waitEnded.await(5L, TimeUnit.SECONDS));
        // The abandoned thread writes again if it finds the connection available, so it ends before the job leaves the registry, which the next tests share.
        waiting.get().join();
    }
    
    @Test
    // The default thread mode only interrupts the test, which does not end a wait that ignores the interruption.
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertFailoverIfNoneClaimedGivesUpWhenShutdownStartsAndConnectionIsLostWhileItWaitsForLeaderLatch() throws InterruptedException {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        AtomicBoolean shutdownStarted = new AtomicBoolean();
        registerJobShutDownWhen(shutdownStarted);
        CountDownLatch waitEnded = new CountDownLatch(1);
        doAnswer(invocation -> waitForLeaderLatchWhileShutDown(shutdownStarted, waitEnded)).when(failoverService).failoverIfNoneClaimed();
        shardingJobFacade.failoverIfNoneClaimed();
        assertTrue(waitEnded.await(5L, TimeUnit.SECONDS));
    }
    
    @Test
    // The default thread mode only interrupts the test, which does not end a wait that ignores the interruption.
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertRearmFailoverItemIfOwnedGivesUpWhenJobIsRemovedFromRegistryWhileItWaitsForLeaderLatch() throws InterruptedException {
        registerJobShutDownWhen(new AtomicBoolean(true));
        CountDownLatch waitEnded = new CountDownLatch(1);
        doAnswer(invocation -> {
            // The shutdown removes the job from the registry, and the state of its connection with it, while the leader latch is waited for.
            JobRegistry.getInstance().shutdown("test_job");
            try {
                new CountDownLatch(1).await();
            } catch (final InterruptedException ex) {
                waitEnded.countDown();
            }
            return null;
        }).when(failoverService).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        shardingJobFacade.rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        assertTrue(waitEnded.await(5L, TimeUnit.SECONDS));
    }
    
    @Test
    @Timeout(10)
    void assertAwaitRegistryCenterReconnectionWaitsWhileConnectionIsInterrupted() throws InterruptedException {
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        assertFalse(shardingJobFacade.awaitRegistryCenterReconnection(connectionVersion));
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        AtomicBoolean waited = new AtomicBoolean();
        Thread execution = new Thread(() -> waited.set(shardingJobFacade.awaitRegistryCenterReconnection(connectionVersion)));
        startAndAwaitWaiting(execution);
        execution.join(300L);
        assertTrue(execution.isAlive());
        JobRegistry.getInstance().beginRegistryCenterRestoration("test_job").run();
        execution.join();
        assertTrue(waited.get());
    }
    
    @Test
    @Timeout(10)
    void assertAwaitRegistryCenterReconnectionWaitsUntilJobIsRestored() throws InterruptedException {
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        // The connection is available from the reconnection on, and the job is restored after that.
        final Runnable restorationEnd = JobRegistry.getInstance().beginRegistryCenterRestoration("test_job");
        AtomicBoolean waited = new AtomicBoolean();
        Thread execution = new Thread(() -> waited.set(shardingJobFacade.awaitRegistryCenterReconnection(connectionVersion)));
        startAndAwaitWaiting(execution);
        execution.join(300L);
        assertTrue(execution.isAlive());
        restorationEnd.run();
        execution.join();
        assertTrue(waited.get());
    }
    
    @Test
    // The default thread mode only interrupts the test, which does not end a wait that ignores the interruption.
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertAwaitRegistryCenterReconnectionEndsWhenItsThreadIsInterrupted() {
        long connectionVersion = shardingJobFacade.getRegistryCenterConnectionVersion();
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        Thread.currentThread().interrupt();
        assertFalse(shardingJobFacade.awaitRegistryCenterReconnection(connectionVersion));
        assertTrue(Thread.interrupted());
    }
    
    @Test
    // The default thread mode only interrupts the test, which does not end a wait that ignores the interruption.
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertRearmFailoverItemIfOwnedIsSkippedWhenItsThreadIsInterruptedWhileConnectionIsLost() {
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        Thread.currentThread().interrupt();
        shardingJobFacade.rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        assertTrue(Thread.interrupted());
        verify(failoverService, never()).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
    }
    
    @Test
    @Timeout(20)
    void assertRearmFailoverItemIfOwnedWaitsForLeaderLatchWhileJobIsRegistered() {
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        AtomicBoolean handedBack = new AtomicBoolean();
        // Only the wait for a job which has left the registry is bounded, and this hand back takes longer than that bound.
        doAnswer(invocation -> {
            Thread.sleep(3500L);
            handedBack.set(true);
            return null;
        }).when(failoverService).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        shardingJobFacade.rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        assertTrue(handedBack.get());
    }
    
    private void registerJobShutDownWhen(final AtomicBoolean shutdownStarted) {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        when(jobScheduleController.isShutdownStarted()).thenAnswer(invocation -> shutdownStarted.get());
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
    }
    
    // The connection is lost, and the job is shut down, while the leader latch is waited for, so only an interruption ends the wait.
    private Object waitForLeaderLatchWhileShutDown(final AtomicBoolean shutdownStarted, final CountDownLatch waitEnded) {
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        shutdownStarted.set(true);
        try {
            new CountDownLatch(1).await();
        } catch (final InterruptedException ex) {
            waitEnded.countDown();
        }
        return null;
    }
    
    @Test
    @Timeout(10)
    void assertRearmFailoverItemIfOwnedGivesUpWhenItsThreadIsInterruptedWhileItWaitsForLeaderLatch() throws InterruptedException {
        Thread caller = Thread.currentThread();
        CountDownLatch waitEnded = new CountDownLatch(1);
        AtomicReference<Thread> waiting = new AtomicReference<>();
        doAnswer(invocation -> {
            waiting.set(Thread.currentThread());
            caller.interrupt();
            try {
                new CountDownLatch(1).await();
            } catch (final InterruptedException ex) {
                waitEnded.countDown();
            }
            return null;
        }).when(failoverService).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        shardingJobFacade.rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        assertTrue(Thread.interrupted());
        assertTrue(waitEnded.await(5L, TimeUnit.SECONDS));
        // The abandoned thread writes again if a later test interrupts the connection before it ends, so it ends first.
        waiting.get().join();
    }
    
    @Test
    void assertRearmFailoverItemIfOwnedThrowsFailureOfHandBack() {
        doThrow(new IllegalStateException("The registry center failed.")).when(failoverService).rearmFailoverItemIfOwned(2, "127.0.0.1@-@0");
        assertThrows(IllegalStateException.class, () -> shardingJobFacade.rearmFailoverItemIfOwned(2, "127.0.0.1@-@0"));
    }
    
    @Test
    @Timeout(10)
    void assertReleaseRunningNodeAgainOnceConnectionIsAvailable() throws InterruptedException {
        writeWhileConnectionIsUnavailable(() -> shardingJobFacade.releaseRunningNodeIfOwned(2, "127.0.0.1@-@0"));
        verify(executionService, times(2)).releaseRunningNodeIfOwned(2, "127.0.0.1@-@0");
    }
    
    @Test
    @Timeout(10)
    void assertUpdateFailoverCompleteAgainOnceConnectionIsAvailable() throws InterruptedException {
        writeWhileConnectionIsUnavailable(() -> shardingJobFacade.updateFailoverCompleteIfOwned(1, "127.0.0.1@-@0"));
        verify(failoverService, times(2)).updateFailoverCompleteIfOwned(1, "127.0.0.1@-@0");
    }
    
    @Test
    @Timeout(10)
    void assertRegisterJobCompletedAgainOnceConnectionIsAvailable() throws InterruptedException {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", Collections.singletonMap(0, ""));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        writeWhileConnectionIsUnavailable(() -> shardingJobFacade.registerJobCompleted(shardingContexts, "127.0.0.1@-@0"));
        verify(executionService, times(2)).registerJobCompleted(shardingContexts, "127.0.0.1@-@0");
    }
    
    @Test
    @Timeout(10)
    void assertRegisterShardingItemsCompletedAgainOnceConnectionIsAvailable() throws InterruptedException {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 2, "", Collections.singletonMap(0, ""));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").build());
        writeWhileConnectionIsUnavailable(() -> shardingJobFacade.registerShardingItemsCompleted(shardingContexts, "127.0.0.1@-@0"));
        verify(executionService, times(2)).registerShardingItemsCompleted(shardingContexts, "127.0.0.1@-@0");
    }
    
    @Test
    @Timeout(10)
    void assertReleaseRunningNodeAgainAfterConnectionIsLostWhileItIsReleased() throws InterruptedException {
        doAnswer(invocation -> {
            JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
            return null;
        }).doNothing().when(executionService).releaseRunningNodeIfOwned(2, "127.0.0.1@-@0");
        Thread release = new Thread(() -> shardingJobFacade.releaseRunningNodeIfOwned(2, "127.0.0.1@-@0"));
        startAndAwaitWaiting(release);
        release.join(300L);
        assertTrue(release.isAlive());
        JobRegistry.getInstance().beginRegistryCenterRestoration("test_job").run();
        release.join();
        verify(executionService, times(2)).releaseRunningNodeIfOwned(2, "127.0.0.1@-@0");
    }
    
    @Test
    @Timeout(10)
    void assertReleaseRunningNodeDoesNotWaitForConnectionWhenShutdownStarts() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        when(jobScheduleController.isShutdownStarted()).thenReturn(true);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        shardingJobFacade.releaseRunningNodeIfOwned(2, "127.0.0.1@-@0");
        verify(executionService).releaseRunningNodeIfOwned(2, "127.0.0.1@-@0");
    }
    
    private void writeWhileConnectionIsUnavailable(final Runnable write) throws InterruptedException {
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        Thread writer = new Thread(write);
        startAndAwaitWaiting(writer);
        writer.join(300L);
        assertTrue(writer.isAlive());
        JobRegistry.getInstance().beginRegistryCenterRestoration("test_job").run();
        writer.join();
    }
    
    // Each check of the wait asks whether the shutdown has started, so the thread has slept once it has asked twice. A thread may start late on a busy machine, and would
    // otherwise find the connection restored already. The state of the thread is not sampled, as the sampling and the sleeps have the same interval.
    private void startAndAwaitWaiting(final Thread thread) {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        thread.start();
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> mockingDetails(jobScheduleController).getInvocations().stream()
                .filter(each -> "isShutdownStarted".equals(each.getMethod().getName())).count() >= 2L);
    }
    
    @Test
    void assertSetMisfire() {
        shardingJobFacade.setMisfire(Arrays.asList(0, 2));
        verify(executionService).setMisfire(Arrays.asList(0, 2));
    }
    
    @Test
    void assertLoad() {
        JobConfiguration expected = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build();
        when(configService.load(true)).thenReturn(expected);
        assertThat(shardingJobFacade.loadJobConfiguration(true), is(expected));
    }
    
    @Test
    void assertCheckMaxTimeDiffSecondsTolerable() throws JobExecutionEnvironmentException {
        shardingJobFacade.checkJobExecutionEnvironment();
        verify(configService).checkMaxTimeDiffSecondsTolerable();
    }
    
    @Test
    void assertFailoverIfUnnecessary() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        shardingJobFacade.failoverIfNecessary();
        verify(failoverService, times(0)).failoverIfNecessary();
    }
    
    @Test
    void assertFailoverIfNecessary() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        shardingJobFacade.failoverIfNecessary();
        verify(failoverService).failoverIfNecessary();
    }
    
    @Test
    void assertFailoverIfNoneClaimed() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        shardingJobFacade.failoverIfNoneClaimed();
        verify(failoverService).failoverIfNoneClaimed();
    }
    
    @Test
    void assertFailoverIfNoneClaimedOffersItemsWhileJobIsRunning() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        JobRegistry.getInstance().setJobRunning("test_job", true);
        try {
            shardingJobFacade.failoverIfNoneClaimed();
        } finally {
            JobRegistry.getInstance().setJobRunning("test_job", false);
        }
        verify(failoverService).offerFailoverItems();
        verify(failoverService, never()).failoverIfNoneClaimed();
    }
    
    @Test
    void assertFailoverIfNoneClaimedWhenFailoverDisabled() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        shardingJobFacade.failoverIfNoneClaimed();
        verify(failoverService, never()).failoverIfNoneClaimed();
    }
    
    @Test
    void assertRegisterJobCompletedUpdatesFailoverWhenRunningNodesCannotBeRemoved() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.singletonMap(0, "A"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        doThrow(new IllegalStateException("The registry center is unavailable.")).when(executionService).registerJobCompleted(eq(shardingContexts), any());
        assertThrows(IllegalStateException.class, () -> shardingJobFacade.registerJobCompleted(shardingContexts, "127.0.0.1@-@0"));
        // The items have run, so their failover is completed all the same.
        verify(failoverService).updateFailoverComplete(eq(shardingContexts.getShardingItemParameters().keySet()), any());
    }
    
    @Test
    void assertRegisterJobCompletedReportsFailureOfRunningNodesRemovalWhenFailoverCompletionFails() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.singletonMap(0, "A"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        IllegalStateException removalFailure = new IllegalStateException("The running nodes cannot be removed.");
        doThrow(removalFailure).when(executionService).registerJobCompleted(eq(shardingContexts), any());
        doThrow(new IllegalStateException("The failover cannot be completed.")).when(failoverService).updateFailoverComplete(eq(shardingContexts.getShardingItemParameters().keySet()), any());
        IllegalStateException actual = assertThrows(IllegalStateException.class, () -> shardingJobFacade.registerJobCompleted(shardingContexts, "127.0.0.1@-@0"));
        assertSame(removalFailure, actual);
        assertThat(actual.getSuppressed().length, is(1));
        assertThat(actual.getSuppressed()[0].getMessage(), is("The failover cannot be completed."));
    }
    
    @Test
    void assertRegisterJobBegin() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        shardingJobFacade.registerJobBegin(shardingContexts);
        verify(executionService).registerJobBegin(shardingContexts);
    }
    
    @Test
    void assertRegisterJobCompletedWhenFailoverDisabled() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        shardingJobFacade.registerJobCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(executionService).registerJobCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(failoverService, times(0)).updateFailoverComplete(shardingContexts.getShardingItemParameters().keySet(), "127.0.0.1@-@1");
    }
    
    @Test
    void assertRegisterJobCompletedWhenFailoverEnabled() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        shardingJobFacade.registerJobCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(executionService).registerJobCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(failoverService).updateFailoverComplete(shardingContexts.getShardingItemParameters().keySet(), "127.0.0.1@-@1");
    }
    
    @Test
    void assertRegisterShardingItemsCompletedWhenFailoverDisabled() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.singletonMap(1, ""));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        shardingJobFacade.registerShardingItemsCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(executionService).registerShardingItemsCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(failoverService, never()).updateFailoverComplete(any(), any());
    }
    
    @Test
    void assertRegisterShardingItemsCompletedWhenFailoverEnabled() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.singletonMap(1, ""));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        shardingJobFacade.registerShardingItemsCompleted(shardingContexts, "127.0.0.1@-@1");
        // Only the failover nodes of the sharding items which have completed, and which still belong to the job instance, are removed, and the job is not completed as a whole.
        verify(executionService).registerShardingItemsCompleted(shardingContexts, "127.0.0.1@-@1");
        verify(failoverService).updateFailoverComplete(Collections.singleton(1), "127.0.0.1@-@1");
        verify(executionService, never()).registerJobCompleted(any(), any());
    }
    
    @Test
    void assertGetShardingContextForScheduledFireTime() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Arrays.asList(0, 1));
        when(executionContextService.getJobShardingContext(Arrays.asList(0, 1))).thenReturn(shardingContexts);
        assertThat(shardingJobFacade.getShardingContexts(123456789L), is(shardingContexts));
        verify(shardingService).shardingIfNecessary(123456789L);
    }
    
    @Test
    void assertGetShardingContextForScheduledFireTimeWithTolerance() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Arrays.asList(0, 1));
        when(executionContextService.getJobShardingContext(Arrays.asList(0, 1))).thenReturn(shardingContexts);
        assertThat(shardingJobFacade.getShardingContexts(123456789L, 900L), is(shardingContexts));
        verify(shardingService).shardingIfNecessary(123456789L, 900L);
    }
    
    @Test
    void assertGetShardingContextWhenIsFailoverEnableAndFailover() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        when(failoverService.getLocalFailoverItems()).thenReturn(Collections.singletonList(1));
        when(executionContextService.getJobShardingContext(Collections.singletonList(1), ExecutionType.FAILOVER)).thenReturn(shardingContexts);
        assertThat(shardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService, times(0)).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenIsFailoverEnableAndNotFailover() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        when(failoverService.getLocalFailoverItems()).thenReturn(Collections.emptyList());
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0, 1));
        when(failoverService.getLocalTakeOffItems()).thenReturn(Collections.singletonList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(1))).thenReturn(shardingContexts);
        assertThat(shardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenIsFailoverDisable() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Arrays.asList(0, 1));
        when(executionContextService.getJobShardingContext(Arrays.asList(0, 1))).thenReturn(shardingContexts);
        assertThat(shardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextWhenHasDisabledItems() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0, 1));
        when(executionService.getDisabledItems(Arrays.asList(0, 1))).thenReturn(Collections.singletonList(1));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        assertThat(shardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService).shardingIfNecessary();
    }
    
    @Test
    void assertGetShardingContextTakesBackShardingItemsBeforeTheirTokensAreRead() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0, 1));
        when(executionService.getDisabledItems(Arrays.asList(0, 1))).thenReturn(Collections.singletonList(1));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0)))
                .thenReturn(new ShardingContexts("fake_task_id", "test_job", 3, "", Collections.emptyMap()));
        Collection<Integer> takenBack = new ArrayList<>();
        when(shardingService.takeBackShardingItems(any(), eq("127.0.0.1@-@0"))).thenAnswer(invocation -> {
            // The disabled items have been removed by then.
            takenBack.addAll(invocation.getArgument(0));
            return Collections.emptyMap();
        });
        shardingJobFacade.getShardingContexts();
        assertThat(takenBack, is(Collections.singletonList(0)));
        InOrder inOrder = inOrder(shardingService, executionContextService);
        inOrder.verify(shardingService).takeBackShardingItems(any(), eq("127.0.0.1@-@0"));
        inOrder.verify(executionContextService).getJobShardingContext(Collections.singletonList(0));
    }
    
    @Test
    void assertGetShardingContextTakesNothingBackWithoutJobInstanceOrShardingItems() {
        JobRegistry.getInstance().shutdown("test_job");
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0, 1), new ArrayList<>());
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 3, "", Collections.emptyMap());
        when(executionContextService.getJobShardingContext(any())).thenReturn(shardingContexts);
        assertThat(shardingJobFacade.getShardingContexts(), is(shardingContexts));
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        assertThat(shardingJobFacade.getShardingContexts(), is(shardingContexts));
        verify(shardingService, never()).takeBackShardingItems(any(), any());
    }
    
    @Test
    void assertRetainReadyShardingContextsKeepsFencingTokensOfReadyShardingItems() {
        Map<Integer, String> shardingItemParameters = new LinkedHashMap<>(2, 1);
        shardingItemParameters.put(0, "a");
        shardingItemParameters.put(1, "b");
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 3, "param", shardingItemParameters);
        Map<Integer, Long> fencingTokens = new LinkedHashMap<>(2, 1);
        fencingTokens.put(0, 6L);
        fencingTokens.put(1, 7L);
        shardingContexts.setFencingTokens(fencingTokens);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).dependsOn("upstream_job").build());
        when(dependencyService.retainReadyShardingItems(shardingItemParameters.keySet())).thenReturn(Collections.singletonList(1));
        ShardingContexts actual = shardingJobFacade.retainReadyShardingContexts(shardingContexts);
        assertThat(actual.getShardingItemParameters(), is(Collections.singletonMap(1, "b")));
        // The sharding items which are left run under the assignments which their fencing tokens stand for, so they are not fenced.
        assertThat(actual.getFencingTokens(), is(Collections.singletonMap(1, 7L)));
        assertThat(actual.getTaskId(), is("fake_task_id"));
        assertThat(actual.getJobParameter(), is("param"));
    }
    
    @Test
    void assertRetainReadyShardingContextsReturnsShardingContextsOfJobWithoutDependency() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 3, "", Collections.singletonMap(0, "a"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        assertSame(shardingContexts, shardingJobFacade.retainReadyShardingContexts(shardingContexts));
        verify(dependencyService, never()).retainReadyShardingItems(any());
    }
    
    @Test
    void assertGetShardingContextOfDependentJobKeepsFencingToken() {
        Map<Integer, String> shardingItemParameters = new LinkedHashMap<>(2, 1);
        shardingItemParameters.put(0, "a");
        shardingItemParameters.put(1, "b");
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 3, "", shardingItemParameters);
        Map<Integer, Long> fencingTokens = new LinkedHashMap<>(2, 1);
        fencingTokens.put(0, 9L);
        fencingTokens.put(1, 3L);
        shardingContexts.setFencingTokens(fencingTokens);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).dependsOn("upstream_job").build());
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0, 1));
        when(executionContextService.getJobShardingContext(Arrays.asList(0, 1))).thenReturn(shardingContexts);
        when(dependencyService.retainReadyShardingItems(shardingItemParameters.keySet())).thenReturn(Collections.singletonList(0));
        ShardingContexts actual = shardingJobFacade.getShardingContexts();
        assertThat(actual.getShardingItemParameters(), is(Collections.singletonMap(0, "a")));
        assertThat(actual.getFencingToken(0), is(9L));
        assertThat(actual.getFencingTokens(), is(Collections.singletonMap(0, 9L)));
    }
    
    @Test
    void assertGetShardingContextOfDependentJobCompletesFailoverOfItemsNotReadyForJobInstance() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@1"));
        try {
            prepareFailoverShardingContextsOfDependentJob();
            ShardingContexts actual = shardingJobFacade.getShardingContexts();
            assertThat(actual.getShardingItemParameters(), is(Collections.singletonMap(2, "c")));
            // The sharding item which is not ready completed its round before its instance crashed, so its failover is complete, as far as its failover nodes still
            // belong to the job instance, which the failover service checks.
            verify(failoverService).updateFailoverComplete(Collections.singletonList(1), "127.0.0.1@-@1");
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    void assertGetShardingContextOfDependentJobWithoutJobInstanceNamesNoOwnerOfFailover() {
        JobRegistry.getInstance().shutdown("test_job");
        prepareFailoverShardingContextsOfDependentJob();
        ShardingContexts actual = shardingJobFacade.getShardingContexts();
        assertThat(actual.getShardingItemParameters(), is(Collections.singletonMap(2, "c")));
        // Without a job instance the failover nodes cannot be checked for their owner, so no job instance is named, and the failover service completes nothing.
        verify(failoverService).updateFailoverComplete(Collections.singletonList(1), null);
    }
    
    @Test
    void assertGetShardingContextOfDependentJobWithoutFailoverDoesNotCompleteFailover() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 3, "", Collections.singletonMap(0, "a"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).dependsOn("upstream_job").build());
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0));
        when(executionContextService.getJobShardingContext(Collections.singletonList(0))).thenReturn(shardingContexts);
        when(dependencyService.retainReadyShardingItems(shardingContexts.getShardingItemParameters().keySet())).thenReturn(Collections.singletonList(0));
        assertThat(shardingJobFacade.getShardingContexts().getShardingItemParameters(), is(Collections.singletonMap(0, "a")));
        verify(failoverService, never()).getLocalFailoverItems();
        verify(failoverService, never()).updateFailoverComplete(any(), any());
    }
    
    @Test
    void assertMisfireIfRunning() {
        when(executionService.misfireIfHasRunningItems(Arrays.asList(0, 1))).thenReturn(true);
        assertThat(shardingJobFacade.misfireIfRunning(Arrays.asList(0, 1)), is(true));
    }
    
    @Test
    void assertIsExecuteMisfiredForDependentJobWhenMisfireIsDisabled() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).dependsOn("upstream_job").misfire(false).build());
        when(shardingService.isNeedSharding()).thenReturn(false);
        when(executionService.getMisfiredJobItems(Arrays.asList(0, 1))).thenReturn(Collections.singletonList(0));
        assertThat(shardingJobFacade.isExecuteMisfired(Arrays.asList(0, 1)), is(true));
    }
    
    @Test
    void assertIsNotExecuteMisfiredForJobWithoutDependencyWhenMisfireIsDisabled() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").misfire(false).build());
        assertThat(shardingJobFacade.isExecuteMisfired(Arrays.asList(0, 1)), is(false));
    }
    
    @Test
    void assertClearMisfire() {
        shardingJobFacade.clearMisfire(Arrays.asList(0, 1));
        verify(executionService).clearMisfire(Arrays.asList(0, 1));
    }
    
    @Test
    void assertIsNeedSharding() {
        when(shardingService.isNeedSharding()).thenReturn(true);
        assertThat(shardingJobFacade.isNeedSharding(), is(true));
    }
    
    @Test
    void assertBeforeJobExecuted() {
        shardingJobFacade.beforeJobExecuted(new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap()));
        verify(caller, times(2)).before();
        assertThat(orderResult.toString(), is("l2l1"));
    }
    
    @Test
    void assertAfterJobExecuted() {
        shardingJobFacade.afterJobExecuted(new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap()));
        verify(caller, times(2)).after();
        assertThat(orderResult.toString(), is("l2l1"));
    }
    
    @Test
    void assertBeforeJobExecutedCallsEveryListenerWhenListenersFail() {
        IllegalStateException first = new IllegalStateException("first");
        IllegalStateException second = new IllegalStateException("second");
        doThrow(first).doThrow(second).when(caller).before();
        IllegalStateException actual = assertThrows(IllegalStateException.class,
                () -> shardingJobFacade.beforeJobExecuted(new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap())));
        verify(caller, times(2)).before();
        assertSame(first, actual);
        assertSame(second, actual.getSuppressed()[0]);
    }
    
    @Test
    void assertAfterJobExecutedCallsEveryListenerWhenListenersFail() {
        IllegalStateException first = new IllegalStateException("first");
        IllegalStateException second = new IllegalStateException("second");
        doThrow(first).doThrow(second).when(caller).after();
        IllegalStateException actual = assertThrows(IllegalStateException.class,
                () -> shardingJobFacade.afterJobExecuted(new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap())));
        verify(caller, times(2)).after();
        assertSame(first, actual);
        assertSame(second, actual.getSuppressed()[0]);
    }
    
    @Test
    void assertCompleteJobListenersCallsTheListenersWhichWereCalledBeforeTheJob() {
        doThrow(new IllegalStateException("first")).doNothing().when(caller).before();
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        assertThrows(IllegalStateException.class, () -> shardingJobFacade.beforeJobExecuted(shardingContexts));
        orderResult.setLength(0);
        shardingJobFacade.completeJobListeners(shardingContexts);
        shardingJobFacade.completeJobListeners(shardingContexts);
        verify(caller).after();
        assertThat(orderResult.toString(), is("l1"));
    }
    
    @Test
    void assertCompleteJobListenersDoesNothingAfterJobExecuted() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.emptyMap());
        shardingJobFacade.beforeJobExecuted(shardingContexts);
        shardingJobFacade.afterJobExecuted(shardingContexts);
        shardingJobFacade.completeJobListeners(shardingContexts);
        verify(caller, times(2)).after();
    }
    
    @Test
    void assertPostJobExecutionEvent() {
        shardingJobFacade.postJobExecutionEvent(null);
        verify(jobTracingEventBus).post(null);
    }
    
    @Test
    void assertPostJobStatusTraceEvent() {
        shardingJobFacade.postJobStatusTraceEvent("test_job@-@0-2,5@-@READY@-@127.0.0.1@-@1", State.TASK_RUNNING, "");
        JobStatusTraceEvent actual = getPostedJobStatusTraceEvent();
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getTaskId(), is("test_job@-@0-2,5@-@READY@-@127.0.0.1@-@1"));
        assertThat(actual.getSlaveId(), is("127.0.0.1"));
        assertThat(actual.getExecutionType(), is(ExecutionType.READY));
        assertThat(actual.getShardingItems(), is("0-2,5"));
        assertThat(actual.getState(), is(State.TASK_RUNNING));
        assertThat(actual.getMessage(), is(""));
    }
    
    @Test
    void assertPostJobStatusTraceEventWithoutShardingItems() {
        shardingJobFacade.postJobStatusTraceEvent("test_job@-@@-@READY@-@127.0.0.1@-@1", State.TASK_FINISHED, "Sharding item for job 'test_job' is empty.");
        assertThat(getPostedJobStatusTraceEvent().getShardingItems(), is(""));
    }
    
    @Test
    void assertPostShardingEventWithResharding() {
        when(jobTracingEventBus.isRuntimeEventsEnabled()).thenReturn(true);
        when(shardingService.isNeedSharding()).thenReturn(true);
        prepareShardingContexts();
        shardingJobFacade.getShardingContexts();
        JobShardingEvent actual = getPostedEvent(JobShardingEvent.class);
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getShardingItemCount(), is(2));
        assertThat(actual.isResharded(), is(true));
    }
    
    @Test
    void assertPostShardingEventWithoutResharding() {
        when(jobTracingEventBus.isRuntimeEventsEnabled()).thenReturn(true);
        when(shardingService.isNeedSharding()).thenReturn(false);
        prepareShardingContexts();
        shardingJobFacade.getShardingContexts();
        assertThat(getPostedEvent(JobShardingEvent.class).isResharded(), is(false));
    }
    
    @Test
    void assertPostShardingEventDoesNotReadRegistryCenterWithoutListener() {
        prepareShardingContexts();
        shardingJobFacade.getShardingContexts();
        verify(shardingService, never()).isNeedSharding();
        assertThat(getPostedEvent(JobShardingEvent.class).isResharded(), is(false));
    }
    
    @Test
    void assertPostShardingEventIgnoresRegistryCenterFailure() {
        when(jobTracingEventBus.isRuntimeEventsEnabled()).thenReturn(true);
        when(shardingService.isNeedSharding()).thenThrow(new IllegalStateException("registry center"));
        prepareShardingContexts();
        assertThat(shardingJobFacade.getShardingContexts().getShardingItemParameters().size(), is(2));
        assertThat(getPostedEvent(JobShardingEvent.class).isResharded(), is(false));
    }
    
    @Test
    void assertGetFailoverShardingContextsPostsShardingEvent() {
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.singletonMap(1, "a"));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).monitorExecution(true).build());
        when(failoverService.getLocalFailoverItems()).thenReturn(Collections.singletonList(1));
        when(executionContextService.getJobShardingContext(Collections.singletonList(1), ExecutionType.FAILOVER)).thenReturn(shardingContexts);
        shardingJobFacade.getShardingContexts();
        JobShardingEvent actual = getPostedEvent(JobShardingEvent.class);
        assertThat(actual.getShardingItemCount(), is(1));
        assertThat(actual.isResharded(), is(false));
    }
    
    @Test
    void assertPostMisfireAndFailoverEvent() {
        JobMisfireEvent misfireEvent = new JobMisfireEvent("test_job");
        JobFailoverEvent failoverEvent = new JobFailoverEvent("test_job", 2);
        shardingJobFacade.postJobMisfireEvent(misfireEvent);
        shardingJobFacade.postJobFailoverEvent(failoverEvent);
        verify(jobTracingEventBus).post(misfireEvent);
        verify(jobTracingEventBus).post(failoverEvent);
    }
    
    @Test
    void assertPostEventIgnoresEventBusFailure() {
        org.mockito.Mockito.doThrow(new java.util.concurrent.RejectedExecutionException()).when(jobTracingEventBus).post(any());
        shardingJobFacade.postJobMisfireEvent(new JobMisfireEvent("test_job"));
        shardingJobFacade.postJobFailoverEvent(new JobFailoverEvent("test_job", 1));
        shardingJobFacade.postJobShardingEvent(new JobShardingEvent("test_job", 1, false));
    }
    
    @Test
    void assertPostJobStateEvent() {
        when(jobTracingEventBus.isRuntimeEventsEnabled()).thenReturn(true);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@1", null, "127.0.0.1"));
        try {
            when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Arrays.asList("127.0.0.1@-@1", "127.0.0.2@-@2", "127.0.0.3@-@3"));
            when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn("DISABLED");
            shardingJobFacade.postJobStateEvent();
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
        JobStateEvent actual = getPostedEvent(JobStateEvent.class);
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getOnlineInstanceCount(), is(3));
        assertThat(actual.isPaused(), is(true));
    }
    
    @Test
    void assertPostJobStateEventWithEnabledServer() {
        when(jobTracingEventBus.isRuntimeEventsEnabled()).thenReturn(true);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@1", null, "127.0.0.1"));
        try {
            when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Collections.singletonList("127.0.0.1@-@1"));
            when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn("ENABLED");
            shardingJobFacade.postJobStateEvent();
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
        JobStateEvent actual = getPostedEvent(JobStateEvent.class);
        assertThat(actual.getOnlineInstanceCount(), is(1));
        assertThat(actual.isPaused(), is(false));
    }
    
    @Test
    void assertPostJobStateEventDoesNotReadRegistryCenterWithoutListener() {
        shardingJobFacade.postJobStateEvent();
        verify(jobNodeStorage, never()).getJobNodeChildrenKeys(any());
        verify(jobTracingEventBus, never()).post(any());
    }
    
    @Test
    void assertPostJobStateEventIgnoresRegistryCenterFailure() {
        when(jobTracingEventBus.isRuntimeEventsEnabled()).thenReturn(true);
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenThrow(new IllegalStateException("registry center"));
        shardingJobFacade.postJobStateEvent();
        verify(jobTracingEventBus, never()).post(any());
    }
    
    // The local failover items 1 and 2 of a dependent job with failover, of which only the item 2 is ready.
    private void prepareFailoverShardingContextsOfDependentJob() {
        Map<Integer, String> shardingItemParameters = new LinkedHashMap<>(2, 1);
        shardingItemParameters.put(1, "b");
        shardingItemParameters.put(2, "c");
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 3, "", shardingItemParameters);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).dependsOn("upstream_job").failover(true).build());
        when(failoverService.getLocalFailoverItems()).thenReturn(Arrays.asList(1, 2));
        when(dependencyService.retainReadyShardingItems(Arrays.asList(1, 2))).thenReturn(Collections.singletonList(2));
        when(executionContextService.getJobShardingContext(Arrays.asList(1, 2), ExecutionType.FAILOVER)).thenReturn(shardingContexts);
        when(dependencyService.retainReadyShardingItems(shardingItemParameters.keySet())).thenReturn(Collections.singletonList(2));
    }
    
    private void prepareShardingContexts() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        when(shardingService.getLocalShardingItems()).thenReturn(Lists.newArrayList(0, 1));
        when(executionContextService.getJobShardingContext(Arrays.asList(0, 1)))
                .thenReturn(new ShardingContexts("fake_task_id", "test_job", 3, "", java.util.stream.Stream.of(0, 1).collect(java.util.stream.Collectors.toMap(each -> each, each -> ""))));
    }
    
    private <T> T getPostedEvent(final Class<T> eventClass) {
        ArgumentCaptor<JobEvent> captor = ArgumentCaptor.forClass(JobEvent.class);
        verify(jobTracingEventBus).post(captor.capture());
        assertThat(captor.getValue(), instanceOf(eventClass));
        return eventClass.cast(captor.getValue());
    }
    
    private JobStatusTraceEvent getPostedJobStatusTraceEvent() {
        ArgumentCaptor<JobStatusTraceEvent> captor = ArgumentCaptor.forClass(JobStatusTraceEvent.class);
        verify(jobTracingEventBus).post(captor.capture());
        return captor.getValue();
    }
    
    private ShardingJobFacade createFacadeOfJob(final String jobName) {
        ShardingJobFacade result = new ShardingJobFacade(null, jobName, Collections.emptyList(), null);
        ReflectionUtils.setSuperclassFieldValue(result, "shardingService", shardingService);
        return result;
    }
}
