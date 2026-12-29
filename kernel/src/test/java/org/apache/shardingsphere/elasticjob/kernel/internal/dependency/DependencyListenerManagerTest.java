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

package org.apache.shardingsphere.elasticjob.kernel.internal.dependency;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ListenerNotifierManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DependencyListenerManagerTest {
    
    private static final String JOB_NAME = "downstream_job";
    
    private static final String UPSTREAM_MARKER = "/upstream_job/dependency/downstreams/downstream_job";
    
    private static final String UPSTREAM_COMPLETED = "/upstream_job/dependency/completed/0";
    
    private final Map<String, String> registry = new ConcurrentHashMap<>();
    
    private CoordinatorRegistryCenter regCenter;
    
    private JobScheduleController controller;
    
    @BeforeEach
    void setUp() {
        regCenter = mock(CoordinatorRegistryCenter.class);
        when(regCenter.get(anyString())).thenAnswer(invocation -> registry.get(invocation.getArgument(0)));
        when(regCenter.getDirectly(anyString())).thenAnswer(invocation -> registry.get(invocation.getArgument(0)));
        when(regCenter.isExisted(anyString())).thenAnswer(invocation -> isExisted(invocation.getArgument(0)));
        when(regCenter.getChildrenKeys(anyString())).thenAnswer(invocation -> getChildrenKeys(invocation.getArgument(0)));
        when(regCenter.compareAndSet(anyString(), any(), anyString()))
                .thenAnswer(invocation -> compareAndSet(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));
        doAnswer(invocation -> {
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(regCenter).persist(anyString(), anyString());
        doAnswer(invocation -> {
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(regCenter).update(anyString(), anyString());
        doAnswer(invocation -> {
            String path = invocation.getArgument(0);
            registry.keySet().removeIf(each -> each.equals(path) || each.startsWith(path + "/"));
            return null;
        }).when(regCenter).remove(anyString());
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
    }
    
    private boolean isExisted(final String path) {
        return registry.keySet().stream().anyMatch(each -> each.equals(path) || each.startsWith(path + "/"));
    }
    
    private List<String> getChildrenKeys(final String path) {
        String prefix = "/".equals(path) ? "/" : path + "/";
        return registry.keySet().stream().filter(each -> each.startsWith(prefix)).map(each -> each.substring(prefix.length()).split("/")[0])
                .distinct().collect(Collectors.toList());
    }
    
    private synchronized boolean compareAndSet(final String key, final String expectedValue, final String value) {
        if (!Objects.equals(expectedValue, registry.get(key))) {
            return false;
        }
        registry.put(key, value);
        return true;
    }
    
    private void persistConfig(final JobConfiguration jobConfig) {
        registry.put(new JobNodePath(jobConfig.getJobName()).getConfigNodePath(), YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
    }
    
    // The job is registered as running, so that it is not shut down, with a mocked schedule controller.
    private void registerRunningJob() {
        controller = mock(JobScheduleController.class);
        JobRegistry.getInstance().registerJob(JOB_NAME, controller);
        JobRegistry.getInstance().addJobInstance(JOB_NAME, JobInstance.createLocalInstance());
    }
    
    // The upstream job is watched, so its listener is the one which the watch is given.
    private DataChangedEventListener getUpstreamListener() {
        ArgumentCaptor<DataChangedEventListener> captor = ArgumentCaptor.forClass(DataChangedEventListener.class);
        verify(regCenter).watch(eq("/upstream_job"), captor.capture(), any());
        return captor.getValue();
    }
    
    @Test
    void assertDownstreamJobIsRegisteredWithUpstreamJobWhenItIsSetUpAfterwards() {
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobs();
        // The upstream job is not set up yet, so the marker is not written, which would create its root node.
        assertFalse(registry.containsKey(UPSTREAM_MARKER));
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        // The next synchronization registers the downstream job with the upstream job which has been set up afterwards.
        downstream.synchronizeUpstreamJobs();
        assertNotNull(registry.get(UPSTREAM_MARKER));
    }
    
    @Test
    void assertUpstreamJobIsRegisteredWhenItsConfigurationIsWatched() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobs();
        DataChangedEventListener upstreamListener = getUpstreamListener();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        // The upstream job is set up after it is watched, so the downstream job is registered at once, without waiting for the periodic synchronization.
        upstreamListener.onChange(new DataChangedEvent(DataChangedEvent.Type.ADDED, new JobNodePath("upstream_job").getConfigNodePath(), "config"));
        assertNotNull(registry.get(UPSTREAM_MARKER));
    }
    
    @Test
    void assertUpstreamJobRegistersDownstreamJobAgainWhenItsMarkerIsRemoved() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobs();
        String marker = registry.get(UPSTREAM_MARKER);
        assertNotNull(marker);
        // The marker is removed while the downstream job still depends on the upstream job, so it is written again at once.
        registry.remove(UPSTREAM_MARKER);
        getUpstreamListener().onChange(new DataChangedEvent(DataChangedEvent.Type.DELETED, UPSTREAM_MARKER, null));
        assertNotNull(registry.get(UPSTREAM_MARKER));
    }
    
    @Test
    void assertShutdownJobIsNotRegisteredWithUpstreamJobAgain() {
        // The job is not registered, so it is shut down, while its listener stays on the upstream job, which cannot be unwatched.
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobs();
        DataChangedEventListener upstreamListener = getUpstreamListener();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        upstreamListener.onChange(new DataChangedEvent(DataChangedEvent.Type.ADDED, new JobNodePath("upstream_job").getConfigNodePath(), "config"));
        assertNull(registry.get(UPSTREAM_MARKER));
    }
    
    @Test
    void assertChangeOfConfigurationRegistersDownstreamJobWithUpstreamJobWhileJobIsRunning() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        new DependencyListenerManager(regCenter, JOB_NAME).new JobDataListener()
                .onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, new JobNodePath(JOB_NAME).getConfigNodePath(), "config"));
        assertNotNull(registry.get(UPSTREAM_MARKER));
    }
    
    @Test
    void assertRemovalOfConfigurationIsIgnored() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        new DependencyListenerManager(regCenter, JOB_NAME).new JobDataListener()
                .onChange(new DataChangedEvent(DataChangedEvent.Type.DELETED, new JobNodePath(JOB_NAME).getConfigNodePath(), null));
        assertNull(registry.get(UPSTREAM_MARKER));
    }
    
    @Test
    void assertChangeOfConfigurationIsIgnoredAfterJobIsShutdown() {
        // The job is not registered, so it is shut down, while the notification of a change of its configuration may still run.
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        new DependencyListenerManager(regCenter, JOB_NAME).new JobDataListener()
                .onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, new JobNodePath(JOB_NAME).getConfigNodePath(), "config"));
        assertNull(registry.get(UPSTREAM_MARKER));
        verify(regCenter, never()).watch(anyString(), any(), any());
    }
    
    @Test
    void assertUpstreamJobsAreKeptWhileConfigurationCannotBeRead() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobs();
        assertNotNull(registry.get(UPSTREAM_MARKER));
        // A registry center which is disconnected reads the configuration as missing. The upstream jobs are unknown then, so the registration is kept.
        String configPath = new JobNodePath(JOB_NAME).getConfigNodePath();
        String config = registry.remove(configPath);
        downstream.synchronizeUpstreamJobs();
        assertNotNull(registry.get(UPSTREAM_MARKER));
        registry.put(configPath, config);
        downstream.synchronizeUpstreamJobs();
        assertNotNull(registry.get(UPSTREAM_MARKER));
    }
    
    @Test
    void assertShutdownJobIsNotSynchronizedPeriodically() {
        // The job is not registered, so it is shut down, while its manager is not stopped.
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobsPeriodically();
        verify(regCenter, never()).watch(anyString(), any(DataChangedEventListener.class), any());
        assertNull(registry.get(UPSTREAM_MARKER));
    }
    
    @Test
    void assertNotRegisterWithNoLongerUpstreamJobAgain() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobs();
        final DataChangedEventListener upstreamListener = getUpstreamListener();
        assertNotNull(registry.get(UPSTREAM_MARKER));
        // The job no longer depends on the upstream job, so it is unregistered from it, while its listener stays on the upstream job, which cannot be unwatched.
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).build());
        downstream.synchronizeUpstreamJobs();
        assertNull(registry.get(UPSTREAM_MARKER));
        upstreamListener.onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, new JobNodePath("upstream_job").getConfigNodePath(), "config"));
        assertNull(registry.get(UPSTREAM_MARKER));
    }
    
    private ScheduledFuture<?> getUpstreamSynchronization(final DependencyListenerManager manager) throws ReflectiveOperationException {
        Field field = DependencyListenerManager.class.getDeclaredField("upstreamSynchronization");
        field.setAccessible(true);
        return (ScheduledFuture<?>) field.get(manager);
    }
    
    @Test
    void assertUpstreamSynchronizationIsScheduledWhileConfigurationCannotBeReadAtStart() throws ReflectiveOperationException {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        String configPath = new JobNodePath(JOB_NAME).getConfigNodePath();
        // A registry center which is disconnected reads the configuration as missing, so the upstream jobs are not known when the job starts.
        String config = registry.remove(configPath);
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(JOB_NAME);
        try {
            DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
            downstream.start();
            assertNotNull(getUpstreamSynchronization(downstream));
            registry.put(configPath, config);
            // The synchronization which is scheduled registers the job with the upstream job once the configuration can be read.
            downstream.synchronizeUpstreamJobs();
            assertNotNull(registry.get(UPSTREAM_MARKER));
        } finally {
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor(JOB_NAME);
        }
    }
    
    @Test
    void assertUpstreamSynchronizationIsCancelledWhenNoUpstreamJobIsLeft() throws ReflectiveOperationException {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(JOB_NAME);
        try {
            DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
            downstream.start();
            ScheduledFuture<?> synchronization = getUpstreamSynchronization(downstream);
            assertNotNull(synchronization);
            persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).build());
            downstream.synchronizeUpstreamJobs();
            assertNull(getUpstreamSynchronization(downstream));
            assertTrue(synchronization.isCancelled());
        } finally {
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor(JOB_NAME);
        }
    }
    
    @Test
    void assertUpstreamJobIsWatchedAgainAfterWatchFails() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        doThrow(new IllegalStateException("The registry center failed.")).doNothing().when(regCenter).watch(eq("/upstream_job"), any(DataChangedEventListener.class), any());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        // The failure is logged rather than thrown, and the next synchronization watches the upstream job again.
        downstream.synchronizeUpstreamJobs();
        downstream.synchronizeUpstreamJobs();
        verify(regCenter, times(2)).watch(eq("/upstream_job"), any(DataChangedEventListener.class), any());
    }
    
    @Test
    void assertReadyShardingItemsAreCheckedAgainOnPeriodicSynchronizationWhenCheckFails() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_MARKER, "generation");
        registry.put(UPSTREAM_COMPLETED, "1");
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        doThrow(new IllegalStateException("The registry center failed.")).when(regCenter).getDirectly(UPSTREAM_COMPLETED);
        // The check fails, so the job is not triggered by the setup, and the check is made again by the periodic synchronization.
        downstream.checkReadyShardingItems();
        verify(controller, never()).triggerJob();
        doAnswer(invocation -> registry.get(invocation.getArgument(0))).when(regCenter).getDirectly(UPSTREAM_COMPLETED);
        downstream.synchronizeUpstreamJobsPeriodically();
        verify(controller, times(1)).triggerJob();
    }
    
    @Test
    void assertTriggerTriggersJobWhenShardingItemIsReady() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_MARKER, "generation");
        new DependencyListenerManager(regCenter, JOB_NAME).new JobDataListener()
                .onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, "/downstream_job/dependency/trigger", "0"));
        verify(controller, never()).triggerJob();
        registry.put(UPSTREAM_COMPLETED, "1");
        new DependencyListenerManager(regCenter, JOB_NAME).new JobDataListener()
                .onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, "/downstream_job/dependency/trigger", "1"));
        verify(controller).triggerJob();
    }
    
    @Test
    void assertTriggerIsIgnoredWhenJobIsShutdownWhileReadyShardingItemsAreChecked() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_MARKER, "generation");
        registry.put(UPSTREAM_COMPLETED, "1");
        shutDownJobWhenCompletedRoundIsRead();
        DataChangedEvent event = new DataChangedEvent(DataChangedEvent.Type.UPDATED, "/downstream_job/dependency/trigger", "1");
        assertDoesNotThrow(() -> new DependencyListenerManager(regCenter, JOB_NAME).new JobDataListener().onChange(event));
        assertTrue(JobRegistry.getInstance().isShutdown(JOB_NAME));
        verify(controller, never()).triggerJob();
    }
    
    @Test
    void assertReadyShardingItemsAreNotCheckedAgainWhenJobIsShutdownWhileTheyAreChecked() throws ReflectiveOperationException {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_MARKER, "generation");
        registry.put(UPSTREAM_COMPLETED, "1");
        shutDownJobWhenCompletedRoundIsRead();
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.checkReadyShardingItems();
        assertTrue(JobRegistry.getInstance().isShutdown(JOB_NAME));
        verify(controller, never()).triggerJob();
        // Nothing failed, so the check is not recorded as pending, and the periodic synchronization has nothing to check again for the job which is shut down.
        assertFalse(isReadyShardingItemsPending(downstream));
    }
    
    // The job is shut down while the completed rounds of its upstream job are read, after it has been checked.
    private void shutDownJobWhenCompletedRoundIsRead() {
        doAnswer(invocation -> {
            JobRegistry.getInstance().shutdown(JOB_NAME);
            return registry.get(UPSTREAM_COMPLETED);
        }).when(regCenter).getDirectly(UPSTREAM_COMPLETED);
    }
    
    private boolean isReadyShardingItemsPending(final DependencyListenerManager manager) throws ReflectiveOperationException {
        Field field = DependencyListenerManager.class.getDeclaredField("readyShardingItemsPending");
        field.setAccessible(true);
        return (boolean) field.get(manager);
    }
    
    @Test
    void assertUpstreamSynchronizationIsCancelledWhenStopped() throws ReflectiveOperationException {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(JOB_NAME);
        try {
            DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
            downstream.start();
            ScheduledFuture<?> synchronization = getUpstreamSynchronization(downstream);
            assertNotNull(synchronization);
            downstream.stop();
            assertTrue(synchronization.isCancelled());
        } finally {
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor(JOB_NAME);
        }
    }
    
    @Test
    void assertStoppedManagerDoesNotRegisterJobWithUpstreamJob() {
        // Another scheduler of the job is registered, so the job is not shut down while the manager of the scheduler which it replaced is stopped.
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobs();
        DataChangedEventListener upstreamListener = getUpstreamListener();
        downstream.stop();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        // The watch of the upstream job cannot be removed, so the listener of the stopped manager stays, and it leaves the registration to the other scheduler.
        upstreamListener.onChange(new DataChangedEvent(DataChangedEvent.Type.ADDED, new JobNodePath("upstream_job").getConfigNodePath(), "config"));
        assertNull(registry.get(UPSTREAM_MARKER));
    }
    
    @Test
    void assertStoppedManagerDoesNotTriggerJobOnTriggerOfUpstreamJob() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_MARKER, "generation");
        registry.put(UPSTREAM_COMPLETED, "1");
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.stop();
        downstream.new JobDataListener().onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, "/downstream_job/dependency/trigger", "1"));
        verify(JobRegistry.getInstance().getJobScheduleController(JOB_NAME), never()).triggerJob();
    }
    
    @Test
    void assertStoppedManagerDoesNotSynchronizeUpstreamJobsOnChangedConfiguration() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.stop();
        String configPath = new JobNodePath(JOB_NAME).getConfigNodePath();
        downstream.new JobDataListener().onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, configPath, registry.get(configPath)));
        // The upstream job is not watched, as the manager of a scheduler which is replaced does not take part in the job any more.
        verify(regCenter, never()).watch(anyString(), any(DataChangedEventListener.class), any());
    }
    
    @Test
    void assertStoppedManagerDoesNotSynchronizeUpstreamJobsPeriodically() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.stop();
        // A synchronization which was running when the manager was stopped is not repeated.
        downstream.synchronizeUpstreamJobsPeriodically();
        verify(regCenter, never()).watch(anyString(), any(DataChangedEventListener.class), any());
    }
    
    @Test
    void assertReplayChangesTriggersJobWhenShardingItemIsReady() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_MARKER, "generation");
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobs();
        JobScheduleController controller = JobRegistry.getInstance().getJobScheduleController(JOB_NAME);
        downstream.replayChanges();
        verify(controller, never()).triggerJob();
        // The upstream job completes a round and writes the trigger while the listeners of the job are removed, so the listener is not notified of it.
        registry.put(UPSTREAM_COMPLETED, "1");
        downstream.replayChanges();
        verify(controller).triggerJob();
    }
    
    @Test
    void assertReplayChangesReadsNothingForJobWithoutUpstreamJobs() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobs();
        clearInvocations(regCenter);
        downstream.replayChanges();
        verifyNoInteractions(regCenter);
        verify(JobRegistry.getInstance().getJobScheduleController(JOB_NAME), never()).triggerJob();
    }
    
    // The upstream job has completed a round before the job is registered with it, so registering the job makes its sharding item ready.
    private DependencyListenerManager createDownstreamWithCompletedRoundOfUpstream() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_COMPLETED, "1");
        return new DependencyListenerManager(regCenter, JOB_NAME);
    }
    
    @Test
    void assertTriggerJobWithoutHoldingMonitorOfManager() {
        DependencyListenerManager downstream = createDownstreamWithCompletedRoundOfUpstream();
        JobScheduleController controller = JobRegistry.getInstance().getJobScheduleController(JOB_NAME);
        AtomicBoolean monitorHeld = new AtomicBoolean(true);
        doAnswer(invocation -> {
            monitorHeld.set(Thread.holdsLock(downstream));
            return null;
        }).when(controller).triggerJob();
        downstream.synchronizeUpstreamJobs();
        verify(controller).triggerJob();
        // The monitor is taken by stop() under the job lock, and the Quartz shutdown plugins take the job lock while they hold the lock of the controller, which
        // triggering the job takes, so a trigger which waits for the controller while it holds the monitor could deadlock with a shutdown.
        assertFalse(monitorHeld.get());
    }
    
    @Test
    void assertTriggerJobAfterJobLockIsReleasedWhenUpstreamJobsAreSynchronized() {
        DependencyListenerManager downstream = createDownstreamWithCompletedRoundOfUpstream();
        JobScheduleController controller = JobRegistry.getInstance().getJobScheduleController(JOB_NAME);
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(JOB_NAME);
        try {
            try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(JOB_NAME)) {
                // The listeners are started under the job lock, and the Quartz shutdown plugins take the job lock while they hold the lock of the controller.
                downstream.start();
                verify(controller, never()).triggerJob();
            }
            verify(controller).triggerJob();
        } finally {
            downstream.stop();
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor(JOB_NAME);
        }
    }
    
    @Test
    void assertTriggerJobAfterJobLockIsReleasedWhenReadyShardingItemsAreChecked() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_MARKER, "generation");
        registry.put(UPSTREAM_COMPLETED, "1");
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        JobScheduleController controller = JobRegistry.getInstance().getJobScheduleController(JOB_NAME);
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(JOB_NAME)) {
            // The scheduler checks the ready sharding items of its job under the job lock when it is created.
            downstream.checkReadyShardingItems();
            verify(controller, never()).triggerJob();
        }
        verify(controller).triggerJob();
    }
    
    @Test
    void assertNotTriggerJobWhenItIsShutDownBeforeJobLockIsReleased() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_MARKER, "generation");
        registry.put(UPSTREAM_COMPLETED, "1");
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        JobScheduleController controller = JobRegistry.getInstance().getJobScheduleController(JOB_NAME);
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(JOB_NAME)) {
            downstream.checkReadyShardingItems();
            JobRegistry.getInstance().shutdown(JOB_NAME);
        }
        verify(controller, never()).triggerJob();
    }
    
    @Test
    void assertNotTriggerJobWhenManagerIsStoppedBeforeJobLockIsReleased() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_MARKER, "generation");
        registry.put(UPSTREAM_COMPLETED, "1");
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        JobScheduleController controller = JobRegistry.getInstance().getJobScheduleController(JOB_NAME);
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(JOB_NAME)) {
            downstream.checkReadyShardingItems();
            // The scheduler which owns the manager is replaced while the check is deferred, and the scheduler which replaces it checks the sharding items itself.
            downstream.stop();
        }
        verify(controller, never()).triggerJob();
    }
    
    @Test
    void assertReplayChangesDoesNotTriggerJobWhenStopped() {
        registerRunningJob();
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder(JOB_NAME, 1).dependsOn("upstream_job").build());
        registry.put(UPSTREAM_MARKER, "generation");
        registry.put(UPSTREAM_COMPLETED, "1");
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, JOB_NAME);
        downstream.synchronizeUpstreamJobs();
        downstream.stop();
        downstream.replayChanges();
        verify(JobRegistry.getInstance().getJobScheduleController(JOB_NAME), never()).triggerJob();
    }
}
