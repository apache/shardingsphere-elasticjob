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

import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.RescheduleListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.dependency.DependencyListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.ElectionListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.guarantee.GuaranteeListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.ShutdownListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.MonitorExecutionListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.kernel.internal.trigger.TriggerListenerManager;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ListenerManagerTest {
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private ElectionListenerManager electionListenerManager;
    
    @Mock
    private ShardingListenerManager shardingListenerManager;
    
    @Mock
    private FailoverListenerManager failoverListenerManager;
    
    @Mock
    private MonitorExecutionListenerManager monitorExecutionListenerManager;
    
    @Mock
    private ShutdownListenerManager shutdownListenerManager;
    
    @Mock
    private TriggerListenerManager triggerListenerManager;
    
    @Mock
    private DependencyListenerManager dependencyListenerManager;
    
    @Mock
    private RescheduleListenerManager rescheduleListenerManager;
    
    @Mock
    private GuaranteeListenerManager guaranteeListenerManager;
    
    @Mock
    private RegistryCenterConnectionStateListener regCenterConnectionStateListener;
    
    private final CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class);
    
    private final ListenerManager listenerManager = new ListenerManager(regCenter, "test_job", Collections.emptyList());
    
    @BeforeEach
    void setUp() {
        injectMocks(listenerManager);
    }
    
    private void injectMocks(final ListenerManager target) {
        ReflectionUtils.setFieldValue(target, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(target, "electionListenerManager", electionListenerManager);
        ReflectionUtils.setFieldValue(target, "shardingListenerManager", shardingListenerManager);
        ReflectionUtils.setFieldValue(target, "failoverListenerManager", failoverListenerManager);
        ReflectionUtils.setFieldValue(target, "monitorExecutionListenerManager", monitorExecutionListenerManager);
        ReflectionUtils.setFieldValue(target, "shutdownListenerManager", shutdownListenerManager);
        ReflectionUtils.setFieldValue(target, "triggerListenerManager", triggerListenerManager);
        ReflectionUtils.setFieldValue(target, "dependencyListenerManager", dependencyListenerManager);
        ReflectionUtils.setFieldValue(target, "rescheduleListenerManager", rescheduleListenerManager);
        ReflectionUtils.setFieldValue(target, "guaranteeListenerManager", guaranteeListenerManager);
        ReflectionUtils.setFieldValue(target, "regCenterConnectionStateListener", regCenterConnectionStateListener);
    }
    
    @Test
    void assertStartAllListeners() {
        listenerManager.startAllListeners();
        verify(electionListenerManager).start();
        verify(shardingListenerManager).start();
        verify(failoverListenerManager).start();
        verify(monitorExecutionListenerManager).start();
        verify(shutdownListenerManager).start();
        verify(dependencyListenerManager).start();
        verify(rescheduleListenerManager).start();
        verify(guaranteeListenerManager).start();
        verify(jobNodeStorage).addConnectionStateListener(regCenterConnectionStateListener);
    }
    
    @Test
    void assertNotStartListenersWhenSchedulerIsReplacedBeforeStart() {
        ListenerManager replacedListenerManager = new ListenerManager(null, "test_job", Collections.emptyList(), () -> false);
        injectMocks(replacedListenerManager);
        JobSystemException actual = assertThrows(JobSystemException.class, replacedListenerManager::startAllListeners);
        assertThat(actual.getMessage(), is("The listeners of job are not started, as another scheduler of the job has replaced the one which starts them."));
        verifyNoInteractions(electionListenerManager, shardingListenerManager, failoverListenerManager, monitorExecutionListenerManager, shutdownListenerManager, triggerListenerManager,
                dependencyListenerManager, rescheduleListenerManager, guaranteeListenerManager, jobNodeStorage);
    }
    
    @Test
    void assertStopStartingListenersWhenSchedulerIsReplacedWhileListenerIsStarted() {
        AtomicInteger checks = new AtomicInteger();
        // The scheduler is the current one when the first listener is about to start, and it is replaced while the listener starts.
        ListenerManager replacedListenerManager = new ListenerManager(null, "test_job", Collections.emptyList(), () -> 1 == checks.incrementAndGet());
        injectMocks(replacedListenerManager);
        assertThrows(JobSystemException.class, replacedListenerManager::startAllListeners);
        verify(electionListenerManager).start();
        verifyNoInteractions(shardingListenerManager, failoverListenerManager, monitorExecutionListenerManager, shutdownListenerManager, triggerListenerManager, dependencyListenerManager,
                rescheduleListenerManager, guaranteeListenerManager, jobNodeStorage);
    }
    
    @Test
    void assertHandleListenerRegisteredAfterSchedulerIsReplacedWhileListenerIsStarted() {
        AtomicInteger checks = new AtomicInteger();
        ListenerManager replacedListenerManager = new ListenerManager(null, "test_job", Collections.emptyList(), () -> 1 == checks.incrementAndGet());
        injectMocks(replacedListenerManager);
        Runnable staleListenerHandler = mock(Runnable.class);
        replacedListenerManager.setStaleListenerHandler(staleListenerHandler);
        assertThrows(JobSystemException.class, replacedListenerManager::startAllListeners);
        // The listener which was registered after the other scheduler took the listeners over is handled once it has been started.
        InOrder inOrder = inOrder(electionListenerManager, staleListenerHandler);
        inOrder.verify(electionListenerManager).start();
        inOrder.verify(staleListenerHandler).run();
        verifyNoInteractions(shardingListenerManager);
    }
    
    @Test
    void assertReplayChanges() {
        listenerManager.replayChanges();
        verify(electionListenerManager).replayChanges();
        verify(shardingListenerManager).replayChanges();
        verify(failoverListenerManager).replayChanges();
        verify(rescheduleListenerManager).replayChanges();
        verify(triggerListenerManager).replayChanges();
        verify(dependencyListenerManager).replayChanges();
        verify(monitorExecutionListenerManager).replayChanges();
        verify(shutdownListenerManager).replayChanges();
    }
    
    @Test
    void assertNotAddConnectionStateListenerWhenItIsRegisteredByAnotherScheduler() {
        JobRegistry.getInstance().markConnectionStateListenerRegistered("test_job", regCenter);
        listenerManager.startAllListeners();
        // The connection state listener of the job is registered once, so the scheduler which starts after another one does not register it again.
        verify(jobNodeStorage, never()).addConnectionStateListener(any());
    }
    
    @Test
    void assertMoveConnectionStateListenerWhenItCannotBeRemovedFromOtherRegistryCenter() {
        useRealConnectionStateListener();
        CoordinatorRegistryCenter otherRegCenter = mock(CoordinatorRegistryCenter.class);
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(otherRegCenter).removeConnStateListener("/test_job");
        JobRegistry.getInstance().markConnectionStateListenerRegistered("test_job", otherRegCenter);
        listenerManager.moveConnectionStateListener();
        assertThat(JobRegistry.getInstance().getConnectionStateListenerRegistryCenter("test_job"), is(regCenter));
    }
    
    @Test
    void assertMoveConnectionStateListenerWhenItIsNotRegisteredElsewhere() {
        listenerManager.moveConnectionStateListener();
        JobRegistry.getInstance().markConnectionStateListenerRegistered("test_job", regCenter);
        listenerManager.moveConnectionStateListener();
        verify(jobNodeStorage, never()).addConnectionStateListener(any());
    }
    
    @Test
    void assertMoveConnectionStateListenerKeepsDisconnectionWhichIsReportedOnceItIsAdded() {
        useRealConnectionStateListener();
        JobRegistry.getInstance().markConnectionStateListenerRegistered("test_job", mock(CoordinatorRegistryCenter.class));
        doAnswer(invocation -> {
            JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
            return null;
        }).when(jobNodeStorage).addConnectionStateListener(any());
        listenerManager.moveConnectionStateListener();
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
    }
    
    @Test
    void assertKeepConnectionStateAndListenerWhenConnectionStateListenerCannotBeMoved() {
        useRealConnectionStateListener();
        CoordinatorRegistryCenter otherRegCenter = mock(CoordinatorRegistryCenter.class);
        JobRegistry.getInstance().markConnectionStateListenerRegistered("test_job", otherRegCenter);
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        doThrow(new IllegalStateException("The listener cannot be added.")).when(jobNodeStorage).addConnectionStateListener(any());
        assertThrows(IllegalStateException.class, () -> listenerManager.moveConnectionStateListener());
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
        verify(otherRegCenter, never()).removeConnStateListener("/test_job");
        assertThat(JobRegistry.getInstance().getConnectionStateListenerRegistryCenter("test_job"), is(otherRegCenter));
    }
    
    @Test
    void assertMoveConnectionStateListenerToRegistryCenterOfScheduler() {
        final RegistryCenterConnectionStateListener connectionStateListener = useRealConnectionStateListener();
        CoordinatorRegistryCenter otherRegCenter = mock(CoordinatorRegistryCenter.class);
        JobRegistry.getInstance().markConnectionStateListenerRegistered("test_job", otherRegCenter);
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        listenerManager.startAllListeners();
        // The listener stays where it is until the scheduler has started.
        verify(otherRegCenter, never()).removeConnStateListener("/test_job");
        verify(jobNodeStorage, never()).addConnectionStateListener(any());
        listenerManager.moveConnectionStateListener();
        verify(otherRegCenter).removeConnStateListener("/test_job");
        verify(otherRegCenter).removeDataListeners("/test_job");
        verify(jobNodeStorage).addConnectionStateListener(connectionStateListener);
        assertThat(JobRegistry.getInstance().getConnectionStateListenerRegistryCenter("test_job"), is(regCenter));
        // The connection state which the other registry center reported does not apply to this one.
        assertTrue(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job").isPresent());
    }
    
    @Test
    void assertStopRestorationStopsSchedulerOfManager() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        ListenerManager target = new ListenerManager(regCenter, "test_job", Collections.emptyList(), () -> true, () -> jobScheduleController);
        injectMocks(target);
        target.stopRestoration();
        verify(regCenterConnectionStateListener).stopRestoration(jobScheduleController);
    }
    
    @Test
    void assertAlignWithConnectionState() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        listenerManager.alignWithConnectionState(jobScheduleController);
        verify(regCenterConnectionStateListener).alignWithConnectionState(jobScheduleController);
    }
    
    @Test
    void assertKeepConnectionStateListenerWhenTakingOverListeners() {
        listenerManager.takeOverListeners();
        verify(jobNodeStorage).removeDataListeners();
        verify(jobNodeStorage, never()).removeConnStateListener();
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().unmarkConnectionStateListenerRegistered("test_job");
    }
    
    @Test
    void assertIsRestoring() {
        when(regCenterConnectionStateListener.isRestoring()).thenReturn(true);
        assertTrue(listenerManager.isRestoring());
    }
    
    private RegistryCenterConnectionStateListener useRealConnectionStateListener() {
        RegistryCenterConnectionStateListener result = new RegistryCenterConnectionStateListener(regCenter, "test_job");
        ReflectionUtils.setFieldValue(listenerManager, "regCenterConnectionStateListener", result);
        return result;
    }
}
