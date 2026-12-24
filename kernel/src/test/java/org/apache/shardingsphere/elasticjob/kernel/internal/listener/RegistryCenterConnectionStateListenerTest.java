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
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.OptionalLong;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
    private JobScheduleController jobScheduleController;
    
    private RegistryCenterConnectionStateListener regCenterConnectionStateListener;
    
    @BeforeEach
    void setUp() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        regCenterConnectionStateListener = new RegistryCenterConnectionStateListener(null, "test_job");
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "configService", configService);
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "serverService", serverService);
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "instanceService", instanceService);
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "shardingService", shardingService);
        ReflectionUtils.setFieldValue(regCenterConnectionStateListener, "executionService", executionService);
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsLost() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        regCenterConnectionStateListener.onStateChanged(null, State.UNAVAILABLE);
        verify(jobScheduleController).pauseJob();
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsLostButIsShutdown() {
        regCenterConnectionStateListener.onStateChanged(null, State.UNAVAILABLE);
        verify(jobScheduleController, times(0)).pauseJob();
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
        regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
        InOrder inOrder = inOrder(instanceService, serverService);
        inOrder.verify(instanceService).persistOnline();
        inOrder.verify(serverService).persistOnlineIfAbsent(true);
        verify(serverService, never()).isEnableServer(anyString());
        verify(executionService).removeRunningNodesOwnedBy(Arrays.asList(0, 1), "127.0.0.1@-@1");
        verify(jobScheduleController).resumeJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsReconnectedAndJobIsDisabled() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).disabled(true).build());
        regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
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
        regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
        verify(instanceService).persistOnline();
        verify(serverService, never()).persistOnlineIfAbsent(anyBoolean());
        verify(executionService).removeRunningNodesOwnedBy(Arrays.asList(0, 1), "127.0.0.1@-@1");
        verify(jobScheduleController).resumeJob();
        assertThat(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job"), is(OptionalLong.of(1L)));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertKeepRunningInfoWhenConnectionStateIsReconnectedWhileJobIsRunning() {
        lenient().when(shardingService.getLocalShardingItems()).thenReturn(Arrays.asList(0, 1));
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setJobRunning("test_job", true);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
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
            regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
            verify(instanceService).persistOnline();
            verify(shardingService, never()).getLocalShardingItems();
            verify(executionService, never()).removeRunningNodesOwnedBy(any(), anyString());
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    void assertConnectionLostListenerWhenConnectionStateIsReconnectedButIsShutdown() {
        regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
        verify(jobScheduleController, times(0)).pauseJob();
        verify(jobScheduleController, times(0)).resumeJob();
    }
    
    @Test
    void assertConnectionStateIsIgnoredWhenJobIsShutdownAfterItWasChecked() {
        // The job is shut down between the check of the job and the read of its schedule controller, so the registry has no schedule controller for a job which it reports as running.
        JobRegistry jobRegistry = mock(JobRegistry.class);
        when(jobRegistry.isShutdown("test_job")).thenReturn(false);
        // The job lock is not held, so the effects of the state are delivered at once.
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(jobRegistry).deliverWhenJobLockReleased(eq("test_job"), any(Runnable.class));
        try (MockedStatic<JobRegistry> mocked = mockStatic(JobRegistry.class)) {
            mocked.when(JobRegistry::getInstance).thenReturn(jobRegistry);
            assertDoesNotThrow(() -> regCenterConnectionStateListener.onStateChanged(null, State.UNAVAILABLE));
            assertDoesNotThrow(() -> regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED));
        }
        // The state is recorded at once, as it is the state of the connection, and no effect is delivered to a job which has no schedule controller any more.
        verify(jobRegistry).markRegistryCenterUnavailable("test_job");
        verify(jobRegistry).markRegistryCenterReconnected("test_job");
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
    void assertPersistInstanceAfterJobLockIsReleasedWhenConnectionStateIsReconnected() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        Thread thread;
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock("test_job")) {
            thread = new Thread(() -> regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED));
            thread.start();
            thread.join(5000L);
            // A rollback of a failed scheduler holds the job lock while it removes the instance. The callback does not wait for the lock, the state is recorded at
            // once, and the instance is persisted only after the lock is released.
            assertFalse(thread.isAlive());
            assertThat(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job"), is(OptionalLong.of(1L)));
            verify(instanceService, never()).persistOnline();
            verify(jobScheduleController, never()).resumeJob();
        }
        verify(instanceService).persistOnline();
        verify(jobScheduleController).resumeJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPauseJobAfterJobLockIsReleasedWhenConnectionStateIsLost() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        Thread thread;
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock("test_job")) {
            thread = new Thread(() -> regCenterConnectionStateListener.onStateChanged(null, State.UNAVAILABLE));
            thread.start();
            thread.join(5000L);
            assertFalse(thread.isAlive());
            // The connection state is recorded at once, but the job is paused only after the lock is released.
            assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
            verify(jobScheduleController, never()).pauseJob();
        }
        verify(jobScheduleController).pauseJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertNotPersistInstanceWhenJobIsShutDownWhileConnectionStateIsDeferred() throws InterruptedException {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock("test_job")) {
            Thread thread = new Thread(() -> regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED));
            thread.start();
            thread.join(5000L);
            assertFalse(thread.isAlive());
            // The job is shut down while the connection state is deferred, so the instance of the shut down job is not persisted when the lock is released.
            JobRegistry.getInstance().shutdown("test_job");
        }
        verify(instanceService, never()).persistOnline();
        verify(jobScheduleController, never()).resumeJob();
    }
    
    @Test
    void assertNotDeliverConnectionStateWhenScheduleControllerIsNotRegisteredYetWhileJobIsRegistered() {
        JobRegistry jobRegistry = mockJobRegistryWhichDeliversAtOnce();
        try (MockedStatic<JobRegistry> mockedJobRegistry = mockStatic(JobRegistry.class)) {
            mockedJobRegistry.when(JobRegistry::getInstance).thenReturn(jobRegistry);
            // The schedule controller is read before the scheduler of the job is registered, and the job is registered when it is checked, so there is nothing to deliver to.
            regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
        }
        verify(jobRegistry).markRegistryCenterReconnected("test_job");
        verify(jobRegistry).getJobScheduleController("test_job");
        verifyNoInteractions(instanceService, serverService, executionService, configService, shardingService);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertNotPersistInstanceWhenJobIsShutDownAfterConnectionStateIsDelivered() {
        JobRegistry jobRegistry = mockJobRegistryWhichDeliversAtOnce();
        // The job is not shut down when the connection state arrives and is delivered, and it is shut down when the instance is persisted under the job lock.
        when(jobRegistry.isShutdown("test_job")).thenReturn(false, false, true);
        when(jobRegistry.getJobScheduleController("test_job")).thenReturn(jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        try (MockedStatic<JobRegistry> mockedJobRegistry = mockStatic(JobRegistry.class)) {
            mockedJobRegistry.when(JobRegistry::getInstance).thenReturn(jobRegistry);
            regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
        }
        verify(instanceService, never()).persistOnline();
        verify(serverService).persistOnlineIfAbsent(true);
        verify(jobScheduleController).resumeJob();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    private JobRegistry mockJobRegistryWhichDeliversAtOnce() {
        JobRegistry result = mock(JobRegistry.class);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(result).deliverWhenJobLockReleased(eq("test_job"), any(Runnable.class));
        return result;
    }
}
