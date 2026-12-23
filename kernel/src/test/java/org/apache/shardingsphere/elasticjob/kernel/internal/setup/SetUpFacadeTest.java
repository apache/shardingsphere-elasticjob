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

package org.apache.shardingsphere.elasticjob.kernel.internal.setup;

import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.reconcile.ReconcileService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService.ServerStatusReplacement;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SetUpFacadeTest {
    
    @Mock
    private LeaderService leaderService;
    
    @Mock
    private ServerService serverService;
    
    @Mock
    private InstanceService instanceService;
    
    @Mock
    private ReconcileService reconcileService;
    
    @Mock
    private ListenerManager listenerManager;
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    private SetUpFacade setUpFacade;
    
    @BeforeEach
    void setUp() {
        JobRegistry.getInstance().shutdown("test_job");
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        setUpFacade = new SetUpFacade(regCenter, "test_job", Collections.emptyList());
        injectMocks(setUpFacade);
    }
    
    @AfterEach
    void tearDownJobRegistry() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    private SetUpFacade createSetUpFacade(final BooleanSupplier isCurrentScheduler) {
        SetUpFacade result = new SetUpFacade(regCenter, "test_job", Collections.emptyList(), isCurrentScheduler);
        injectMocks(result);
        return result;
    }
    
    private void injectMocks(final SetUpFacade target) {
        ReflectionUtils.setFieldValue(target, "leaderService", leaderService);
        ReflectionUtils.setFieldValue(target, "serverService", serverService);
        ReflectionUtils.setFieldValue(target, "instanceService", instanceService);
        ReflectionUtils.setFieldValue(target, "reconcileService", reconcileService);
        ReflectionUtils.setFieldValue(target, "listenerManager", listenerManager);
    }
    
    @Test
    void assertRegisterStartUpInfo() {
        setUpFacade.registerStartUpInfo(true);
        verify(listenerManager).startAllListeners();
        verify(leaderService).electLeader();
        verify(serverService).persistOnline(true);
    }
    
    @Test
    void assertRegisterStartUpInfoRestoreServerNodeAfterInstanceNode() {
        setUpFacade.registerStartUpInfo(false);
        InOrder inOrder = inOrder(serverService, instanceService);
        inOrder.verify(serverService).persistOnline(false);
        inOrder.verify(instanceService).persistOnline();
        inOrder.verify(serverService).persistOnlineIfAbsent(false);
        inOrder.verify(serverService).removeOfflineServers();
    }
    
    @Test
    void assertRegisterStartUpInfoStartsReconcileServiceWhenItIsNotRunning() {
        setUpFacade.registerStartUpInfo(true);
        verify(reconcileService).startAsync();
        verify(serverService).removeOfflineServers();
    }
    
    @Test
    void assertRegisterStartUpInfoKeepsReconcileServiceWhichIsRunning() {
        when(reconcileService.isRunning()).thenReturn(true);
        setUpFacade.registerStartUpInfo(true);
        verify(reconcileService, never()).startAsync();
        verify(serverService).removeOfflineServers();
    }
    
    @Test
    void assertRegisterStartUpInfoWritesNothingWhenSchedulerIsReplacedBeforeStartUpInfoIsWritten() {
        // The scheduler which replaced this one is registered, so it owns the listeners and the nodes of the job.
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        SetUpFacade replacedSetUpFacade = createSetUpFacade(() -> false);
        JobSystemException actual = assertThrows(JobSystemException.class, () -> replacedSetUpFacade.registerStartUpInfo(true));
        assertThat(actual.getMessage(), is("Job 'test_job' is not started by this scheduler, which is replaced by a newer one."));
        verify(listenerManager).startAllListeners();
        verifyNoInteractions(leaderService, serverService, instanceService, reconcileService);
        verify(regCenter, never()).removeDataListeners(anyString());
    }
    
    @Test
    void assertRegisterStartUpInfoRollsBackEachStepOnItsOwnWhenSchedulerIsReplacedAfterServerStatusIsWritten() {
        ServerStatusReplacement serverStatusReplacement = mock(ServerStatusReplacement.class);
        when(serverService.persistOnline(true)).thenReturn(serverStatusReplacement);
        doThrow(new RegException(new IllegalStateException("Registry center is unavailable."))).when(regCenter).removeDataListeners("/test_job");
        doThrow(new RegException(new IllegalStateException("Registry center is unavailable."))).when(serverService).restoreServerStatus(serverStatusReplacement);
        AtomicInteger checks = new AtomicInteger();
        // The scheduler is replaced after the leader is elected and the server status is written, and no scheduler of the job is registered anymore.
        SetUpFacade replacedSetUpFacade = createSetUpFacade(() -> checks.incrementAndGet() <= 2);
        JobSystemException actual = assertThrows(JobSystemException.class, () -> replacedSetUpFacade.registerStartUpInfo(true));
        // The failure which is reported is the one which stops the start up, not the ones of the rollback.
        assertThat(actual.getMessage(), is("Job 'test_job' is not started by this scheduler, which is replaced by a newer one."));
        verify(leaderService).electLeader();
        verify(regCenter).removeDataListeners("/test_job");
        verify(serverService).restoreServerStatus(serverStatusReplacement);
        verify(instanceService, never()).persistOnline();
    }
    
    @Test
    void assertRegisterStartUpInfoRollsBackEachStepOnItsOwnWhenRollbackStepsFailUnexpectedly() {
        ServerStatusReplacement serverStatusReplacement = mock(ServerStatusReplacement.class);
        when(serverService.persistOnline(true)).thenReturn(serverStatusReplacement);
        // A registry center may throw an exception which is not a RegException, and the rollback of a start which has failed must go on all the same.
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(regCenter).removeDataListeners("/test_job");
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(serverService).restoreServerStatus(serverStatusReplacement);
        AtomicInteger checks = new AtomicInteger();
        SetUpFacade replacedSetUpFacade = createSetUpFacade(() -> checks.incrementAndGet() <= 2);
        JobSystemException actual = assertThrows(JobSystemException.class, () -> replacedSetUpFacade.registerStartUpInfo(true));
        assertThat(actual.getMessage(), is("Job 'test_job' is not started by this scheduler, which is replaced by a newer one."));
        assertThat(actual.getSuppressed().length, is(0));
        verify(regCenter).removeDataListeners("/test_job");
        verify(serverService).restoreServerStatus(serverStatusReplacement);
    }
    
    @Test
    void assertRegisterStartUpInfoDoesNotStartReconcileServiceWhenSchedulerIsReplacedAfterNodesAreWritten() {
        AtomicInteger checks = new AtomicInteger();
        SetUpFacade replacedSetUpFacade = createSetUpFacade(() -> checks.incrementAndGet() <= 4);
        assertThrows(JobSystemException.class, () -> replacedSetUpFacade.registerStartUpInfo(false));
        InOrder inOrder = inOrder(leaderService, serverService, instanceService);
        inOrder.verify(leaderService).electLeader();
        inOrder.verify(serverService).persistOnline(false);
        inOrder.verify(instanceService).persistOnline();
        inOrder.verify(serverService).persistOnlineIfAbsent(false);
        verify(reconcileService, never()).startAsync();
        verify(serverService, never()).removeOfflineServers();
    }
    
    @Test
    void assertStartListenersReportsReplacedSchedulerWhenStaleListenersCannotBeRemoved() {
        AtomicInteger checks = new AtomicInteger();
        // The scheduler is replaced while its first listener is registered, so the listener is stale, and the scheduler which replaced it fails to start its listeners again.
        SetUpFacade replacedSetUpFacade = new SetUpFacade(regCenter, "test_job", Collections.emptyList(), () -> 1 == checks.incrementAndGet());
        JobScheduleController registeredJobScheduleController = mock(JobScheduleController.class);
        doThrow(new RegException(new IllegalStateException("Registry center is unavailable."))).when(registeredJobScheduleController).startListeners();
        JobRegistry.getInstance().registerJob("test_job", registeredJobScheduleController);
        JobSystemException actual = assertThrows(JobSystemException.class, replacedSetUpFacade::startListeners);
        assertThat(actual.getMessage(), is("The listeners of job are not started, as another scheduler of the job has replaced the one which starts them."));
        verify(registeredJobScheduleController).startListeners();
    }
    
    @Test
    void assertStartListenersRemovesDataListenersOfStaleListenersWhenConnectionStateListenerCannotBeRemoved() {
        AtomicInteger checks = new AtomicInteger();
        // The scheduler is replaced while its first listener is registered, and no scheduler of the job is registered anymore, so nothing is left of its listeners.
        SetUpFacade replacedSetUpFacade = new SetUpFacade(regCenter, "test_job", Collections.emptyList(), () -> 1 == checks.incrementAndGet());
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(regCenter).removeConnStateListener("/test_job");
        JobSystemException actual = assertThrows(JobSystemException.class, replacedSetUpFacade::startListeners);
        assertThat(actual.getMessage(), is("The listeners of job are not started, as another scheduler of the job has replaced the one which starts them."));
        verify(regCenter).removeConnStateListener("/test_job");
        verify(regCenter).removeDataListeners("/test_job");
    }
    
    @Test
    void assertReplayRegistryStateWhenRegistryCenterConnectionIsAvailable() {
        setUpFacade.replayRegistryState();
        verify(listenerManager).replayChanges();
        verify(listenerManager, never()).replayRegistryCenterReconnected(any());
        verify(regCenter, never()).isExisted(anyString());
    }
    
    @Test
    void assertReplayRegistryStateDeliversReconnectionWhenRegistryCenterIsReachable() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        when(regCenter.isExisted("/test_job")).thenReturn(true);
        setUpFacade.replayRegistryState();
        verify(listenerManager).replayRegistryCenterReconnected(regCenter);
        verify(listenerManager).replayChanges();
        verify(jobScheduleController, never()).pauseJob();
    }
    
    @Test
    void assertReplayRegistryStatePausesRestoredSchedulerWhenRegistryCenterIsNotReachable() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        when(regCenter.isExisted("/test_job")).thenReturn(false);
        setUpFacade.replayRegistryState();
        verify(jobScheduleController).pauseJob();
        verify(listenerManager, never()).replayRegistryCenterReconnected(any());
        verify(listenerManager).replayChanges();
    }
    
    @Test
    void assertReplayRegistryStatePausesRestoredSchedulerWhenRegistryCenterFails() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        when(regCenter.isExisted("/test_job")).thenThrow(new RegException(new IllegalStateException("Registry center is unavailable.")));
        setUpFacade.replayRegistryState();
        verify(jobScheduleController).pauseJob();
        verify(listenerManager, never()).replayRegistryCenterReconnected(any());
        verify(listenerManager).replayChanges();
    }
    
    @Test
    void assertReplayRegistryStateWithoutRestoredScheduler() {
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        when(regCenter.isExisted("/test_job")).thenReturn(false);
        assertDoesNotThrow(setUpFacade::replayRegistryState);
        verify(listenerManager).replayChanges();
        verify(listenerManager, never()).replayRegistryCenterReconnected(any());
    }
    
    @Test
    void assertRemoveInstanceAndLeaderWhenRegistryCenterFails() {
        doThrow(new RegException(new IllegalStateException("Registry center is unavailable."))).when(instanceService).removeInstance();
        // The failure of the scheduler which is reported is the one which stops it from starting, so this one is only logged.
        assertDoesNotThrow(setUpFacade::removeInstanceAndLeader);
        verify(instanceService).removeInstance();
    }
    
    @Test
    void assertRemoveInstanceAndLeaderWhenInstanceCannotBeRemovedUnexpectedly() {
        when(leaderService.isLeader()).thenReturn(true);
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(instanceService).removeInstance();
        assertDoesNotThrow(setUpFacade::removeInstanceAndLeader);
        verify(leaderService).removeLeader();
    }
    
    @Test
    void assertRemoveInstanceAndLeaderRemovesInstanceWhenLeaderCannotBeRemoved() {
        when(leaderService.isLeader()).thenReturn(true);
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(leaderService).removeLeader();
        assertDoesNotThrow(setUpFacade::removeInstanceAndLeader);
        // The instance which is left behind stays registered while the JVM is alive, and the others assign sharding items to it, so it is removed although the leader is not.
        verify(instanceService).removeInstance();
    }
    
    @Test
    void assertRemoveInstanceAndLeaderRemovesInstanceWhenLeaderCannotBeChecked() {
        doThrow(new RegException(new IllegalStateException("Registry center is unavailable."))).when(leaderService).isLeader();
        assertDoesNotThrow(setUpFacade::removeInstanceAndLeader);
        verify(leaderService, never()).removeLeader();
        verify(instanceService).removeInstance();
    }
    
    @Test
    void assertTearDown() {
        when(reconcileService.isRunning()).thenReturn(true);
        setUpFacade.tearDown();
        verify(reconcileService).stopAsync();
        verify(regCenter).removeDataListeners("/test_job");
        verify(regCenter).removeConnStateListener("/test_job");
        verify(listenerManager).stopDependencyListeners();
    }
    
    @Test
    void assertTearDownWithoutRemovingListenersStopsDependencyListeners() {
        setUpFacade.tearDown(false);
        // The listeners of the job belong to the scheduler which replaced this one, but the dependency listeners belong to this scheduler alone.
        verify(listenerManager).stopDependencyListeners();
        verify(regCenter, never()).removeDataListeners("/test_job");
        verify(regCenter, never()).removeConnStateListener("/test_job");
    }
    
    @Test
    void assertTearDownRemovesNoListenersWhenSchedulerIsReplaced() {
        when(reconcileService.isRunning()).thenReturn(true);
        createSetUpFacade(() -> false).tearDown(true);
        verify(listenerManager).stopDependencyListeners();
        verify(regCenter, never()).removeConnStateListener(anyString());
        verify(regCenter, never()).removeDataListeners(anyString());
        // The reconcile service belongs to the scheduler, so it is stopped whether or not the scheduler has been replaced.
        verify(reconcileService).stopAsync();
    }
    
    @Test
    void assertTearDownKeepsDataListenersWhenSchedulerIsReplacedWhileConnectionStateListenerIsRemoved() {
        JobRegistry.getInstance().markConnectionStateListenerRegistered("test_job");
        AtomicInteger checks = new AtomicInteger();
        // The registry center can call back into the application while the connection state listener is removed, and create a new scheduler of the job.
        createSetUpFacade(() -> 1 == checks.incrementAndGet()).tearDown(true);
        verify(regCenter).removeConnStateListener("/test_job");
        assertFalse(JobRegistry.getInstance().isConnectionStateListenerRegistered("test_job"));
        verify(regCenter, never()).removeDataListeners(anyString());
    }
}
