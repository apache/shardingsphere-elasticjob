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

package org.apache.shardingsphere.elasticjob.kernel.internal.listener;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.Arrays;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.after;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RegistryCenterConnectionStateListenerTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private ConfigurationService configService;
    
    @Mock
    private ServerService serverService;
    
    @Mock
    private InstanceService instanceService;
    
    @Mock
    private ShardingService shardingService;
    
    @Mock
    private ExecutionService executionService;
    
    @Mock
    private FailoverService failoverService;
    
    @Mock
    private JobScheduleController jobScheduleController;
    
    private RegistryCenterConnectionStateListener regCenterConnectionStateListener;
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @BeforeEach
    void setUp() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        regCenterConnectionStateListener = new RegistryCenterConnectionStateListener(null, "test_job");
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "configService", configService);
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "serverService", serverService);
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "instanceService", instanceService);
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "shardingService", shardingService);
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "executionService", executionService);
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "failoverService", failoverService);
    }
    
    @Test
    @Timeout(30)
    void assertLossIsHandledWhileEarlierReconnectionIsStillBeingRestored() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        try {
            regCenterConnectionStateListener.onStateChanged(null, State.LOST);
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            regCenterConnectionStateListener.onStateChanged(null, State.LOST);
            verify(jobScheduleController, times(2)).interruptRunningItems();
        } finally {
            released.countDown();
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
        // The connection was lost again meanwhile, so the job stays paused until the next reconnection.
        verify(jobScheduleController, never()).resumeJob();
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
    }
    
    @Test
    @Timeout(30)
    void assertJobStaysPausedWhenConnectionIsInterruptedWhileItIsBeingRestored() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
        } finally {
            released.countDown();
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
        verify(jobScheduleController, never()).resumeJob();
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
    }
    
    @Test
    @Timeout(30)
    void assertLaterReconnectionRestoresJobWhenRestorationInBackgroundFails() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        AtomicBoolean failing = new AtomicBoolean(true);
        // Like a call to a registry center which is lost again.
        doAnswer(invocation -> {
            restorer.set(Thread.currentThread());
            if (failing.get()) {
                throw new IllegalStateException("The registry center is unavailable.");
            }
            return null;
        }).when(instanceService).persistOnline();
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> null != restorer.get());
        restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
        verify(jobScheduleController, never()).resumeJob();
        failing.set(false);
        restorer.set(null);
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> null != restorer.get());
        restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
        verify(jobScheduleController).resumeJob();
    }
    
    @Test
    @Timeout(30)
    void assertCallerOfRegistryCenterDoesNotWaitForRestorationInBackground() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        // The first report is made on the thread which reports the states, the second one by a call to the registry center.
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true, false);
        Thread caller = new Thread(() -> regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED));
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            caller.start();
            caller.join(TimeUnit.SECONDS.toMillis(10L));
            assertFalse(caller.isAlive());
            verify(jobScheduleController).resumeJob();
        } finally {
            released.countDown();
            caller.join(TimeUnit.SECONDS.toMillis(10L));
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
    }
    
    @Test
    @Timeout(30)
    void assertReconnectionWhichTheConnectionIsLostAfterIsNotRestored() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            // It waits for the one which is blocked, and the connection is lost before its turn comes.
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            regCenterConnectionStateListener.onStateChanged(regCenter, State.LOST);
        } finally {
            released.countDown();
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
        verify(instanceService, after(500L).times(1)).persistOnline();
    }
    
    @Test
    @Timeout(30)
    void assertReconnectionWhichWaitedWhileItsJobWasShutDownAndRegisteredAgainIsNotRestored() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            // It waits for the one which is blocked, and the job is replaced before its turn comes.
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            JobRegistry.getInstance().shutdown("test_job");
            JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
            JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        } finally {
            released.countDown();
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
        verify(instanceService, after(500L).times(1)).persistOnline();
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertLossWhichIsReportedWhileTheLockOfScheduleControllerIsHeldDoesNotWaitForResumption() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        doAnswer(invocation -> {
            restorer.set(Thread.currentThread());
            return null;
        }).when(instanceService).persistOnline();
        // The mock keeps the synchronized methods of the schedule controller, so this is the lock which its resumption takes.
        synchronized (jobScheduleController) {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> isWaitingForMonitor(restorer.get(), jobScheduleController));
            regCenterConnectionStateListener.onStateChanged(regCenter, State.LOST);
        }
        // A verification holds the lock of the mock while it runs, as the verified method is synchronized, so the restoration is waited for first.
        restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
        // The loss pauses the job, and so does the resumption which it came in the middle of.
        verify(jobScheduleController, times(2)).pauseJob();
    }
    
    @Test
    @Timeout(30)
    void assertRestorationsInBackgroundRunOneAtATime() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            verify(instanceService, after(500L).times(1)).persistOnline();
        } finally {
            released.countDown();
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
        // A verification which waits holds the lock of the mock of the schedule controller, which its resumption takes, so it is verified again and again instead.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> verify(jobScheduleController, times(2)).resumeJob());
        verify(instanceService, times(2)).persistOnline();
    }
    
    @Test
    @Timeout(30)
    void assertRestorationOfShutDownJobDoesNotLetRunsOfJobRegisteredAgainGoOn() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            JobRegistry.getInstance().shutdown("test_job");
            JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
            JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
            // As the listener of the new job does when it restores the job, which the listener of the old one is not told.
            JobRegistry.getInstance().beginRegistryCenterRestoration("test_job");
        } finally {
            released.countDown();
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
        assertTrue(isRunAwaitingReconnection());
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertRestorationWhichANewerOneOvertakesDoesNotPauseTheJob() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        // The restorations run on the calling threads, as the one of a read which finds the session expired does.
        Thread reader = new Thread(() -> regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED));
        synchronized (jobScheduleController) {
            reader.start();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> isWaitingForMonitor(reader, jobScheduleController));
            regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        }
        reader.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(reader.isAlive());
        // The one pause is the one of the loss.
        verify(jobScheduleController).pauseJob();
    }
    
    @Test
    @Timeout(30)
    void assertStopRestorationWaitsForRunningOneAndDropsWaitingOne() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        Thread stopper = new Thread(regCenterConnectionStateListener::stopRestoration);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            stopper.start();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.TIMED_WAITING == stopper.getState());
            stopper.join(500L);
            assertTrue(stopper.isAlive());
        } finally {
            released.countDown();
            stopper.join(TimeUnit.SECONDS.toMillis(10L));
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
        assertFalse(stopper.isAlive());
        verify(instanceService, after(500L).times(1)).persistOnline();
    }
    
    @Test
    @Timeout(30)
    void assertStopRestorationOnInterruptedThreadStillWaitsAndKeepsTheInterrupt() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        AtomicBoolean interruptedAfterwards = new AtomicBoolean();
        Thread stopper = new Thread(() -> {
            // A shutdown interrupts the threads which are executing the job, and one of them may be the thread which shuts the job down.
            Thread.currentThread().interrupt();
            regCenterConnectionStateListener.stopRestoration();
            interruptedAfterwards.set(Thread.currentThread().isInterrupted());
        });
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            stopper.start();
            stopper.join(500L);
            assertTrue(stopper.isAlive());
        } finally {
            released.countDown();
            stopper.join(TimeUnit.SECONDS.toMillis(10L));
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
        assertFalse(stopper.isAlive());
        assertTrue(interruptedAfterwards.get());
    }
    
    @Test
    @Timeout(30)
    void assertStopRestorationStopsWaitingWhenItIsInterrupted() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        AtomicBoolean interruptedAfterwards = new AtomicBoolean();
        Thread stopper = new Thread(() -> {
            regCenterConnectionStateListener.stopRestoration();
            interruptedAfterwards.set(Thread.currentThread().isInterrupted());
        });
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            stopper.start();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.TIMED_WAITING == stopper.getState());
            stopper.interrupt();
            stopper.join(TimeUnit.SECONDS.toMillis(5L));
            assertFalse(stopper.isAlive());
            assertTrue(interruptedAfterwards.get());
        } finally {
            released.countDown();
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
    }
    
    @Test
    @Timeout(30)
    void assertStopRestorationGivesUpOnRestorationWhichDoesNotReturn() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        Thread stopper = new Thread(regCenterConnectionStateListener::stopRestoration);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            stopper.start();
            stopper.join(TimeUnit.SECONDS.toMillis(20L));
            // A call to the registry center may never return, and the shutdown is not held up by it for ever.
            assertFalse(stopper.isAlive());
            assertTrue(restorer.get().isAlive());
        } finally {
            released.countDown();
            if (null != restorer.get()) {
                restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
            }
        }
        // What the restoration which was not waited for has written is removed once the shutdown is finished.
        JobRegistry.getInstance().shutdown("test_job");
        regCenterConnectionStateListener.shutdownFinished();
        verify(instanceService, timeout(10000L)).removeInstance("127.0.0.1@-@0");
    }
    
    // The connection is available from a reconnection on, so a restoration which resumes the job late must look for a newer restoration which is still running too.
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertJobStaysPausedForNewerRestorationWhenOlderOneResumesItAfterALoss() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        CountDownLatch newerRestoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (first.getAndSet(false)) {
                restorer.set(Thread.currentThread());
            } else {
                newerRestoring.countDown();
                released.await();
            }
            return null;
        }).when(instanceService).persistOnline();
        AtomicBoolean paused = new AtomicBoolean();
        doAnswer(invocation -> {
            paused.set(true);
            return null;
        }).when(jobScheduleController).pauseJob();
        doAnswer(invocation -> {
            paused.set(false);
            return null;
        }).when(jobScheduleController).resumeJob();
        // The mock keeps the synchronized methods of the schedule controller, so this is the lock which its resumption takes.
        synchronized (jobScheduleController) {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> isWaitingForMonitor(restorer.get(), jobScheduleController));
            regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        }
        try {
            // The newer restoration runs once the older one, which has resumed the job by then, is done.
            assertTrue(newerRestoring.await(10L, TimeUnit.SECONDS));
            assertTrue(paused.get());
        } finally {
            released.countDown();
        }
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !regCenterConnectionStateListener.isRestoring());
        assertFalse(paused.get());
    }
    
    // A registry center which reports a loss on the thread of a restoration runs a newer one within it, which resumes the job while the older one is not ended.
    @Test
    void assertJobIsResumedWhenNewerRestorationRunsWithinOlderOne() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        AtomicBoolean paused = new AtomicBoolean();
        doAnswer(invocation -> {
            paused.set(true);
            return null;
        }).when(jobScheduleController).pauseJob();
        doAnswer(invocation -> {
            paused.set(false);
            return null;
        }).when(jobScheduleController).resumeJob();
        doAnswer(invocation -> {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            return null;
        }).doNothing().when(instanceService).persistOnline();
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(jobScheduleController).resumeJob();
        assertFalse(paused.get());
    }
    
    @Test
    @Timeout(30)
    void assertJobIsResumedAgainWhenNewerRestorationResumesItWhileItIsPausedForALoss() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        // The connection is lost while the restoration resumes the job, and a newer restoration finds it back while the job is paused for that.
        doAnswer(invocation -> {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
            return null;
        }).doNothing().when(jobScheduleController).resumeJob();
        doNothing().doAnswer(invocation -> {
            JobRegistry.getInstance().beginRegistryCenterRestoration("test_job").run();
            return null;
        }).when(jobScheduleController).pauseJob();
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        InOrder inOrder = inOrder(jobScheduleController);
        inOrder.verify(jobScheduleController).resumeJob();
        inOrder.verify(jobScheduleController, times(2)).pauseJob();
        inOrder.verify(jobScheduleController).resumeJob();
        assertTrue(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
    }
    
    @Test
    @Timeout(30)
    void assertRestorationWhichShutdownStoppedWaitingForRemovesItsInstanceNodeAfterShutdown() throws InterruptedException {
        CountDownLatch released = new CountDownLatch(1);
        Thread restorer = abandonRestoration(released);
        released.countDown();
        restorer.join(TimeUnit.SECONDS.toMillis(10L));
        // The shutdown may still be removing nodes, so nothing is removed before it is finished.
        verify(instanceService, after(300L).never()).removeInstance(anyString());
        JobRegistry.getInstance().shutdown("test_job");
        regCenterConnectionStateListener.shutdownFinished();
        verify(instanceService, timeout(10000L)).removeInstance("127.0.0.1@-@0");
        verify(serverService, never()).persistOnlineIfAbsent(anyBoolean());
        verify(jobScheduleController, never()).resumeJob();
    }
    
    @Test
    @Timeout(30)
    void assertSchedulerStartedWhileLateInstanceNodeIsRemovedRegistersAfterTheRemoval() throws InterruptedException {
        Thread newer = new Thread(() -> JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class)));
        CountDownLatch removed = new CountDownLatch(1);
        AtomicBoolean registeredDuringRemoval = new AtomicBoolean();
        doAnswer(invocation -> {
            newer.start();
            newer.join(500L);
            registeredDuringRemoval.set(!newer.isAlive());
            removed.countDown();
            return null;
        }).when(instanceService).removeInstance("127.0.0.1@-@0");
        CountDownLatch released = new CountDownLatch(1);
        final Thread restorer = abandonRestoration(released);
        JobRegistry.getInstance().shutdown("test_job");
        regCenterConnectionStateListener.shutdownFinished();
        released.countDown();
        restorer.join(TimeUnit.SECONDS.toMillis(10L));
        assertTrue(removed.await(10L, TimeUnit.SECONDS));
        // The newer scheduler writes its instance node once it has registered the job, so its node is not the one which is removed.
        assertFalse(registeredDuringRemoval.get());
        newer.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(newer.isAlive());
    }
    
    @Test
    @Timeout(30)
    void assertRestorationWhichShutdownStoppedWaitingForKeepsInstanceNodeOfNewerScheduler() throws InterruptedException {
        CountDownLatch released = new CountDownLatch(1);
        final Thread restorer = abandonRestoration(released);
        JobRegistry.getInstance().shutdown("test_job");
        regCenterConnectionStateListener.shutdownFinished();
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        released.countDown();
        restorer.join(TimeUnit.SECONDS.toMillis(10L));
        verify(instanceService, after(500L).never()).removeInstance(anyString());
    }
    
    // A shutdown which fails part way leaves the job registered, which is not a newer scheduler.
    @Test
    @Timeout(30)
    void assertRestorationWhichShutdownStoppedWaitingForRemovesItsInstanceNodeAfterFailedShutdown() throws InterruptedException {
        CountDownLatch released = new CountDownLatch(1);
        final Thread restorer = abandonRestoration(released);
        regCenterConnectionStateListener.shutdownFinished();
        released.countDown();
        restorer.join(TimeUnit.SECONDS.toMillis(10L));
        verify(instanceService, timeout(10000L)).removeInstance("127.0.0.1@-@0");
        verify(serverService, never()).persistOnlineIfAbsent(anyBoolean());
    }
    
    @Test
    @Timeout(30)
    void assertFailureToRemoveLateInstanceNodeIsNotThrownOutOfCleanupThread() throws InterruptedException {
        AtomicReference<Thread> cleaner = new AtomicReference<>();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        doAnswer(invocation -> {
            Thread.currentThread().setUncaughtExceptionHandler((thread, ex) -> thrown.set(ex));
            cleaner.set(Thread.currentThread());
            throw new IllegalStateException("registry center is unavailable");
        }).when(instanceService).removeInstance("127.0.0.1@-@0");
        CountDownLatch released = new CountDownLatch(1);
        final Thread restorer = abandonRestoration(released);
        JobRegistry.getInstance().shutdown("test_job");
        regCenterConnectionStateListener.shutdownFinished();
        released.countDown();
        restorer.join(TimeUnit.SECONDS.toMillis(10L));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> null != cleaner.get() && !cleaner.get().isAlive());
        assertNull(thrown.get());
    }
    
    // A scheduler of the job which is started after the shutdown writes running nodes with the same job instance ID, so the restoration must not remove any after that.
    @Test
    @Timeout(30)
    void assertRestorationWhichShutdownStoppedWaitingForKeepsRunningNodes() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        CountDownLatch clearing = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        when(shardingService.getLocalShardingItems()).thenAnswer(invocation -> {
            restorer.set(Thread.currentThread());
            clearing.countDown();
            released.await();
            return Arrays.asList(0, 1);
        });
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        assertTrue(clearing.await(10L, TimeUnit.SECONDS));
        Thread stopper = new Thread(regCenterConnectionStateListener::stopRestoration);
        stopper.start();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.TIMED_WAITING == stopper.getState());
        stopper.interrupt();
        stopper.join(TimeUnit.SECONDS.toMillis(10L));
        released.countDown();
        restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
        JobRegistry.getInstance().shutdown("test_job");
        regCenterConnectionStateListener.shutdownFinished();
        verify(executionService, never()).removeRunningNodesOwnedBy(any(), anyString());
        // A removal which is already under way when the shutdown stops waiting is stopped too.
        verify(executionService).stopRemovingRunningNodes();
    }
    
    // A restoration which blocks in its write of the instance node, and which a shutdown stops waiting for, at once as its thread is interrupted.
    private Thread abandonRestoration(final CountDownLatch released) throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        AtomicReference<Thread> result = new AtomicReference<>();
        blockFirstRestoration(restoring, released, result);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        assertTrue(restoring.await(10L, TimeUnit.SECONDS));
        Thread stopper = new Thread(() -> regCenterConnectionStateListener.stopRestoration());
        stopper.start();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.TIMED_WAITING == stopper.getState());
        stopper.interrupt();
        stopper.join(TimeUnit.SECONDS.toMillis(10L));
        return result.get();
    }
    
    @Test
    @Timeout(30)
    void assertRunsGoOnOnceDroppedRestorationsAreEnded() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            // The first one is overtaken by the loss, and so is the second one, which waits for its turn.
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        } finally {
            released.countDown();
        }
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !regCenterConnectionStateListener.isRestoring());
        assertFalse(isRunAwaitingReconnection());
    }
    
    @Test
    @Timeout(30)
    void assertRunsWaitUntilJobIsRestoredWhileConnectionIsAvailable() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        AtomicBoolean awaitingWhileResumed = new AtomicBoolean(true);
        doAnswer(invocation -> {
            awaitingWhileResumed.set(isRunAwaitingReconnection());
            return null;
        }).when(jobScheduleController).resumeJob();
        AtomicBoolean awaitingWhileCleared = new AtomicBoolean();
        when(shardingService.getLocalShardingItems()).thenAnswer(invocation -> {
            awaitingWhileCleared.set(isRunAwaitingReconnection());
            return Arrays.asList(0, 1);
        });
        regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            // Registered before the thread has run, so that a shutdown cannot miss it.
            assertTrue(regCenterConnectionStateListener.isRestoring());
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            // The graceful shutdown node is written and the dependencies are read as on an available connection, while a run waits for the running info.
            assertTrue(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
            assertTrue(isRunAwaitingReconnection());
        } finally {
            released.countDown();
        }
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !regCenterConnectionStateListener.isRestoring());
        assertTrue(awaitingWhileCleared.get());
        assertFalse(awaitingWhileResumed.get());
    }
    
    @Test
    @Timeout(30)
    void assertRunsGoOnWhenRestorationFails() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        doThrow(new IllegalStateException("The registry center is unavailable.")).when(instanceService).persistOnline();
        assertThrows(IllegalStateException.class, () -> regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED));
        assertFalse(isRunAwaitingReconnection());
        assertFalse(regCenterConnectionStateListener.isRestoring());
    }
    
    @Test
    void assertReconnectionWhileJobIsShutDownClearsRunningInfoWithoutWritingNodes() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(shardingService.getLocalShardingItems()).thenReturn(Arrays.asList(0, 1));
        regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
        regCenterConnectionStateListener.stopRestoration();
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(executionService).removeRunningNodesOwnedBy(Arrays.asList(0, 1), "127.0.0.1@-@0");
        verify(instanceService, never()).persistOnline();
        verify(jobScheduleController, never()).resumeJob();
        assertFalse(isRunAwaitingReconnection());
    }
    
    @Test
    @Timeout(30)
    void assertStopRestorationWaitsForRestorationOnReportingThread() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        Thread reporter = new Thread(() -> regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED));
        Thread stopper = new Thread(regCenterConnectionStateListener::stopRestoration);
        try {
            reporter.start();
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            stopper.start();
            stopper.join(500L);
            assertTrue(stopper.isAlive());
        } finally {
            released.countDown();
            stopper.join(TimeUnit.SECONDS.toMillis(5L));
        }
        assertFalse(stopper.isAlive());
        reporter.join(TimeUnit.SECONDS.toMillis(10L));
    }
    
    @Test
    @Timeout(8)
    void assertStopRestorationDoesNotWaitForRestorationOfItsOwnThread() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        doAnswer(invocation -> {
            regCenterConnectionStateListener.stopRestoration();
            return null;
        }).when(instanceService).persistOnline();
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(instanceService).persistOnline();
    }
    
    @Test
    @Timeout(30)
    void assertRestorationOnReportingThreadWhichShutdownStoppedWaitingForRemovesItsInstanceNode() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        Thread reporter = new Thread(() -> regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED));
        Thread stopper = new Thread(regCenterConnectionStateListener::stopRestoration);
        try {
            reporter.start();
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            stopper.start();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.TIMED_WAITING == stopper.getState());
            stopper.interrupt();
            stopper.join(TimeUnit.SECONDS.toMillis(5L));
            assertFalse(stopper.isAlive());
            JobRegistry.getInstance().shutdown("test_job");
            regCenterConnectionStateListener.shutdownFinished();
        } finally {
            released.countDown();
            reporter.join(TimeUnit.SECONDS.toMillis(10L));
        }
        verify(instanceService, timeout(10000L)).removeInstance("127.0.0.1@-@0");
    }
    
    // A run waits with the version of the session it began with, which none of these tests loses.
    private boolean isRunAwaitingReconnection() {
        long sessionVersion = JobRegistry.getInstance().findAvailableRegistryCenterSessionVersion("test_job").orElse(0L);
        return JobRegistry.getInstance().isAwaitingRegistryCenterReconnection("test_job", sessionVersion);
    }
    
    private boolean isWaitingForMonitor(final Thread thread, final Object monitor) {
        ThreadInfo threadInfo = null == thread ? null : ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId());
        return null != threadInfo && Thread.State.BLOCKED == threadInfo.getThreadState() && System.identityHashCode(monitor) == threadInfo.getLockInfo().getIdentityHashCode();
    }
    
    @Test
    void assertRestoreSchedulerWhichReplacesTheReportedOneWhileJobIsRestored() {
        JobScheduleController newer = mock(JobScheduleController.class);
        registerJobWithConfiguration();
        doAnswer(invocation -> replaceScheduler(newer)).when(instanceService).persistOnline();
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(newer).resumeJob();
        verify(jobScheduleController, never()).resumeJob();
    }
    
    @Test
    void assertResumeSchedulerWhichReplacesTheReportedOneWhileItIsResumed() {
        JobScheduleController newer = mock(JobScheduleController.class);
        registerJobWithConfiguration();
        doAnswer(invocation -> replaceScheduler(newer)).when(jobScheduleController).resumeJob();
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(newer).resumeJob();
    }
    
    @Test
    void assertDoNotResumeWhenJobIsShutDownWhileItIsResumed() {
        registerJobWithConfiguration();
        doAnswer(invocation -> {
            JobRegistry.getInstance().shutdown("test_job");
            return null;
        }).when(jobScheduleController).resumeJob();
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(jobScheduleController).resumeJob();
    }
    
    @Test
    void assertAlignWithConnectionState() {
        registerJobWithConfiguration();
        regCenterConnectionStateListener.alignWithConnectionState(jobScheduleController);
        verify(jobScheduleController).resumeJob();
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        regCenterConnectionStateListener.alignWithConnectionState(jobScheduleController);
        verify(jobScheduleController).pauseJob();
    }
    
    @Test
    void assertForgetConnectionLossesOfReplacedListener() {
        registerJobWithConfiguration();
        regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
        regCenterConnectionStateListener.replaceRegisteredListener(() -> {
        });
        regCenterConnectionStateListener.alignWithConnectionState(jobScheduleController);
        verify(jobScheduleController).resumeJob();
    }
    
    // The thread which holds the job lock must not take the lock of the schedule controller, which is taken before the job lock.
    @Test
    void assertPauseAndRestoreOnceJobLockIsReleased() {
        registerJobWithConfiguration();
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock("test_job")) {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.LOST);
            verify(jobScheduleController).interruptRunningItems();
            verify(jobScheduleController, never()).pauseJob();
        }
        verify(jobScheduleController).pauseJob();
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock("test_job")) {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            verify(instanceService, never()).persistOnline();
            verify(jobScheduleController, never()).resumeJob();
        }
        verify(instanceService).persistOnline();
        verify(jobScheduleController).resumeJob();
    }
    
    @Test
    void assertDoNotPauseJobWhichIsRestoredBeforeItCanBePaused() {
        registerJobWithConfiguration();
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock("test_job")) {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
            regCenterConnectionStateListener.replaceRegisteredListener(() -> {
            });
        }
        verify(jobScheduleController, never()).pauseJob();
    }
    
    @Test
    void assertAlignWithConnectionStateWhichChangesMeanwhile() {
        registerJobWithConfiguration();
        doAnswer(invocation -> {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
            return null;
        }).doNothing().when(jobScheduleController).resumeJob();
        regCenterConnectionStateListener.alignWithConnectionState(jobScheduleController);
        InOrder inOrder = inOrder(jobScheduleController);
        inOrder.verify(jobScheduleController).resumeJob();
        // Paused by the listener which reports the loss, and again by the alignment, which may have resumed the job after it.
        inOrder.verify(jobScheduleController, times(2)).pauseJob();
    }
    
    // The registered connection state listener of the job is the one of an older scheduler, while the shutdown is the one of the current scheduler.
    @Test
    @Timeout(30)
    void assertStopRestorationWaitsForRestorationOfAnotherListenerOfJob() throws InterruptedException {
        registerJobWithConfiguration();
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        RegistryCenterConnectionStateListener newerListener = new RegistryCenterConnectionStateListener(null, "test_job");
        Thread stopper = new Thread(newerListener::stopRestoration);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            assertTrue(newerListener.isRestoring());
            stopper.start();
            stopper.join(300L);
            assertTrue(stopper.isAlive());
        } finally {
            released.countDown();
        }
        stopper.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(stopper.isAlive());
    }
    
    @Test
    void assertRestoreSchedulerWhichIsRegisteredAfterRestorationsOfAnOlderOneAreStopped() {
        registerJobWithConfiguration();
        regCenterConnectionStateListener.stopRestoration();
        JobScheduleController newer = mock(JobScheduleController.class);
        replaceScheduler(newer);
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(instanceService).persistOnline();
        verify(newer).resumeJob();
    }
    
    @Test
    void assertRestoreSchedulerWhichIsRegisteredWhileAnOlderOneStopsItsRestoration() {
        registerJobWithConfiguration();
        regCenterConnectionStateListener.stopRestoration(mock(JobScheduleController.class));
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(instanceService).persistOnline();
        verify(jobScheduleController).resumeJob();
    }
    
    @Test
    @Timeout(30)
    void assertLaterRestorationOfSchedulerWhoseShutdownStoppedWaitingKeepsRunningNodes() throws InterruptedException {
        registerJobWithConfiguration();
        CountDownLatch restoring = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicReference<Thread> restorer = new AtomicReference<>();
        blockFirstRestoration(restoring, released, restorer);
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        Thread stopper = new Thread(regCenterConnectionStateListener::stopRestoration);
        try {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(restoring.await(10L, TimeUnit.SECONDS));
            stopper.start();
            // An interrupt which arrives before the shutdown waits is one of the shutdown itself, so it would not stop the waiting.
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.TIMED_WAITING == stopper.getState());
            stopper.interrupt();
            stopper.join(TimeUnit.SECONDS.toMillis(10L));
            // The shutdown has stopped waiting, and the connection is interrupted and re-established once more.
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        } finally {
            released.countDown();
        }
        restorer.get().join(TimeUnit.SECONDS.toMillis(10L));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !regCenterConnectionStateListener.isRestoring());
        verify(executionService).stopRemovingRunningNodes();
        verify(executionService, never()).removeRunningNodesOwnedBy(anyList(), any());
    }
    
    private void registerJobWithConfiguration() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        lenient().when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
    }
    
    private Object replaceScheduler(final JobScheduleController newer) {
        lenient().when(jobScheduleController.isSuperseded()).thenReturn(true);
        JobRegistry.getInstance().registerJob("test_job", newer);
        return null;
    }
    
    private void blockFirstRestoration(final CountDownLatch restoring, final CountDownLatch released, final AtomicReference<Thread> restorer) {
        // A restoration which a shutdown did not wait for stops before it loads the configuration.
        lenient().when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        AtomicBoolean first = new AtomicBoolean(true);
        // Like a call to a registry center which does not answer.
        doAnswer(invocation -> {
            if (first.getAndSet(false)) {
                restorer.set(Thread.currentThread());
                restoring.countDown();
                released.await();
            }
            return null;
        }).when(instanceService).persistOnline();
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsLost() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        regCenterConnectionStateListener.onStateChanged(null, State.LOST);
        verify(jobScheduleController).pauseJob();
        verify(jobScheduleController).interruptRunningItems();
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertRunningItemsAreNotInterruptedWhenConnectionIsOnlyInterrupted() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        regCenterConnectionStateListener.onStateChanged(null, State.UNAVAILABLE);
        verify(jobScheduleController).pauseJob();
        verify(jobScheduleController, never()).interruptRunningItems();
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsLostButIsShutdown() {
        regCenterConnectionStateListener.onStateChanged(null, State.UNAVAILABLE);
        verify(jobScheduleController, times(0)).pauseJob();
        verify(jobScheduleController, times(0)).interruptRunningItems();
        verify(jobScheduleController, times(0)).resumeJob();
        assertThat(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job"), is(OptionalLong.of(0L)));
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsReconnected() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@1"));
        when(shardingService.getLocalShardingItems()).thenReturn(Arrays.asList(0, 1));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        InOrder inOrder = inOrder(instanceService, serverService);
        inOrder.verify(instanceService).persistOnline();
        inOrder.verify(serverService).persistOnlineIfAbsent(true);
        verify(serverService, never()).isEnableServer(anyString());
        verify(executionService).removeRunningNodesOwnedBy(Arrays.asList(0, 1), "127.0.0.1@-@1");
        verify(executionService, never()).clearRunningInfo(anyList());
        verify(jobScheduleController).resumeJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsReconnectedAndJobIsDisabled() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).disabled(true).build());
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(serverService).persistOnlineIfAbsent(false);
        verify(jobScheduleController).resumeJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsReconnectedButJobConfigurationIsRemoved() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@1"));
        when(shardingService.getLocalShardingItems()).thenReturn(Arrays.asList(0, 1));
        when(configService.load(true)).thenThrow(new JobConfigurationException("JobConfiguration was not found."));
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(instanceService).persistOnline();
        verify(serverService, never()).persistOnlineIfAbsent(anyBoolean());
        verify(executionService).removeRunningNodesOwnedBy(Arrays.asList(0, 1), "127.0.0.1@-@1");
        verify(executionService, never()).clearRunningInfo(anyList());
        verify(jobScheduleController).resumeJob();
        assertThat(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job"), is(OptionalLong.of(1L)));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertResumeJobWhenClearingRunningInfoFails() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(shardingService.getLocalShardingItems()).thenReturn(Arrays.asList(0, 1));
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        doThrow(new IllegalStateException("The registry center is unavailable.")).when(executionService).removeRunningNodesOwnedBy(anyList(), anyString());
        assertThrows(IllegalStateException.class, () -> regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED));
        // The job is resumed all the same, or it would stay paused.
        verify(jobScheduleController).resumeJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertKeepRunningInfoWhenConnectionStateIsReconnectedWhileJobIsRunning() {
        lenient().when(shardingService.getLocalShardingItems()).thenReturn(Arrays.asList(0, 1));
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setJobRunning("test_job", true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(executionService, never()).clearRunningInfo(Arrays.asList(0, 1));
        verify(executionService, never()).removeRunningNodesOwnedBy(any(), anyString());
        verify(jobScheduleController).resumeJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsReconnectedAndJobIsShutdownMeanwhile() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        try {
            when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
            // The job is shut down while the instance node is written, so no job instance is left which could own running nodes.
            doAnswer(invocation -> {
                JobRegistry.getInstance().shutdown("test_job");
                return null;
            }).when(instanceService).persistOnline();
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            verify(instanceService).persistOnline();
            verify(shardingService, never()).getLocalShardingItems();
            verify(executionService, never()).removeRunningNodesOwnedBy(any(), anyString());
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsReconnectedButIsShutdown() {
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(jobScheduleController, times(0)).pauseJob();
        verify(jobScheduleController, times(0)).resumeJob();
    }
    
    @Test
    void assertConnectionStateIsIgnoredWhenJobIsShutdownAfterItWasChecked() {
        // The job is shut down between the check of the job and the read of its schedule controller, so the registry has no schedule controller for a job which it reports as running.
        JobRegistry jobRegistry = mock(JobRegistry.class);
        when(jobRegistry.isShutdown("test_job")).thenReturn(false);
        try (MockedStatic<JobRegistry> mocked = mockStatic(JobRegistry.class)) {
            mocked.when(JobRegistry::getInstance).thenReturn(jobRegistry);
            assertDoesNotThrow(() -> regCenterConnectionStateListener.onStateChanged(null, State.UNAVAILABLE));
            assertDoesNotThrow(() -> regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED));
        }
        verify(jobRegistry, never()).markRegistryCenterUnavailable(anyString());
        verify(jobRegistry, never()).beginRegistryCenterRestoration(anyString());
        verify(instanceService, never()).persistOnline();
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsOther() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        regCenterConnectionStateListener.onStateChanged(null, State.CONNECTED);
        verify(jobScheduleController, times(0)).pauseJob();
        verify(jobScheduleController, times(0)).resumeJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertSkipClearingRunningInfoWhenJobIsShutdownConcurrently() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        // The job is shut down after the listener has checked it, so its job instance is gone when the running nodes are cleared.
        doAnswer(invocation -> {
            JobRegistry.getInstance().shutdown("test_job");
            return null;
        }).when(instanceService).persistOnline();
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        verify(executionService, never()).removeRunningNodesOwnedBy(anyList(), any());
    }
    
    @Test
    void assertDeferredRestorationOfReplacedListenerDoesNotRun() {
        registerJobWithConfiguration();
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock("test_job")) {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            regCenterConnectionStateListener.replaceRegisteredListener(() -> {
            });
        }
        verify(instanceService, never()).persistOnline();
        verify(jobScheduleController, never()).resumeJob();
    }
    
    @Test
    void assertRestorationWhichIsInFlightWhileListenerCannotBeReplacedRunsLater() {
        registerJobWithConfiguration();
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "regCenter", regCenter);
        JobRegistry.JobLock jobLock = JobRegistry.getInstance().acquireJobLock("test_job");
        regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
        assertThrows(IllegalStateException.class, () -> regCenterConnectionStateListener.replaceRegisteredListener(() -> {
            // The deferred restoration runs while the replacement is pending.
            jobLock.close();
            throw new IllegalStateException("The listener cannot be added.");
        }));
        verify(instanceService, never()).persistOnline();
        regCenterConnectionStateListener.deliverMissedStates();
        verify(instanceService).persistOnline();
        verify(jobScheduleController).resumeJob();
    }
    
    // A newer state is reported while the ones which were kept are being delivered.
    @Test
    void assertStateReportedWhileKeptStatesAreDeliveredIsAppliedAfterThem() {
        registerJobWithConfiguration();
        assertThrows(IllegalStateException.class, () -> regCenterConnectionStateListener.replaceRegisteredListener(() -> {
            regCenterConnectionStateListener.onStateChanged(regCenter, State.UNAVAILABLE);
            regCenterConnectionStateListener.onStateChanged(regCenter, State.LOST);
            throw new IllegalStateException("The listener cannot be added.");
        }));
        AtomicBoolean reported = new AtomicBoolean();
        doAnswer(invocation -> {
            if (reported.compareAndSet(false, true)) {
                regCenterConnectionStateListener.onStateChanged(regCenter, State.RECONNECTED);
            }
            return null;
        }).when(jobScheduleController).pauseJob();
        regCenterConnectionStateListener.deliverMissedStates();
        assertTrue(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
    }
}
