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

package org.apache.shardingsphere.elasticjob.kernel.internal.instance;

import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.RegistryCenterConnectionStateListener;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.SchedulerFacade;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.OptionalLong;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShutdownListenerManagerTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private JobScheduleController jobScheduleController;
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private InstanceService instanceService;
    
    @Mock
    private SchedulerFacade schedulerFacade;
    
    @Mock
    private ScheduledExecutorService confirmationScheduler;
    
    private ShutdownListenerManager shutdownListenerManager;
    
    @BeforeEach
    void setUp() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        shutdownListenerManager = new ShutdownListenerManager(null, "test_job");
        ReflectionUtils.setFieldValue(shutdownListenerManager, "instanceService", instanceService);
        ReflectionUtils.setFieldValue(shutdownListenerManager, "schedulerFacade", schedulerFacade);
        ReflectionUtils.setFieldValue(shutdownListenerManager, "confirmationScheduler", confirmationScheduler);
        ReflectionUtils.setSuperclassFieldValue(shutdownListenerManager, "jobNodeStorage", jobNodeStorage);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertStart() {
        shutdownListenerManager.start();
        verify(jobNodeStorage).addDataListener(ArgumentMatchers.any());
    }
    
    @Test
    void assertIsShutdownAlready() {
        removeLocalInstance();
        verifyNoInteractions(confirmationScheduler);
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertIsNotLocalInstancePath() {
        registerJob();
        shutdownListenerManager.new InstanceShutdownStatusJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.2@-@0", ""));
        verifyNoInteractions(confirmationScheduler);
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertUpdateLocalInstancePath() {
        registerJob();
        shutdownListenerManager.new InstanceShutdownStatusJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/instances/127.0.0.1@-@0", ""));
        verifyNoInteractions(confirmationScheduler);
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertRemoveLocalInstancePathForPausedJob() {
        registerJob();
        lenient().when(jobScheduleController.isPaused()).thenReturn(true);
        removeLocalInstance();
        getShutdownConfirmation().run();
        verify(schedulerFacade).shutdownInstance(jobScheduleController);
    }
    
    @Test
    void assertRemoveLocalInstancePathForPausedJobWhichIsNotRestoredYet() {
        registerJob();
        when(jobScheduleController.isPaused()).thenReturn(true);
        RegistryCenterConnectionStateListener connectionStateListener = new RegistryCenterConnectionStateListener(mock(CoordinatorRegistryCenter.class), "test_job");
        connectionStateListener.onStateChanged(null, State.UNAVAILABLE);
        // The connection is available again, while the restoration has ended without restoring the job, as it does when it fails.
        JobRegistry.getInstance().beginRegistryCenterRestoration("test_job").run();
        removeLocalInstance();
        verifyNoInteractions(confirmationScheduler);
    }
    
    @Test
    void assertRemoveLocalInstancePathWhenRegistryCenterUnavailable() {
        registerJob();
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        removeLocalInstance();
        verifyNoInteractions(confirmationScheduler);
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertRemoveLocalInstancePath() {
        registerJob();
        removeLocalInstance();
        verify(schedulerFacade, times(0)).shutdownInstance();
        getShutdownConfirmation().run();
        verify(schedulerFacade).shutdownInstance(jobScheduleController);
    }
    
    @Test
    void assertKeepLocalInstanceWhenAnotherSchedulerOfJobIsCurrent() {
        final JobScheduleController otherJobScheduleController = mock(JobScheduleController.class);
        AtomicReference<JobScheduleController> currentController = new AtomicReference<>(jobScheduleController);
        ReflectionUtils.setFieldValue(shutdownListenerManager, "currentController", (Supplier<JobScheduleController>) currentController::get);
        registerJob();
        removeLocalInstance();
        currentController.set(otherJobScheduleController);
        getShutdownConfirmation().run();
        verify(schedulerFacade, times(0)).shutdownInstance(ArgumentMatchers.any());
    }
    
    @Test
    void assertKeepLocalInstanceWhenOwnerOfManagerIsReleasedBeforeConfirmation() {
        AtomicReference<JobScheduleController> currentController = new AtomicReference<>(jobScheduleController);
        ReflectionUtils.setFieldValue(shutdownListenerManager, "currentController", (Supplier<JobScheduleController>) currentController::get);
        registerJob();
        removeLocalInstance();
        currentController.set(null);
        getShutdownConfirmation().run();
        // The removal of the instance is confirmed, but the scheduler which owns the manager is gone, so there is nothing to shut down.
        verify(instanceService).isLocalJobInstanceExisted();
        verify(schedulerFacade, never()).shutdownInstance(ArgumentMatchers.any());
    }
    
    @Test
    void assertNotConfirmRemovalOfLocalInstanceWhenManagerHasNoOwner() {
        ReflectionUtils.setFieldValue(shutdownListenerManager, "currentController", (Supplier<JobScheduleController>) () -> null);
        registerJob();
        removeLocalInstance();
        verifyNoInteractions(confirmationScheduler);
        verify(schedulerFacade, never()).shutdownInstance(ArgumentMatchers.any());
    }
    
    @Test
    void assertNotConfirmRemovalOfLocalInstanceWhenAnotherSchedulerOfJobIsCurrent() {
        JobScheduleController otherJobScheduleController = mock(JobScheduleController.class);
        ReflectionUtils.setFieldValue(shutdownListenerManager, "currentController", (Supplier<JobScheduleController>) () -> otherJobScheduleController);
        registerJob();
        removeLocalInstance();
        // The scheduler which owns the manager is not the one which is registered for the job, so it does not shut the job instance down.
        verifyNoInteractions(confirmationScheduler);
        verify(schedulerFacade, never()).shutdownInstance(ArgumentMatchers.any());
    }
    
    @Test
    void assertRemoveLocalInstancePathAfterRegistryCenterReconnected() {
        registerJob();
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        JobRegistry.getInstance().beginRegistryCenterRestoration("test_job").run();
        removeLocalInstance();
        getShutdownConfirmation().run();
        verify(schedulerFacade).shutdownInstance(ArgumentMatchers.any());
    }
    
    @Test
    void assertRemoveLocalInstancePathThenRegistryCenterUnavailable() {
        registerJob();
        removeLocalInstance();
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        getShutdownConfirmation().run();
        verify(instanceService, times(0)).isLocalJobInstanceExisted();
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertRemoveLocalInstancePathThenRegistryCenterReconnected() {
        registerJob();
        removeLocalInstance();
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        JobRegistry.getInstance().beginRegistryCenterRestoration("test_job").run();
        getShutdownConfirmation().run();
        verify(instanceService, times(0)).isLocalJobInstanceExisted();
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertRemoveLocalInstancePathThenRecreated() {
        registerJob();
        when(instanceService.isLocalJobInstanceExisted()).thenReturn(true);
        removeLocalInstance();
        getShutdownConfirmation().run();
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertRemoveLocalInstancePathThenRegistryCenterUnavailableWhileConfirming() {
        registerJob();
        when(instanceService.isLocalJobInstanceExisted()).thenAnswer(invocation -> {
            JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
            return false;
        });
        removeLocalInstance();
        getShutdownConfirmation().run();
        verify(instanceService).isLocalJobInstanceExisted();
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertRemoveLocalInstancePathThenJobShutdown() {
        registerJob();
        removeLocalInstance();
        JobRegistry.getInstance().shutdown("test_job");
        getShutdownConfirmation().run();
        verify(instanceService, times(0)).isLocalJobInstanceExisted();
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertRemoveLocalInstancePathWhenJobIsShutdownAfterItWasChecked() {
        // The job is shut down between the check of the job and the read of its schedule controller, so the registry has no schedule controller for a job which it reports as running.
        JobRegistry jobRegistry = mock(JobRegistry.class);
        when(jobRegistry.isShutdown("test_job")).thenReturn(false);
        when(jobRegistry.getJobInstance("test_job")).thenReturn(new JobInstance("127.0.0.1@-@0"));
        when(jobRegistry.findAvailableRegistryCenterConnectionVersion("test_job")).thenReturn(OptionalLong.of(1L));
        try (MockedStatic<JobRegistry> mocked = mockStatic(JobRegistry.class)) {
            mocked.when(JobRegistry::getInstance).thenReturn(jobRegistry);
            assertDoesNotThrow(this::removeLocalInstance);
        }
        verifyNoInteractions(confirmationScheduler);
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertRemoveLocalInstancePathWhenShutdownConfirmationRejected() {
        registerJob();
        when(confirmationScheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenThrow(RejectedExecutionException.class);
        assertDoesNotThrow(this::removeLocalInstance);
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    @Test
    void assertRemoveLocalInstancePathWhenShutdownConfirmationFailed() {
        registerJob();
        when(instanceService.isLocalJobInstanceExisted()).thenThrow(IllegalStateException.class);
        removeLocalInstance();
        Runnable shutdownConfirmation = getShutdownConfirmation();
        assertDoesNotThrow(shutdownConfirmation::run);
        verify(schedulerFacade, times(0)).shutdownInstance();
    }
    
    private void registerJob() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
    }
    
    private void removeLocalInstance() {
        shutdownListenerManager.new InstanceShutdownStatusJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@0", ""));
    }
    
    private Runnable getShutdownConfirmation() {
        ArgumentCaptor<Runnable> result = ArgumentCaptor.forClass(Runnable.class);
        verify(confirmationScheduler).schedule(result.capture(), eq(ShutdownListenerManager.SHUTDOWN_CONFIRMATION_DELAY_MILLISECONDS), eq(TimeUnit.MILLISECONDS));
        return result.getValue();
    }
}
