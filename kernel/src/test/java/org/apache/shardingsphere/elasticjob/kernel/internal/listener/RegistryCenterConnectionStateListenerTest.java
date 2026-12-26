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
import org.junit.jupiter.api.AfterEach;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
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
        regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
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
        assertThrows(IllegalStateException.class, () -> regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED));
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
        regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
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
        try (MockedStatic<JobRegistry> mocked = mockStatic(JobRegistry.class)) {
            mocked.when(JobRegistry::getInstance).thenReturn(jobRegistry);
            assertDoesNotThrow(() -> regCenterConnectionStateListener.onStateChanged(null, State.UNAVAILABLE));
            assertDoesNotThrow(() -> regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED));
        }
        verify(jobRegistry, never()).markRegistryCenterUnavailable(anyString());
        verify(jobRegistry, never()).markRegistryCenterReconnected(anyString());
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
        regCenterConnectionStateListener.onStateChanged(null, State.RECONNECTED);
        verify(executionService, never()).removeRunningNodesOwnedBy(anyList(), any());
    }
}
