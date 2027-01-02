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

package org.apache.shardingsphere.elasticjob.kernel.internal.schedule;

import java.util.Collection;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.dependency.DependencyListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.guarantee.GuaranteeService;
import org.apache.shardingsphere.elasticjob.kernel.internal.setup.SetUpFacade;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.TestDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.JobExecutionContext;
import org.quartz.ListenerManager;
import org.quartz.Scheduler;
import org.quartz.SchedulerContext;
import org.quartz.SchedulerException;
import org.quartz.SchedulerListener;
import org.quartz.impl.SchedulerRepository;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.listeners.JobListenerSupport;
import org.quartz.simpl.SimpleThreadPool;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobSchedulerTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private FooJob fooJob;
    
    @Test
    void assertNewInstanceWithInvalidPropertiesOfFirstJobErrorHandlerType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 1).jobErrorHandlerType("FOO,BAR").build();
        jobConfig.getProps().setProperty("bar.required", "bar");
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> new JobScheduler(regCenter, fooJob, jobConfig));
        assertThat(actual.getMessage(), is("The property `foo.required` is required."));
    }
    
    @Test
    void assertNewInstanceWithInvalidPropertiesOfLaterJobErrorHandlerType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 1).jobErrorHandlerType("FOO,BAR").build();
        jobConfig.getProps().setProperty("foo.required", "foo");
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> new JobScheduler(regCenter, fooJob, jobConfig));
        assertThat(actual.getMessage(), is("The property `bar.required` is required."));
    }
    
    @Test
    void assertNewInstanceWithDuplicatedJobErrorHandlerTypes() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 1).jobErrorHandlerType("FOO,foo").build();
        assertThrows(IllegalArgumentException.class, () -> new JobScheduler(regCenter, fooJob, jobConfig));
    }
    
    @Test
    void assertNewSchedulerCreatedWhileOldOneShutsDownKeepsRunning() throws SchedulerException {
        stubJobConfiguration("repro_job");
        AtomicReference<JobScheduler> newScheduler = new AtomicReference<>();
        AtomicBoolean oldSchedulerConstructed = new AtomicBoolean();
        AtomicBoolean creatingNewScheduler = new AtomicBoolean();
        // While the old scheduler tears down, a new scheduler of the same job is created.
        // The configuration is stored before the old scheduler starts its reconcile thread, which calls the registry center concurrently.
        doAnswer(invocation -> {
            if (oldSchedulerConstructed.get() && creatingNewScheduler.compareAndSet(false, true)) {
                try {
                    newScheduler.set(new JobScheduler(regCenter, fooJob, createJobConfiguration("repro_job")));
                } finally {
                    creatingNewScheduler.set(false);
                }
            }
            return null;
        }).when(regCenter).removeDataListeners("/repro_job");
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("repro_job"));
        oldSchedulerConstructed.set(true);
        try {
            oldScheduler.shutdown();
            assertTrue(hasRunningQuartzScheduler("repro_job"), "The new scheduler of repro_job was shut down.");
            assertThat(JobRegistry.getInstance().getJobScheduleController("repro_job"), is(newScheduler.get().getJobScheduleController()));
            assertNotNull(JobRegistry.getInstance().getJobInstance("repro_job"));
        } finally {
            if (null != newScheduler.get()) {
                newScheduler.get().shutdown();
            }
        }
    }
    
    @Test
    void assertNewInstanceRegistersLabelOfJobConfiguration() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("label_job", 1).label("gray").build();
        lenient().when(regCenter.get("/label_job/config")).thenReturn(YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
        // The server status is written by compare-and-set, which succeeds unless a test stubs a conflict.
        lenient().when(regCenter.compareAndSet(anyString(), any(), any())).thenReturn(true);
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, jobConfig);
        try {
            assertThat(JobRegistry.getInstance().getCurrentLabel("label_job"), is("gray"));
        } finally {
            jobScheduler.shutdown();
        }
        assertThat(JobRegistry.getInstance().getCurrentLabel("label_job"), is(""));
    }
    
    @Test
    void assertNewInstanceRegistersLabelOfJobConfigurationInRegistryCenter() {
        stubStoredJobConfiguration(JobConfiguration.newBuilder("stored_label_job", 1).label("gray").build());
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, JobConfiguration.newBuilder("stored_label_job", 1).label("blue").build());
        try {
            assertThat(JobRegistry.getInstance().getCurrentLabel("stored_label_job"), is("gray"));
        } finally {
            jobScheduler.shutdown();
        }
    }
    
    // A restoration which the shutdown stopped waiting for waits for this before it removes what it has written late.
    @Test
    void assertShutdownTellsThatItIsFinished() {
        stubJobConfiguration("finished_job");
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("finished_job"));
        SetUpFacade setUpFacade = spy((SetUpFacade) ReflectionUtils.getFieldValue(jobScheduler, "setUpFacade"));
        ReflectionUtils.setFieldValue(jobScheduler, "setUpFacade", setUpFacade);
        jobScheduler.shutdown();
        InOrder inOrder = inOrder(setUpFacade);
        inOrder.verify(setUpFacade).stopRestoration();
        inOrder.verify(setUpFacade).tearDown(true);
        inOrder.verify(setUpFacade).shutdownFinished();
    }
    
    // Since JDK 19 a thread group is removed by the garbage collector.
    @Test
    @EnabledForJreRange(max = JRE.JAVA_18)
    void assertShutdownRemovesThreadGroupOfQuartzScheduler() {
        stubJobConfiguration("thread_group_job");
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("thread_group_job"));
        assertTrue(hasThreadGroupOfQuartzScheduler("thread_group_job"));
        jobScheduler.shutdown();
        Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> !hasThreadGroupOfQuartzScheduler("thread_group_job"));
    }
    
    @Test
    void assertShutdownClosesTracingListeners() {
        stubJobConfiguration("closed_tracing_job");
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("closed_tracing_job"));
        JobFacade jobFacade = spy((JobFacade) ReflectionUtils.getFieldValue(jobScheduler, "jobFacade"));
        ReflectionUtils.setFieldValue(jobScheduler, "jobFacade", jobFacade);
        jobScheduler.shutdown();
        verify(jobFacade).closeTracing();
    }
    
    // A restoration which the shutdown did not wait for may still write the nodes of the instance, so they are not removed before it has ended.
    @Test
    void assertRemoveWaitsForRestorationBeforeItRemovesTheJobData() {
        stubJobConfiguration("removed_job");
        lenient().when(regCenter.isExisted("/")).thenReturn(true);
        lenient().when(regCenter.isExisted("/removed_job/systemTime/current")).thenReturn(true);
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("removed_job"));
        SetUpFacade setUpFacade = spy((SetUpFacade) ReflectionUtils.getFieldValue(jobScheduler, "setUpFacade"));
        ReflectionUtils.setFieldValue(jobScheduler, "setUpFacade", setUpFacade);
        doReturn(true).doReturn(true).doReturn(false).when(setUpFacade).isRestoring();
        jobScheduler.remove();
        InOrder inOrder = inOrder(setUpFacade, regCenter);
        inOrder.verify(setUpFacade, times(3)).isRestoring();
        inOrder.verify(regCenter).remove("/removed_job");
    }
    
    // remove() does not wait longer than the job is configured to, or it would not return while the registry center hangs.
    @Test
    @Timeout(30)
    void assertRemoveStopsWaitingForRestorationAfterMaxWait() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("abandoned_job", 1).jobListenerTypes("DISTRIBUTE").maxWaitMillis(100L).build();
        stubStoredJobConfiguration(jobConfig);
        lenient().when(regCenter.isExisted("/")).thenReturn(true);
        lenient().when(regCenter.isExisted("/abandoned_job/systemTime/current")).thenReturn(true);
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, jobConfig);
        SetUpFacade setUpFacade = spy((SetUpFacade) ReflectionUtils.getFieldValue(jobScheduler, "setUpFacade"));
        ReflectionUtils.setFieldValue(jobScheduler, "setUpFacade", setUpFacade);
        doReturn(true).when(setUpFacade).isRestoring();
        jobScheduler.remove();
        inOrder(regCenter).verify(regCenter).remove("/abandoned_job");
    }
    
    @Test
    void assertKeepListenersBoundByNewSchedulerWhenOldSchedulerIsShutDown() {
        stubJobConfiguration("shutdown_job");
        stubJobConfiguration("other_shutdown_job");
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        AtomicBoolean boundByNewScheduler = new AtomicBoolean();
        // The old scheduler releases the listener when its Quartz scheduler shuts down. Then it removes the job from the job registry, which evicts the cache
        // of the registry center. In that call, a new scheduler of the same job binds the listener as its constructor does, and the old scheduler releases
        // the listener once more afterwards.
        // The stub is set up before the old scheduler is created, as the scheduler calls the registry center from its own threads, and a stub set up while
        // another thread calls the mock can be lost, so the eviction would not bind the listener.
        doAnswer(invocation -> {
            if (boundByNewScheduler.compareAndSet(false, true)) {
                DistributeOnceListenerBinder.bind("shutdown_job", Collections.<ElasticJobListener>singletonList(listener), new GuaranteeService(regCenter, "shutdown_job"));
            }
            return null;
        }).when(regCenter).evictCacheData("/shutdown_job");
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("shutdown_job"), Collections.singletonList(listener));
        try {
            oldScheduler.shutdown();
            JobConfigurationException actual = assertThrows(JobConfigurationException.class,
                    () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("other_shutdown_job"), Collections.singletonList(listener)));
            assertThat(actual.getMessage().contains("is bound to job `shutdown_job`"), is(true));
        } finally {
            DistributeOnceListenerBinder.release("shutdown_job", Collections.singletonList(listener));
        }
    }
    
    @Test
    void assertNotReleaseListenersAgainWhenShuttingDownSchedulerOfFailedConstruction() throws SchedulerException {
        stubJobConfiguration("leak_job");
        stubJobConfiguration("other_leak_job");
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        // The construction fails after its Quartz scheduler is created and registered, when it adds the cache data of the job.
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(regCenter).addCacheData("/leak_job");
        assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("leak_job"), Collections.singletonList(listener)));
        // The construction shuts down the Quartz scheduler it has created, so none of them stays registered.
        assertTrue(quartzSchedulersOf("leak_job").isEmpty(), "The Quartz scheduler of the failed construction stays registered.");
        // A new scheduler of the same job binds the listener after the failed construction released it.
        DistributeOnceListenerBinder.bind("leak_job", Collections.<ElasticJobListener>singletonList(listener), new GuaranteeService(regCenter, "leak_job"));
        try {
            JobConfigurationException actual = assertThrows(JobConfigurationException.class,
                    () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("other_leak_job"), Collections.singletonList(listener)));
            assertThat(actual.getMessage().contains("is bound to job `leak_job`"), is(true));
        } finally {
            DistributeOnceListenerBinder.release("leak_job", Collections.singletonList(listener));
        }
    }
    
    @Test
    void assertRestoreOldSchedulerWhenNewSchedulerFailsToStart() throws SchedulerException {
        stubJobConfiguration("restore_job");
        AtomicBoolean unavailable = new AtomicBoolean();
        // The new scheduler fails after it is registered in the job registry, when it adds the cache data of the job. The stub is set up before the old scheduler
        // starts its reconcile thread, which calls the registry center concurrently.
        doAnswer(invocation -> {
            if (unavailable.get()) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).addCacheData("/restore_job");
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("restore_job"));
        unavailable.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("restore_job")));
            // The scheduler which failed is not registered, so the old one is the current scheduler of the job again, and its Quartz scheduler keeps running.
            assertThat(JobRegistry.getInstance().getJobScheduleController("restore_job"), is(oldScheduler.getJobScheduleController()));
            assertFalse(oldScheduler.getJobScheduleController().isSuperseded());
            assertThat(quartzSchedulersOf("restore_job").size(), is(1));
            assertTrue(hasRunningQuartzScheduler("restore_job"));
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertRestoreLabelOfOldSchedulerWhenNewSchedulerFailsToStart() {
        JobConfiguration grayJobConfig = JobConfiguration.newBuilder("restore_label_job", 1).label("gray").build();
        stubStoredJobConfiguration(grayJobConfig);
        AtomicBoolean failNextWatch = new AtomicBoolean();
        // The new scheduler fails when it starts its first listener, which is after it has registered the label of its job configuration. The stub is set up before
        // the old scheduler is created, as the scheduler calls the registry center from its own threads.
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, grayJobConfig);
        failNextWatch.set(true);
        try {
            JobConfiguration blueJobConfig = JobConfiguration.newBuilder("restore_label_job", 1).label("blue").overwrite(true).build();
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, blueJobConfig));
            // The label of the scheduler which failed is not kept, so the old scheduler, which is the current one of the job again, still has its own label.
            assertThat(JobRegistry.getInstance().getJobScheduleController("restore_label_job"), is(oldScheduler.getJobScheduleController()));
            assertThat(JobRegistry.getInstance().getCurrentLabel("restore_label_job"), is("gray"));
        } finally {
            oldScheduler.shutdown();
        }
        assertThat(JobRegistry.getInstance().getCurrentLabel("restore_label_job"), is(""));
    }
    
    @Test
    void assertReleaseLabelWhenSchedulerWithoutOldSchedulerFailsToStart() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("release_label_job", 1).label("gray").build();
        stubStoredJobConfiguration(jobConfig);
        AtomicBoolean failNextWatch = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, jobConfig));
        // No scheduler of the job is left, so nothing of the failed one stays registered.
        assertNull(JobRegistry.getInstance().getJobScheduleController("release_label_job"));
        assertThat(JobRegistry.getInstance().getCurrentLabel("release_label_job"), is(""));
    }
    
    @Test
    void assertOldSchedulerIsNotCurrentWhenNewSchedulerIsRegisteredWhileOldOneShutsDown() throws SchedulerException {
        stubJobConfiguration("window_job");
        // The instance and the leader of the job exist, so that removing them is observable. The stub is set up before any scheduler is created, as the schedulers
        // call the registry center from their own threads, and stubbing a mock which is called concurrently is not safe.
        lenient().when(regCenter.isExisted(anyString())).thenAnswer(invocation -> isInstanceOrLeaderPath(invocation.getArgument(0), "window_job"));
        lenient().when(regCenter.get("/window_job/leader/election/instance")).thenReturn(JobInstance.createLocalInstance().getJobInstanceId());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("window_job"));
        Scheduler oldQuartzScheduler = quartzSchedulersOf("window_job").get(0);
        // The registry forgets the old scheduler before its controller is shut down, which JobRegistry#shutdown does outside the job lock. The new scheduler is
        // registered in that window, so the old scheduler must not remove the instance and the leader of the new one.
        JobRegistry.getInstance().shutdown("window_job", oldScheduler.getJobScheduleController(), null, false);
        JobScheduler newScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("window_job"));
        Scheduler newQuartzScheduler = null;
        for (Scheduler each : quartzSchedulersOf("window_job")) {
            if (each != oldQuartzScheduler) {
                newQuartzScheduler = each;
            }
        }
        try {
            assertNotNull(newQuartzScheduler);
            assertFalse(isCurrentOf(oldQuartzScheduler));
            assertTrue(isCurrentOf(newQuartzScheduler));
            clearInvocations(regCenter);
            // The shutdown plugin of the old Quartz scheduler runs now. It must leave the instance, the leader and the listeners of the job to the new scheduler.
            oldQuartzScheduler.shutdown(false);
            verify(regCenter, never()).remove(argThat(path -> isInstanceOrLeaderPath(path, "window_job")));
            verify(regCenter, never()).removeDataListeners("/window_job");
            verify(regCenter, never()).removeConnStateListener("/window_job");
            assertThat(JobRegistry.getInstance().getJobScheduleController("window_job"), is(newScheduler.getJobScheduleController()));
            assertFalse(newQuartzScheduler.isShutdown());
        } finally {
            newScheduler.shutdown();
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertRemoveInstanceAndLeaderWhileRegisteredWhenJobIsShutDownByRegistry() throws SchedulerException {
        stubJobConfiguration("registry_shutdown_job");
        lenient().when(regCenter.isExisted(anyString())).thenAnswer(invocation -> isInstanceOrLeaderPath(invocation.getArgument(0), "registry_shutdown_job"));
        lenient().when(regCenter.get("/registry_shutdown_job/leader/election/instance")).thenReturn(JobInstance.createLocalInstance().getJobInstanceId());
        // The stubs are set up before the scheduler is created, as its reconcile thread calls the registry center concurrently. A stub which is registered while
        // another thread invokes the mock can be attached to that invocation instead of the removal. The removals are recorded only during the shutdown below.
        AtomicBoolean shuttingDown = new AtomicBoolean();
        AtomicReference<JobScheduleController> registeredController = new AtomicReference<>();
        List<Boolean> registeredWhenRemoved = new ArrayList<>();
        lenient().doAnswer(invocation -> {
            if (shuttingDown.get()) {
                registeredWhenRemoved.add(JobRegistry.getInstance().getJobScheduleController("registry_shutdown_job") == registeredController.get());
            }
            return null;
        }).when(regCenter).remove(argThat(path -> isInstanceOrLeaderPath(path, "registry_shutdown_job")));
        JobScheduler scheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("registry_shutdown_job"));
        JobScheduleController controller = scheduler.getJobScheduleController();
        registeredController.set(controller);
        // The registry shutdown unregisters the scheduler before its Quartz scheduler is shut down, so the instance and the leader must be removed before that,
        // while the scheduler is still registered, as they are for a shutdown of the job.
        Scheduler quartzScheduler = quartzSchedulersOf("registry_shutdown_job").get(0);
        try {
            shuttingDown.set(true);
            new SchedulerFacade(regCenter, "registry_shutdown_job").shutdownInstance(controller);
            assertThat(registeredWhenRemoved, is(Arrays.asList(true, true)));
            assertTrue(quartzScheduler.isShutdown());
            assertNull(JobRegistry.getInstance().getJobScheduleController("registry_shutdown_job"));
        } finally {
            scheduler.shutdown();
        }
    }
    
    @Test
    void assertRemoveInstanceAndLeaderWhenSchedulerFailsWithoutOldOne() {
        stubJobConfiguration("leftover_job");
        // The instance and the leader exist once the failed scheduler has written them, so that removing them is observable. The stubs are set up before the
        // scheduler is created, as the scheduler calls the registry center from its own threads.
        lenient().when(regCenter.isExisted(anyString())).thenAnswer(invocation -> isInstanceOrLeaderPath(invocation.getArgument(0), "leftover_job"));
        lenient().when(regCenter.get("/leftover_job/leader/election/instance")).thenReturn(JobInstance.createLocalInstance().getJobInstanceId());
        doThrow(new RegException(new IllegalStateException("Registry center is unavailable."))).when(regCenter).persistEphemeral(startsWith("/leftover_job/instances/"), anyString());
        // The failed scheduler is the only one of the job in this JVM, so nothing else removes the instance and the leader it has written.
        assertThrows(RegException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("leftover_job")));
        verify(regCenter, times(1)).remove(argThat(path -> path.startsWith("/leftover_job/instances/")));
        verify(regCenter, times(1)).remove("/leftover_job/leader/election/instance");
        assertNull(JobRegistry.getInstance().getJobScheduleController("leftover_job"));
    }
    
    @Test
    void assertKeepServerStatusWrittenByAnotherInstanceWhenNewSchedulerFailsToStart() throws SchedulerException {
        String jobName = "status_race_job";
        String serverNode = "/" + jobName + "/servers/" + JobInstance.createLocalInstance().getServerIp();
        // The stubs are set up before the scheduler is created, as the scheduler calls the registry center from its own threads.
        Map<String, String> nodes = stubNodesOfJob(jobName, createJobConfiguration(jobName));
        nodes.put(serverNode, "ENABLED");
        // The status is written by compare-and-set, which succeeds only while the server node still holds the expected value, as the registry center does.
        List<Boolean> serverStatusWrites = new ArrayList<>();
        lenient().when(regCenter.compareAndSet(anyString(), any(), any())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            if (!serverNode.equals(key)) {
                return true;
            }
            boolean written = Objects.equals(nodes.get(key), invocation.getArgument(1));
            if (written) {
                nodes.put(key, invocation.getArgument(2));
            }
            serverStatusWrites.add(written);
            return written;
        });
        // Another instance writes the status of the server after this scheduler has written its own, and before this scheduler restores it. That instance has not
        // registered its instance node, so the restore is not skipped for it, and the status it wrote is the newer one.
        lenient().doAnswer(invocation -> {
            nodes.put(serverNode, "DISABLED");
            throw new RegException(new IllegalStateException("Registry center is unavailable."));
        }).when(regCenter).persistEphemeral(startsWith("/" + jobName + "/instances/"), anyString());
        assertThrows(RegException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration(jobName)));
        // The restore compares with the status this scheduler wrote, which the node no longer holds, so nothing is written and the status of the other instance is kept.
        assertThat(serverStatusWrites, is(Arrays.asList(true, false)));
        assertThat(nodes.get(serverNode), is("DISABLED"));
        assertFalse(hasRunningQuartzScheduler(jobName));
        assertNull(JobRegistry.getInstance().getJobScheduleController(jobName));
    }
    
    @Test
    void assertRecordShutdownStartAfterRollbackReleasesJobLock() throws SchedulerException, InterruptedException {
        String jobName = "rollback_lock_job";
        stubJobConfiguration(jobName);
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicBoolean probeNextWatch = new AtomicBoolean();
        AtomicReference<JobScheduler> replacedScheduler = new AtomicReference<>();
        AtomicReference<Thread> shutdownThread = new AtomicReference<>();
        AtomicBoolean shutdownWaitingWhileRollbackHoldsLock = new AtomicBoolean();
        AtomicBoolean startRecordedWhileRollbackHoldsLock = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                // The new scheduler fails at the first listener it starts, so the rollback restores the replaced scheduler and starts its listeners again.
                probeNextWatch.set(true);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            if (probeNextWatch.getAndSet(false)) {
                // This runs while the rollback holds the job lock, after the replaced scheduler is restored. The shutdown of the replaced scheduler starts on another
                // thread, which has to wait for the lock. Its start must not be recorded before the rollback has released the lock, so the probe is bounded by a join.
                Thread shutdown = new Thread(() -> replacedScheduler.get().shutdown(), "replaced-scheduler-shutdown");
                shutdown.start();
                shutdown.join(5000L);
                shutdownWaitingWhileRollbackHoldsLock.set(shutdown.isAlive());
                startRecordedWhileRollbackHoldsLock.set(replacedScheduler.get().getJobScheduleController().isShutdownStarted());
                shutdownThread.set(shutdown);
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration(jobName));
        replacedScheduler.set(oldScheduler);
        Scheduler oldQuartzScheduler = quartzSchedulersOf(jobName).get(0);
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration(jobName)));
            assertNotNull(shutdownThread.get());
            // While the rollback holds the job lock, the shutdown of the replaced scheduler waits for the lock, and its start is not recorded yet.
            assertTrue(shutdownWaitingWhileRollbackHoldsLock.get());
            assertFalse(startRecordedWhileRollbackHoldsLock.get());
            // Once the rollback has released the lock, the shutdown completes, and the restored scheduler is torn down.
            shutdownThread.get().join(5000L);
            assertFalse(shutdownThread.get().isAlive());
            assertTrue(oldQuartzScheduler.isShutdown());
            assertNull(JobRegistry.getInstance().getJobScheduleController(jobName));
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertNotStartListenersOfShutDownOldSchedulerWhenNewSchedulerFailsAfterTakingThemOver() {
        stubJobConfiguration("shut_takeover_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("shut_takeover_job"));
        // The old scheduler has shut down its Quartz scheduler, but the registry still holds its controller, as its shutdown did not unregister it.
        oldScheduler.getJobScheduleController().shutdown();
        clearInvocations(regCenter);
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("shut_takeover_job")));
            // Only the failed call is made: the listeners of the shut down scheduler are not started again.
            verify(regCenter, times(1)).watch(anyString(), any(), any());
            // The registry state of the job is released, as the shutdown of the job releases it, so the registry center of the shut down scheduler is not kept.
            assertNull(JobRegistry.getInstance().getRegCenter("shut_takeover_job"));
            verify(regCenter).evictCacheData("/shut_takeover_job");
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertRollbackRemovesDataListenersWhenRemovingConnectionStateListenerFails() {
        stubJobConfiguration("step_job");
        AtomicBoolean failNextWatch = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        // The start fails at its first listener, so the rollback runs. Each of its steps is tried on its own, so the data listeners are removed although the
        // connection state listener cannot be removed, and the failure of that removal is only logged.
        doThrow(new RegException(new IllegalStateException("Registry center is unavailable."))).when(regCenter).removeConnStateListener(anyString());
        assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("step_job")));
        // Once by the takeover of the listeners, which runs before the start, and once by the rollback.
        verify(regCenter, times(2)).removeDataListeners("/step_job");
        assertNull(JobRegistry.getInstance().getJobScheduleController("step_job"));
    }
    
    @Test
    void assertKeepConnectionStateListenerOfReplacedSchedulerWhenNewSchedulerFailsToStart() {
        stubJobConfiguration("kept_listener_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("kept_listener_job"));
        clearInvocations(regCenter);
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("kept_listener_job")));
            // The connection state listener stays registered, as the replaced scheduler is alive, so a connection change in between reaches it. It is not registered
            // again either, as it is still registered.
            verify(regCenter, never()).removeConnStateListener("/kept_listener_job");
            verify(regCenter, never()).addConnectionStateChangedEventListener(anyString(), any());
            assertThat(JobRegistry.getInstance().getJobScheduleController("kept_listener_job"), is(oldScheduler.getJobScheduleController()));
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertPauseRestoredSchedulerWhenConnectionIsLostWhileNewSchedulerFails() throws SchedulerException {
        stubJobConfiguration("paused_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                // The connection is lost while the new scheduler starts, and the job node stays unreachable, so the new scheduler fails afterwards.
                JobRegistry.getInstance().markRegistryCenterUnavailable("paused_job");
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("paused_job"));
        Scheduler quartzScheduler = quartzSchedulersOf("paused_job").get(0);
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("paused_job")));
            // The restored scheduler is paused, as the connection it was paused for has not been recovered, and the listener resumes it once it is recovered. The
            // job has no trigger, so the pause is seen on the paused trigger groups of its Quartz scheduler.
            assertTrue(quartzScheduler.getPausedTriggerGroups().contains(Scheduler.DEFAULT_GROUP));
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertKeepConnectionStateRecordedWhileNewSchedulerFailsToStart() {
        stubJobConfiguration("connection_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                // The registry center becomes unavailable while the new scheduler starts, and the new scheduler fails afterwards.
                JobRegistry.getInstance().markRegistryCenterUnavailable("connection_job");
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("connection_job"));
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("connection_job")));
            // The old scheduler is alive, and the connection state recorded while the new one started is kept, so the connection is still unavailable.
            assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("connection_job").isPresent());
        } finally {
            oldScheduler.shutdown();
        }
        // The shutdown of the old scheduler releases the connection state of the job, as it always does.
        assertEquals(OptionalLong.of(0L), JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("connection_job"));
    }
    
    @Test
    void assertReleaseConnectionStateWhenNewSchedulerFailsWithoutOldOne() {
        stubJobConfiguration("released_connection_job");
        AtomicBoolean unavailableRecorded = new AtomicBoolean();
        doAnswer(invocation -> {
            JobRegistry.getInstance().markRegistryCenterUnavailable("released_connection_job");
            unavailableRecorded.set(!JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("released_connection_job").isPresent());
            throw new IllegalStateException("Registry center is unavailable.");
        }).when(regCenter).watch(anyString(), any(), any());
        assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("released_connection_job")));
        assertTrue(unavailableRecorded.get());
        // Nothing replaces the failed scheduler, so the connection state it recorded is released, as the shutdown of a job releases it.
        assertEquals(OptionalLong.of(0L), JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("released_connection_job"));
        // The connection state listener is removed as well, as nothing of the job is left to use it.
        verify(regCenter).removeConnStateListener("/released_connection_job");
        assertNull(JobRegistry.getInstance().getConnectionStateListenerRegistryCenter("released_connection_job"));
    }
    
    @Test
    void assertKeepNewerSchedulerWhenFailedSchedulerIsReplacedMeanwhile() {
        stubJobConfiguration("newer_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicReference<JobScheduler> newer = new AtomicReference<>();
        AtomicReference<JobInstance> newerInstance = new AtomicReference<>();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                // A newer scheduler registers over the failed one while the failed one starts, and the failed one fails afterwards.
                newer.set(new JobScheduler(regCenter, fooJob, createJobConfiguration("newer_job")));
                newerInstance.set(JobRegistry.getInstance().getJobInstance("newer_job"));
                clearInvocations(regCenter);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("newer_job"));
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("newer_job")));
            // The newer scheduler keeps the registry state, its listeners and its instance, which the failed one does not remove.
            assertThat(JobRegistry.getInstance().getJobScheduleController("newer_job"), is(newer.get().getJobScheduleController()));
            assertNotNull(newerInstance.get());
            assertSame(newerInstance.get(), JobRegistry.getInstance().getJobInstance("newer_job"));
            verify(regCenter, never()).removeDataListeners("/newer_job");
            verify(regCenter, never()).removeConnStateListener("/newer_job");
            verify(regCenter, never()).remove(argThat(path -> path.startsWith("/newer_job/instances/")));
        } finally {
            newer.get().shutdown();
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertReleaseRegistryStateWhenJobIsShutDownWhileNewSchedulerStarts() {
        stubJobConfiguration("shut_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                // The job is shut down while the new scheduler starts, the connection state is recorded as unavailable, and the new scheduler fails afterwards.
                JobRegistry.getInstance().shutdown("shut_job");
                JobRegistry.getInstance().markRegistryCenterUnavailable("shut_job");
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("shut_job"));
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("shut_job")));
            // Nothing is registered for the job any more, so the replaced scheduler is not restored, and the registry state written by the failed scheduler is released.
            assertNull(JobRegistry.getInstance().getJobScheduleController("shut_job"));
            assertNull(JobRegistry.getInstance().getRegCenter("shut_job"));
            assertNull(JobRegistry.getInstance().getJobInstance("shut_job"));
            assertEquals(OptionalLong.of(0L), JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("shut_job"));
            assertTrue(oldScheduler.getJobScheduleController().isSuperseded());
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertRemoveListenersOfFailedSchedulerWhenNewerOneIsShutDownMeanwhile() {
        stubJobConfiguration("nested_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                // A newer scheduler registers over the failed one and shuts down again while the failed one starts, and the failed one fails afterwards.
                new JobScheduler(regCenter, fooJob, createJobConfiguration("nested_job")).shutdown();
                clearInvocations(regCenter);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        failNextWatch.set(true);
        assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("nested_job")));
        assertNull(JobRegistry.getInstance().getJobScheduleController("nested_job"));
        // Nothing else owns the listeners of the job now, so the failed scheduler removes them as it fails.
        verify(regCenter).removeConnStateListener("/nested_job");
        verify(regCenter).removeDataListeners("/nested_job");
    }
    
    @Test
    void assertShutDownReplacedSchedulerWhenNewerSchedulerIsCreated() throws SchedulerException {
        stubJobConfiguration("replace_job");
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("replace_job"));
        Scheduler oldQuartzScheduler = quartzSchedulersOf("replace_job").get(0);
        JobScheduler newScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("replace_job"));
        try {
            // The replaced scheduler is shut down by the one which replaces it, so it does not keep its Quartz threads.
            assertTrue(oldQuartzScheduler.isShutdown());
            assertTrue(oldScheduler.getJobScheduleController().isShutdownStarted());
            assertFalse(newScheduler.getJobScheduleController().isShutdownStarted());
            assertFalse(newScheduler.getJobScheduleController().isSuperseded());
            assertSame(newScheduler.getJobScheduleController(), JobRegistry.getInstance().getJobScheduleController("replace_job"));
        } finally {
            newScheduler.shutdown();
        }
    }
    
    @Test
    void assertShutDownQuartzSchedulerWhenItFailsToBeConfigured() throws SchedulerException {
        stubJobConfiguration("config_fail_job");
        Scheduler quartzScheduler = mock(Scheduler.class);
        when(quartzScheduler.getContext()).thenThrow(new SchedulerException("Quartz scheduler is unavailable."));
        try (MockedConstruction<StdSchedulerFactory> ignored = mockConstruction(StdSchedulerFactory.class, (factory, context) -> when(factory.getScheduler()).thenReturn(quartzScheduler))) {
            assertThrows(JobSystemException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("config_fail_job")));
        }
        // The Quartz scheduler is registered with Quartz until it is shut down, so it must be shut down even though no controller is created for it.
        verify(quartzScheduler).shutdown();
    }
    
    @Test
    void assertShutDownRestoredSchedulerWhenItsListenersCannotStart() throws SchedulerException {
        stubJobConfiguration("restart_fail_job");
        AtomicBoolean unavailable = new AtomicBoolean();
        doAnswer(invocation -> {
            if (unavailable.get()) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("restart_fail_job"));
        unavailable.set(true);
        // The shutdown must be recorded by the rollback under the job lock, not only once it runs, or another failing scheduler could restore this one meanwhile.
        JobScheduleController oldController = oldScheduler.getJobScheduleController();
        AtomicBoolean recordedBeforeShutdown = new AtomicBoolean();
        oldController.setOwnerShutdown(() -> {
            recordedBeforeShutdown.set(oldController.isShutdownStarted());
            oldScheduler.shutdown();
        });
        Scheduler oldQuartzScheduler = quartzSchedulersOf("restart_fail_job").get(0);
        // The new scheduler fails at its first listener, and the replaced one cannot start its listeners again, so it is shut down rather than run without them.
        assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("restart_fail_job")));
        assertTrue(oldScheduler.getJobScheduleController().isShutdownStarted());
        assertTrue(oldQuartzScheduler.isShutdown());
        assertNull(JobRegistry.getInstance().getJobScheduleController("restart_fail_job"));
        assertTrue(recordedBeforeShutdown.get());
    }
    
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void assertFireVetoedExecutionAgainWhenReplacedSchedulerIsRestored(final boolean manualTriggered) throws SchedulerException, InterruptedException {
        stubJobConfiguration("veto_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicReference<JobScheduleController> oldController = new AtomicReference<>();
        CountDownLatch vetoed = new CountDownLatch(1);
        CountDownLatch executed = new CountDownLatch(1);
        AtomicReference<Object> executedManually = new AtomicReference<>();
        // A trigger of the replaced scheduler is vetoed while the new one starts, and the new one fails afterwards.
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                oldController.get().triggerJob(manualTriggered);
                assertTrue(vetoed.await(5, TimeUnit.SECONDS), "The trigger of the replaced scheduler was not vetoed.");
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("veto_job"));
        oldController.set(oldScheduler.getJobScheduleController());
        quartzSchedulersOf("veto_job").get(0).getListenerManager().addJobListener(new JobListenerSupport() {
            
            @Override
            public String getName() {
                return "veto_job_listener";
            }
            
            @Override
            public void jobToBeExecuted(final JobExecutionContext context) {
                executedManually.set(context.getMergedJobDataMap().get(JobScheduleController.MANUAL_TRIGGERED_DATA_MAP_KEY));
                executed.countDown();
            }
            
            @Override
            public void jobExecutionVetoed(final JobExecutionContext context) {
                vetoed.countDown();
            }
        });
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("veto_job")));
            // The vetoed execution is fired again once the replaced scheduler is restored, so the execution is not lost.
            assertTrue(executed.await(5, TimeUnit.SECONDS), "The vetoed execution was not fired again.");
            assertThat(executedManually.get(), is(manualTriggered));
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertNotRestoreSchedulerWhoseShutdownStartsWhileNewerSchedulerFails() throws SchedulerException, InterruptedException {
        stubJobConfiguration("race_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicBoolean restoring = new AtomicBoolean();
        AtomicReference<JobScheduler> replaced = new AtomicReference<>();
        AtomicReference<Thread> shutdownThread = new AtomicReference<>();
        AtomicBoolean blockedWhileRestoring = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                restoring.set(true);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            if (restoring.getAndSet(false)) {
                // The replaced scheduler is restored, and its listeners are started again under the job lock. Its shutdown starts meanwhile, and must wait for the lock.
                Thread thread = new Thread(() -> replaced.get().shutdown());
                shutdownThread.set(thread);
                thread.start();
                thread.join(500L);
                blockedWhileRestoring.set(thread.isAlive());
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("race_job"));
        replaced.set(oldScheduler);
        Scheduler oldQuartzScheduler = quartzSchedulersOf("race_job").get(0);
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("race_job")));
            assertNotNull(shutdownThread.get(), "The replaced scheduler was not restored.");
            shutdownThread.get().join(5000L);
            assertTrue(blockedWhileRestoring.get(), "The shutdown did not wait for the job lock while the replaced scheduler was restored.");
            assertFalse(shutdownThread.get().isAlive());
            assertNull(JobRegistry.getInstance().getJobScheduleController("race_job"));
            assertTrue(oldQuartzScheduler.isShutdown());
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertNotLeaveListenerRegisteredAfterNewerSchedulerTookOverWhileStarting() throws InterruptedException {
        stubJobConfiguration("stale_job");
        List<String> watchedPaths = new CopyOnWriteArrayList<>();
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicBoolean armed = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            if (armed.getAndSet(false)) {
                // A newer scheduler takes the listeners over from a callback of the registry center, while the failed one registers its listener, and it fails then.
                failNextWatch.set(true);
                assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("stale_job")));
            }
            watchedPaths.add(invocation.getArgument(0));
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        doAnswer(invocation -> {
            watchedPaths.removeIf(each -> each.equals(invocation.getArgument(0)));
            return null;
        }).when(regCenter).removeDataListeners(anyString());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("stale_job"));
        int listenersOfReplaced = watchedPaths.size();
        armed.set(true);
        try {
            assertThrows(JobSystemException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("stale_job")));
            // The listener which the failed scheduler registered after the takeover is removed, so only the listeners of the restored scheduler are left.
            assertThat(watchedPaths.size(), is(listenersOfReplaced));
            assertThat(JobRegistry.getInstance().getJobScheduleController("stale_job"), is(oldScheduler.getJobScheduleController()));
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertNotWriteRegistryStateOfFailedSchedulerAfterNewerSchedulerShutsDown() {
        stubJobConfiguration("shut_write_job");
        AtomicBoolean armed = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (armed.getAndSet(false)) {
                // The newer scheduler starts and shuts down from a callback of the registry center, while the failed one is starting.
                new JobScheduler(regCenter, fooJob, createJobConfiguration("shut_write_job")).shutdown();
                clearInvocations(regCenter);
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        assertThrows(JobSystemException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("shut_write_job")));
        // Nothing is written for the job once the newer scheduler has shut down, as the failed one does not own it any more.
        verify(regCenter, never()).persistEphemeral(argThat(path -> path.startsWith("/shut_write_job/instances/") || path.startsWith("/shut_write_job/leader/")), anyString());
        verify(regCenter, never()).persist(argThat(path -> path.startsWith("/shut_write_job/servers/") || path.startsWith("/shut_write_job/leader/")), anyString());
        verify(regCenter, never()).update(argThat(path -> path.startsWith("/shut_write_job/servers/")), anyString());
        assertNull(JobRegistry.getInstance().getJobScheduleController("shut_write_job"));
    }
    
    @Test
    void assertKeepDistributeOnceListenersUsedByNewerSchedulerWhenNewSchedulerFailsToStart() {
        stubJobConfiguration("keep_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        // The stub is set up before any scheduler is created, as the schedulers call the registry center from their own threads.
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        JobScheduler newerScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("keep_job"), Collections.<ElasticJobListener>singletonList(listener));
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("keep_job"), Collections.<ElasticJobListener>singletonList(listener)));
            assertThat(JobRegistry.getInstance().getJobScheduleController("keep_job"), is(newerScheduler.getJobScheduleController()));
            // The newer scheduler uses the listener, so the failed one does not release it.
            JobConfigurationException actual = assertThrows(JobConfigurationException.class,
                    () -> DistributeOnceListenerBinder.bind("other_keep_job", Collections.<ElasticJobListener>singletonList(listener), new GuaranteeService(regCenter, "other_keep_job")));
            assertTrue(actual.getMessage().contains("is bound to job `keep_job`"));
        } finally {
            newerScheduler.shutdown();
        }
    }
    
    @Test
    void assertReleaseListenersOfShuttingDownSchedulerWhenNewerSchedulerFails() {
        stubJobConfiguration("shutting_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicReference<JobScheduler> replaced = new AtomicReference<>();
        // The stub is set up before any scheduler is created, as the schedulers call the registry center from their own threads.
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                // The replaced scheduler is shut down while the newer one starts, and the newer one fails afterwards.
                replaced.get().shutdown();
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        replaced.set(new JobScheduler(regCenter, fooJob, createJobConfiguration("shutting_job"), Collections.<ElasticJobListener>singletonList(listener)));
        failNextWatch.set(true);
        assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("shutting_job"), Collections.<ElasticJobListener>singletonList(listener)));
        // Nothing uses the listener any more, so it is released, and another job can bind it.
        assertThat(DistributeOnceListenerBinder.bind("other_shutting_job", Collections.<ElasticJobListener>singletonList(listener),
                new GuaranteeService(regCenter, "other_shutting_job")).size(), is(1));
        DistributeOnceListenerBinder.release("other_shutting_job", Collections.<ElasticJobListener>singletonList(listener));
    }
    
    @Test
    void assertRunManualTriggerWrittenWhileListenersWereRemoved() {
        stubJobConfiguration("trigger_job");
        String triggerPath = "/trigger_job/trigger/" + JobInstance.createLocalInstance().getJobInstanceId();
        Set<String> existingNodes = new HashSet<>();
        lenient().when(regCenter.isExisted(anyString())).thenAnswer(invocation -> existingNodes.contains(invocation.getArgument(0)));
        doAnswer(invocation -> {
            existingNodes.remove(invocation.getArgument(0));
            return null;
        }).when(regCenter).remove(anyString());
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicBoolean failed = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                failed.set(true);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        doAnswer(invocation -> {
            // The listeners of the replaced scheduler are removed by the rollback, and the trigger request is written before they are started again.
            if (failed.get()) {
                existingNodes.add(triggerPath);
            }
            return null;
        }).when(regCenter).removeDataListeners(anyString());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("trigger_job"));
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("trigger_job")));
            verify(regCenter).remove(triggerPath);
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertElectLeaderWhenLeaderCrashedWhileListenersWereRemoved() {
        JobConfiguration jobConfiguration = createJobConfiguration("leader_job");
        Map<String, String> nodes = stubNodesOfJob("leader_job", jobConfiguration);
        JobInstance localJobInstance = JobInstance.createLocalInstance();
        nodes.put("/leader_job/servers/" + localJobInstance.getServerIp(), "ENABLED");
        nodes.put("/leader_job/leader/election/instance", "10.0.0.9@-@1");
        lenient().when(regCenter.getChildrenKeys("/leader_job/instances")).thenReturn(Collections.singletonList(localJobInstance.getJobInstanceId()));
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicBoolean failed = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                failed.set(true);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        doAnswer(invocation -> {
            // The leader crashes in the window, and its node is removed while the listeners of the job are removed, so the removal is not notified.
            if (failed.get()) {
                nodes.remove("/leader_job/leader/election/instance");
            }
            return null;
        }).when(regCenter).removeDataListeners(anyString());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, jobConfiguration);
        failNextWatch.set(true);
        clearInvocations(regCenter);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, jobConfiguration));
            // The restored scheduler runs the election, as there is no leader and its server is enabled.
            verify(regCenter).executeInLeader(eq("/leader_job/leader/election/latch"), any(), any());
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertRemoveLeaderWhenLocalServerWasDisabledWhileListenersWereRemoved() {
        JobConfiguration jobConfiguration = createJobConfiguration("abdication_job");
        Map<String, String> nodes = stubNodesOfJob("abdication_job", jobConfiguration);
        JobInstance localJobInstance = JobInstance.createLocalInstance();
        String serverNode = "/abdication_job/servers/" + localJobInstance.getServerIp();
        nodes.put(serverNode, "ENABLED");
        nodes.put("/abdication_job/leader/election/instance", localJobInstance.getJobInstanceId());
        lenient().when(regCenter.getChildrenKeys("/abdication_job/instances")).thenReturn(Collections.singletonList(localJobInstance.getJobInstanceId()));
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicBoolean failed = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                failed.set(true);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        doAnswer(invocation -> {
            // The server is disabled while the listeners of the job are removed, so the leader which is this instance steps down when they are started again.
            if (failed.get()) {
                nodes.put(serverNode, "DISABLED");
            }
            return null;
        }).when(regCenter).removeDataListeners(anyString());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, jobConfiguration);
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, jobConfiguration));
            verify(regCenter).remove("/abdication_job/leader/election/instance");
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertFailOverInstanceWhichCrashedWhileListenersWereRemoved() {
        String crashedJobInstanceId = "10.0.0.9@-@1";
        JobConfiguration failoverConfiguration = JobConfiguration.newBuilder("failover_job", 1).jobListenerTypes("DISTRIBUTE").failover(true).build();
        lenient().when(regCenter.get("/failover_job/config")).thenReturn(YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(failoverConfiguration)));
        lenient().when(regCenter.compareAndSet(anyString(), any(), any())).thenReturn(true);
        lenient().when(regCenter.get("/failover_job/servers/10.0.0.9")).thenReturn("ENABLED");
        // The job instance is registered before the window, and its instance node is removed in the window, so the removal is not notified to the listeners.
        List<String> registeredJobInstanceIds = new ArrayList<>(Collections.singletonList(crashedJobInstanceId));
        lenient().when(regCenter.getChildrenKeys("/failover_job/instances")).thenAnswer(invocation -> new ArrayList<>(registeredJobInstanceIds));
        lenient().when(regCenter.getChildrenKeys("/failover_job/sharding")).thenReturn(Collections.singletonList("0"));
        lenient().when(regCenter.getDirectly("/failover_job/sharding/0/instance")).thenReturn(crashedJobInstanceId);
        // The sharding item is running on the crashed job instance, as its running node says.
        lenient().when(regCenter.getDirectly("/failover_job/sharding/0/running")).thenReturn(crashedJobInstanceId);
        Set<String> existingNodes = new HashSet<>(Arrays.asList("/failover_job", "/failover_job/sharding/0/running"));
        lenient().when(regCenter.isExisted(anyString())).thenAnswer(invocation -> existingNodes.contains(invocation.getArgument(0)));
        // The crashed items are flagged, and their running nodes removed, under the latch of the failover, and only if the nodes belong to the crashed job instance.
        lenient().doAnswer(invocation -> {
            invocation.<LeaderExecutionCallback>getArgument(1).execute();
            return null;
        }).when(regCenter).executeInLeader(eq("/failover_job/leader/failover/latch"), any());
        when(regCenter.removeIfEquals(anyString(), anyString())).thenAnswer(invocation -> existingNodes.remove(invocation.<String>getArgument(0)));
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicBoolean failed = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                failed.set(true);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        doAnswer(invocation -> {
            if (failed.get()) {
                registeredJobInstanceIds.remove(crashedJobInstanceId);
            }
            return null;
        }).when(regCenter).removeDataListeners(anyString());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, failoverConfiguration);
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, failoverConfiguration));
            // The restored scheduler fails over the sharding item of the crashed job instance, as the listener would have done on the removal of its node.
            verify(regCenter).persist("/failover_job/leader/failover/items/0", "");
            verify(regCenter).removeIfEquals("/failover_job/sharding/0/running", crashedJobInstanceId);
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertPersistReshardingFlagWhenRestoredSchedulerReplaysInstanceChange() {
        stubJobConfiguration("replay_job");
        String leaderPath = "/replay_job/leader/election/instance";
        // The restored scheduler is the leader, so the changes it replays set the resharding flag.
        lenient().when(regCenter.isExisted(anyString())).thenAnswer(invocation -> "/replay_job".equals(invocation.getArgument(0)) || leaderPath.equals(invocation.getArgument(0)));
        lenient().when(regCenter.get(leaderPath)).thenReturn(JobInstance.createLocalInstance().getJobInstanceId());
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("replay_job"));
        clearInvocations(regCenter);
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("replay_job")));
            verify(regCenter, atLeastOnce()).persist(argThat(path -> "/replay_job/leader/sharding/necessary".equals(path)), anyString());
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertResumeRestoredSchedulerWhenConnectionIsReconnectedAfterNewerSchedulerFails() throws SchedulerException {
        stubJobConfiguration("reconnect_job");
        AtomicReference<ConnectionStateChangedEventListener> connectionStateListener = new AtomicReference<>();
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                // The registry center is lost while the newer scheduler starts, so it fails.
                connectionStateListener.get().onStateChanged(regCenter, State.LOST);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("reconnect_job"));
        connectionStateListener.set(captureConnectionStateListener("reconnect_job"));
        Scheduler quartzScheduler = quartzSchedulersOf("reconnect_job").get(0);
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("reconnect_job")));
            assertTrue(quartzScheduler.getPausedTriggerGroups().contains(Scheduler.DEFAULT_GROUP));
            connectionStateListener.get().onStateChanged(regCenter, State.RECONNECTED);
            assertTrue(quartzScheduler.getPausedTriggerGroups().isEmpty());
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertResumeRestoredSchedulerWhenConnectionIsReconnectedWhileNewerSchedulerStarts() throws SchedulerException {
        stubJobConfiguration("resume_job");
        AtomicReference<ConnectionStateChangedEventListener> connectionStateListener = new AtomicReference<>();
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                // The reconnection resumes the newer scheduler, which is the registered one, and it fails afterwards.
                connectionStateListener.get().onStateChanged(regCenter, State.RECONNECTED);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("resume_job"));
        connectionStateListener.set(captureConnectionStateListener("resume_job"));
        Scheduler quartzScheduler = quartzSchedulersOf("resume_job").get(0);
        connectionStateListener.get().onStateChanged(regCenter, State.UNAVAILABLE);
        assertTrue(quartzScheduler.getPausedTriggerGroups().contains(Scheduler.DEFAULT_GROUP));
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("resume_job")));
            assertTrue(quartzScheduler.getPausedTriggerGroups().isEmpty());
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertReplacedSchedulerDoesNotStopRestorationsWhenItIsShutDown() {
        stubJobConfiguration("replaced_restoration_job");
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("replaced_restoration_job"));
        SetUpFacade setUpFacade = spy((SetUpFacade) ReflectionUtils.getFieldValue(oldScheduler, "setUpFacade"));
        ReflectionUtils.setFieldValue(oldScheduler, "setUpFacade", setUpFacade);
        JobScheduler newScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("replaced_restoration_job"));
        try {
            verify(setUpFacade).tearDown(false);
            verify(setUpFacade, never()).stopRestoration();
        } finally {
            newScheduler.shutdown();
            oldScheduler.shutdown();
        }
    }
    
    // A restoration which is running when a scheduler fails to start must not write the instance again after the failed scheduler has removed it.
    @Test
    @Timeout(30)
    void assertFailedSchedulerWaitsForRestorationBeforeItRemovesItsInstance() throws InterruptedException {
        stubJobConfiguration("restored_failure_job");
        when(regCenter.isReportingConnectionStatesOnCurrentThread()).thenReturn(true);
        Collection<String> instanceChanges = new ConcurrentLinkedQueue<>();
        CountDownLatch restorationWrites = new CountDownLatch(1);
        AtomicInteger instanceWrites = new AtomicInteger();
        doAnswer(invocation -> {
            if (!invocation.<String>getArgument(0).startsWith("/restored_failure_job/instances/")) {
                return null;
            }
            if (1 == instanceWrites.incrementAndGet()) {
                captureConnectionStateListener("restored_failure_job").onStateChanged(regCenter, State.RECONNECTED);
                assertTrue(restorationWrites.await(10L, TimeUnit.SECONDS));
                throw new IllegalStateException("Registry center is unavailable.");
            }
            restorationWrites.countDown();
            // Like a write which the registry center answers late.
            Thread.sleep(500L);
            instanceChanges.add("written");
            return null;
        }).when(regCenter).persistEphemeral(anyString(), anyString());
        doAnswer(invocation -> {
            if (invocation.<String>getArgument(0).startsWith("/restored_failure_job/instances/")) {
                instanceChanges.add("removed");
            }
            return null;
        }).when(regCenter).remove(anyString());
        lenient().when(regCenter.isExisted(anyString())).thenAnswer(invocation -> invocation.<String>getArgument(0).contains("/instances/"));
        assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("restored_failure_job")));
        assertThat(new ArrayList<>(instanceChanges), is(Arrays.asList("written", "removed")));
    }
    
    // The shutdown of the replaced scheduler holds its monitor and waits for the job lock, while the rollback of the newer one shuts it down.
    @Test
    @Timeout(30)
    void assertRollbackShutsReplacedSchedulerDownWithoutHoldingJobLock() throws InterruptedException {
        String jobName = "rollback_shutdown_job";
        stubJobConfiguration(jobName);
        AtomicBoolean unavailable = new AtomicBoolean();
        AtomicReference<JobScheduler> oldScheduler = new AtomicReference<>();
        AtomicReference<Thread> shutdownThread = new AtomicReference<>();
        doAnswer(invocation -> {
            if (unavailable.get()) {
                if (null == shutdownThread.get()) {
                    shutdownThread.set(startDaemonAndAwaitWaiting(() -> oldScheduler.get().shutdown()));
                }
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        oldScheduler.set(new JobScheduler(regCenter, fooJob, createJobConfiguration(jobName)));
        unavailable.set(true);
        Thread constructor = startDaemon(() -> assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration(jobName))));
        constructor.join(10000L);
        assertFalse(constructor.isAlive());
        shutdownThread.get().join(10000L);
        assertFalse(shutdownThread.get().isAlive());
    }
    
    // The replay can block, such as in the election of a leader, so it must not keep the job lock.
    @Test
    @Timeout(30)
    void assertRollbackReplaysRegistryStateWithoutHoldingJobLock() {
        String jobName = "rollback_replay_job";
        stubJobConfiguration(jobName);
        AtomicBoolean replaying = new AtomicBoolean();
        AtomicBoolean jobLockAvailable = new AtomicBoolean();
        AtomicBoolean unavailable = new AtomicBoolean();
        AtomicBoolean failed = new AtomicBoolean();
        doAnswer(invocation -> {
            if (unavailable.get() && failed.compareAndSet(false, true)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).persistEphemeral(anyString(), anyString());
        // The replay asks whether the job has a leader. The start of the new scheduler may ask it too, so only what follows its failure counts.
        lenient().doAnswer(invocation -> {
            if (failed.get() && replaying.compareAndSet(false, true)) {
                Thread other = startDaemon(() -> JobRegistry.getInstance().acquireJobLock(jobName).close());
                other.join(5000L);
                jobLockAvailable.set(!other.isAlive());
            }
            return false;
        }).when(regCenter).isExisted("/" + jobName + "/leader/election/instance");
        // Stubbed before the scheduler is created, as its reconcile thread calls the registry center.
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration(jobName));
        unavailable.set(true);
        try {
            assertThrows(RuntimeException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration(jobName)));
            assertTrue(replaying.get());
            assertTrue(jobLockAvailable.get());
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    // The scheduler which is restored needs the connection state listener and the recorded state of its own registry center.
    @Test
    void assertKeepConnectionStateOfReplacedSchedulerWhenSchedulerOfAnotherRegistryCenterFailsToStart() {
        String jobName = "other_reg_center_job";
        stubJobConfiguration(jobName);
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration(jobName));
        ConnectionStateChangedEventListener listener = captureConnectionStateListener(jobName);
        CoordinatorRegistryCenter otherRegCenter = mock(CoordinatorRegistryCenter.class);
        when(otherRegCenter.get("/" + jobName + "/config")).thenReturn(YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(createJobConfiguration(jobName))));
        listener.onStateChanged(regCenter, State.UNAVAILABLE);
        try {
            // The new scheduler fails after its listeners are started, as the mock keeps changing the server status.
            assertThrows(JobSystemException.class, () -> new JobScheduler(otherRegCenter, fooJob, createJobConfiguration(jobName)));
            assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent());
            verify(regCenter, never()).removeConnStateListener("/" + jobName);
            verify(otherRegCenter, never()).addConnectionStateChangedEventListener(anyString(), any());
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    private Thread startDaemon(final Runnable runnable) {
        Thread result = new Thread(runnable);
        result.setDaemon(true);
        result.start();
        return result;
    }
    
    private Thread startDaemonAndAwaitWaiting(final Runnable runnable) {
        Thread result = startDaemon(runnable);
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.WAITING == result.getState());
        return result;
    }
    
    private ConnectionStateChangedEventListener captureConnectionStateListener(final String jobName) {
        ArgumentCaptor<ConnectionStateChangedEventListener> result = ArgumentCaptor.forClass(ConnectionStateChangedEventListener.class);
        verify(regCenter).addConnectionStateChangedEventListener(eq("/" + jobName), result.capture());
        return result.getValue();
    }
    
    private static boolean isInstanceOrLeaderPath(final String path, final String jobName) {
        return path.startsWith("/" + jobName + "/instances/") || ("/" + jobName + "/leader/election/instance").equals(path);
    }
    
    private boolean isCurrentOf(final Scheduler quartzScheduler) throws SchedulerException {
        return ((BooleanSupplier) quartzScheduler.getContext().get(JobShutdownHookPlugin.CURRENT_SCHEDULER_CONTEXT_KEY)).getAsBoolean();
    }
    
    @Test
    void assertReplacedSchedulerStaysNotCurrentAfterNewSchedulerShutsDown() {
        stubJobConfiguration("replaced_job");
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("replaced_job"));
        JobScheduler newScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("replaced_job"));
        try {
            assertTrue(oldScheduler.getJobScheduleController().isSuperseded());
            assertFalse(newScheduler.getJobScheduleController().isSuperseded());
            newScheduler.shutdown();
            // The job is no longer registered, but the old scheduler was replaced, so it must not become the current one and run the job again.
            assertTrue(oldScheduler.getJobScheduleController().isSuperseded());
            assertNull(JobRegistry.getInstance().getJobScheduleController("replaced_job"));
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertStartListenersOfOldSchedulerWhenNewSchedulerFailsAfterTakingThemOver() {
        stubJobConfiguration("takeover_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        // The new scheduler takes the listeners over, and then fails at the first listener it starts, so the listeners of the old scheduler are removed by the
        // takeover and must be started again for the old scheduler.
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("takeover_job"));
        long watchCallsOfOldScheduler = mockingDetails(regCenter).getInvocations().stream().filter(each -> "watch".equals(each.getMethod().getName())).count();
        clearInvocations(regCenter);
        failNextWatch.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("takeover_job")));
            assertThat(JobRegistry.getInstance().getJobScheduleController("takeover_job"), is(oldScheduler.getJobScheduleController()));
            // One call fails, and the listeners of the old scheduler are registered again, one call for each of them.
            verify(regCenter, times((int) watchCallsOfOldScheduler + 1)).watch(anyString(), any(), any());
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertStopDependencyListenersOfFailedSchedulerAndStartThoseOfRestoredSchedulerAgain() {
        stubJobConfiguration("dependency_restore_job");
        AtomicBoolean unavailable = new AtomicBoolean();
        // The new scheduler fails after all its listeners are started, when it persists its instance node.
        doAnswer(invocation -> {
            if (unavailable.get()) {
                throw new RegException(new IllegalStateException("Registry center is unavailable."));
            }
            return null;
        }).when(regCenter).persistEphemeral(startsWith("/dependency_restore_job/instances/"), anyString());
        try (MockedConstruction<DependencyListenerManager> managers = mockConstruction(DependencyListenerManager.class)) {
            JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("dependency_restore_job"));
            unavailable.set(true);
            try {
                assertThrows(RegException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("dependency_restore_job")));
                DependencyListenerManager restored = managers.constructed().get(0);
                DependencyListenerManager failed = managers.constructed().get(1);
                // The restored scheduler starts its dependency listeners again, checks what they have missed, and keeps them running.
                verify(restored, times(2)).start();
                verify(restored).replayChanges();
                verify(restored, never()).stop();
                // The failed scheduler is never returned, so nothing but its own failure stops its dependency listeners.
                verify(failed).start();
                verify(failed, atLeastOnce()).stop();
                verify(failed, never()).replayChanges();
            } finally {
                oldScheduler.shutdown();
            }
        }
    }
    
    @Test
    void assertStopDependencyListenersOfReplacedSchedulerOnly() {
        stubJobConfiguration("dependency_replace_job");
        try (MockedConstruction<DependencyListenerManager> managers = mockConstruction(DependencyListenerManager.class)) {
            new JobScheduler(regCenter, fooJob, createJobConfiguration("dependency_replace_job"));
            JobScheduler newScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("dependency_replace_job"));
            DependencyListenerManager replaced = managers.constructed().get(0);
            DependencyListenerManager newer = managers.constructed().get(1);
            try {
                // The replaced scheduler is shut down by the one which replaces it, which stops its dependency listeners and leaves those of the newer one running.
                verify(replaced, atLeastOnce()).stop();
                verify(newer, never()).stop();
            } finally {
                newScheduler.shutdown();
            }
            verify(newer, atLeastOnce()).stop();
        }
    }
    
    @Test
    void assertShutDownReplacedSchedulerOfJobTypeWhenNewerSchedulerIsCreated() throws SchedulerException {
        stubJobConfiguration("typed_replace_job");
        JobScheduler oldScheduler = new JobScheduler(regCenter, "FOO", createJobConfiguration("typed_replace_job"));
        Scheduler oldQuartzScheduler = quartzSchedulersOf("typed_replace_job").get(0);
        JobScheduler newScheduler = new JobScheduler(regCenter, "FOO", createJobConfiguration("typed_replace_job"));
        try {
            // The replaced scheduler is shut down by the one which replaces it, the same as a scheduler of a job class is.
            assertTrue(oldQuartzScheduler.isShutdown());
            assertTrue(oldScheduler.getJobScheduleController().isShutdownStarted());
            assertFalse(newScheduler.getJobScheduleController().isShutdownStarted());
            assertFalse(newScheduler.getJobScheduleController().isSuperseded());
            assertSame(newScheduler.getJobScheduleController(), JobRegistry.getInstance().getJobScheduleController("typed_replace_job"));
        } finally {
            newScheduler.shutdown();
        }
    }
    
    @Test
    void assertReleaseListenersWhenSchedulerOfJobTypeFailsToStart() throws SchedulerException {
        stubJobConfiguration("typed_leak_job");
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        // The construction fails after its Quartz scheduler is created and registered, when it adds the cache data of the job.
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(regCenter).addCacheData("/typed_leak_job");
        assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, "FOO", createJobConfiguration("typed_leak_job"), Collections.singletonList(listener)));
        assertTrue(quartzSchedulersOf("typed_leak_job").isEmpty(), "The Quartz scheduler of the failed construction stays registered.");
        assertNull(JobRegistry.getInstance().getJobScheduleController("typed_leak_job"));
        // Nothing uses the listener any more, so it is released, and another job can bind it.
        assertThat(DistributeOnceListenerBinder.bind("other_typed_leak_job", Collections.<ElasticJobListener>singletonList(listener),
                new GuaranteeService(regCenter, "other_typed_leak_job")).size(), is(1));
        DistributeOnceListenerBinder.release("other_typed_leak_job", Collections.<ElasticJobListener>singletonList(listener));
    }
    
    @Test
    void assertKeepRestoredSchedulerWhenFailedSchedulerIsReplacedByAnotherFailedOne() throws SchedulerException {
        stubJobConfiguration("double_failure_job");
        AtomicBoolean creatingFailingNewer = new AtomicBoolean();
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            if (creatingFailingNewer.getAndSet(false)) {
                // A newer scheduler starts while the new one starts, and it fails at its first listener, so the scheduler which the new one replaces is restored.
                // The new one fails afterwards, and the scheduler which is registered then is not the one it replaced while it started.
                failNextWatch.set(true);
                assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("double_failure_job")));
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("double_failure_job"));
        creatingFailingNewer.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("double_failure_job")));
            // The old scheduler is the one which runs the job, so the failed ones do not shut it down.
            assertSame(oldScheduler.getJobScheduleController(), JobRegistry.getInstance().getJobScheduleController("double_failure_job"));
            assertFalse(oldScheduler.getJobScheduleController().isShutdownStarted());
            assertFalse(oldScheduler.getJobScheduleController().isSuperseded());
            assertThat(quartzSchedulersOf("double_failure_job").size(), is(1));
            assertTrue(hasRunningQuartzScheduler("double_failure_job"));
        } finally {
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertReportFailureToDiscardFailedSchedulerAsSuppressedOfStartFailure() {
        stubJobConfiguration("suppressed_job");
        AtomicBoolean failNextWatch = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        // The registry state of the failed scheduler is released as it is discarded, which fails.
        doThrow(new IllegalStateException("The cache cannot be evicted.")).when(regCenter).evictCacheData("/suppressed_job");
        IllegalStateException actual = assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("suppressed_job")));
        // The failure which made the start fail is the one which is reported, and the failure to discard the failed scheduler is attached to it.
        assertThat(actual.getMessage(), is("Registry center is unavailable."));
        assertThat(actual.getSuppressed().length, is(1));
        assertThat(actual.getSuppressed()[0].getMessage(), is("The cache cannot be evicted."));
        assertNull(JobRegistry.getInstance().getJobScheduleController("suppressed_job"));
    }
    
    @Test
    void assertKeepRestoredSchedulerWhenDeliveringRegistryStateToItFails() throws SchedulerException {
        stubJobConfiguration("replay_failure_job");
        String leaderPath = "/replay_failure_job/leader/election/instance";
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicBoolean newSchedulerFailed = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                newSchedulerFailed.set(true);
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        // The registry state is delivered to the restored scheduler by reading the leader, which fails once the new scheduler has failed.
        lenient().doAnswer(invocation -> {
            if (newSchedulerFailed.get()) {
                throw new RegException(new IllegalStateException("Registry center is unavailable."));
            }
            return null;
        }).when(regCenter).get(leaderPath);
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("replay_failure_job"));
        failNextWatch.set(true);
        try {
            IllegalStateException actual = assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("replay_failure_job")));
            // The failure to deliver the state is only logged, so the failure which made the start fail is the one which is reported, and the scheduler is kept.
            assertThat(actual.getMessage(), is("Registry center is unavailable."));
            assertThat(actual.getSuppressed().length, is(0));
            verify(regCenter, atLeastOnce()).get(leaderPath);
            assertSame(oldScheduler.getJobScheduleController(), JobRegistry.getInstance().getJobScheduleController("replay_failure_job"));
            assertFalse(oldScheduler.getJobScheduleController().isShutdownStarted());
            assertTrue(hasRunningQuartzScheduler("replay_failure_job"));
        } finally {
            newSchedulerFailed.set(false);
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertKeepRestoredSchedulerWhenTriggeringVetoedExecutionAgainFails() throws SchedulerException {
        stubJobConfiguration("trigger_again_job");
        AtomicBoolean failNextWatch = new AtomicBoolean();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("trigger_again_job"));
        JobScheduleController oldController = oldScheduler.getJobScheduleController();
        Scheduler quartzScheduler = (Scheduler) ReflectionUtils.getFieldValue(oldController, "scheduler");
        // An execution of the replaced scheduler is vetoed while the new one starts, and the replaced scheduler cannot trigger it again.
        oldController.markFireVetoed(false);
        Scheduler unavailableQuartzScheduler = mock(Scheduler.class);
        when(unavailableQuartzScheduler.isShutdown()).thenThrow(new SchedulerException("Quartz scheduler is unavailable."));
        ReflectionUtils.setFieldValue(oldController, "scheduler", unavailableQuartzScheduler);
        failNextWatch.set(true);
        try {
            IllegalStateException actual = assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("trigger_again_job")));
            // The failure to trigger the execution again is only logged, so the failure which made the start fail is the one which is reported.
            assertThat(actual.getMessage(), is("Registry center is unavailable."));
            assertThat(actual.getSuppressed().length, is(0));
            verify(unavailableQuartzScheduler, atLeastOnce()).isShutdown();
            assertFalse(((AtomicBoolean) ReflectionUtils.getFieldValue(oldController, "fireVetoed")).get());
            assertSame(oldController, JobRegistry.getInstance().getJobScheduleController("trigger_again_job"));
        } finally {
            ReflectionUtils.setFieldValue(oldController, "scheduler", quartzScheduler);
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertCreateNewSchedulerWhenReplacedSchedulerFailsToShutDown() {
        stubJobConfiguration("replaced_failure_job");
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("replaced_failure_job"));
        AtomicInteger shutdowns = new AtomicInteger();
        oldScheduler.getJobScheduleController().setOwnerShutdown(() -> {
            shutdowns.incrementAndGet();
            throw new IllegalStateException("The scheduler cannot be shut down.");
        });
        JobScheduler newScheduler = assertDoesNotThrow(() -> new JobScheduler(regCenter, fooJob, createJobConfiguration("replaced_failure_job")));
        try {
            // The failure to shut the replaced scheduler down is only logged, as the new scheduler runs the job anyway.
            assertThat(shutdowns.get(), is(1));
            assertSame(newScheduler.getJobScheduleController(), JobRegistry.getInstance().getJobScheduleController("replaced_failure_job"));
            assertFalse(newScheduler.getJobScheduleController().isSuperseded());
        } finally {
            newScheduler.shutdown();
            oldScheduler.shutdown();
        }
    }
    
    @Test
    void assertShutDownSchedulerWhichIsReplacedWhileItsStartIsOver() throws SchedulerException {
        stubJobConfiguration("late_replaced_job");
        AtomicBoolean creatingNewer = new AtomicBoolean();
        AtomicReference<JobScheduler> newer = new AtomicReference<>();
        // A newer scheduler registers while the scheduler removes the offline servers, which is after the last time it checks that it is the current one.
        lenient().doAnswer(invocation -> {
            if ("/late_replaced_job/instances".equals(invocation.getArgument(0)) && creatingNewer.compareAndSet(false, true)) {
                newer.set(new JobScheduler(regCenter, fooJob, createJobConfiguration("late_replaced_job")));
            }
            return Collections.emptyList();
        }).when(regCenter).getChildrenKeys(anyString());
        JobScheduler replaced = new JobScheduler(regCenter, fooJob, createJobConfiguration("late_replaced_job"));
        try {
            assertNotNull(newer.get());
            // The newer scheduler could not shut the scheduler down while it started, so it shuts itself down once its start is over, and the newer one runs the job.
            assertTrue(replaced.getJobScheduleController().isShutdownStarted());
            assertFalse(newer.get().getJobScheduleController().isShutdownStarted());
            assertSame(newer.get().getJobScheduleController(), JobRegistry.getInstance().getJobScheduleController("late_replaced_job"));
            assertThat(quartzSchedulersOf("late_replaced_job").size(), is(1));
            assertTrue(hasRunningQuartzScheduler("late_replaced_job"));
        } finally {
            if (null != newer.get()) {
                newer.get().shutdown();
            }
            replaced.shutdown();
        }
    }
    
    @Test
    void assertReportStartFailureWhenFailedSchedulerCannotBeShutDown() throws SchedulerException {
        stubJobConfiguration("failed_shutdown_job");
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(regCenter).addCacheData("/failed_shutdown_job");
        Scheduler quartzScheduler = mock(Scheduler.class);
        when(quartzScheduler.getContext()).thenReturn(new SchedulerContext());
        when(quartzScheduler.getListenerManager()).thenReturn(mock(ListenerManager.class));
        doThrow(new SchedulerException("Quartz scheduler cannot be shut down.")).when(quartzScheduler).shutdown(false);
        try (MockedConstruction<StdSchedulerFactory> ignored = mockConstruction(StdSchedulerFactory.class, (factory, context) -> when(factory.getScheduler()).thenReturn(quartzScheduler))) {
            IllegalStateException actual = assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("failed_shutdown_job")));
            // The failure to shut the failed scheduler down is only logged, so the failure which made the start fail is the one which is reported.
            assertThat(actual.getMessage(), is("Registry center is unavailable."));
            assertThat(actual.getSuppressed().length, is(0));
        }
        verify(quartzScheduler).shutdown(false);
    }
    
    @Test
    void assertReportConfigurationFailureWhenUnconfiguredQuartzSchedulerCannotBeShutDown() throws SchedulerException {
        stubJobConfiguration("config_shutdown_fail_job");
        Scheduler quartzScheduler = mock(Scheduler.class);
        SchedulerException configurationFailure = new SchedulerException("Quartz scheduler is unavailable.");
        when(quartzScheduler.getContext()).thenThrow(configurationFailure);
        doThrow(new SchedulerException("Quartz scheduler cannot be shut down.")).when(quartzScheduler).shutdown();
        try (MockedConstruction<StdSchedulerFactory> ignored = mockConstruction(StdSchedulerFactory.class, (factory, context) -> when(factory.getScheduler()).thenReturn(quartzScheduler))) {
            JobSystemException actual = assertThrows(JobSystemException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("config_shutdown_fail_job")));
            // The failure to shut the Quartz scheduler down is only logged, so the failure to configure it is the one which is reported.
            assertSame(configurationFailure, actual.getCause());
        }
        verify(quartzScheduler).shutdown();
    }
    
    @Test
    void assertKeepInstanceAndLeaderWhenQuartzSchedulerWhichIsShutDownHasNoScheduleControllerYet() throws SchedulerException {
        stubJobConfiguration("no_controller_job");
        Properties quartzProps = new Properties();
        quartzProps.put("org.quartz.threadPool.class", SimpleThreadPool.class.getName());
        quartzProps.put("org.quartz.threadPool.threadCount", "1");
        quartzProps.put("org.quartz.scheduler.instanceName", "no_controller_job_" + UUID.randomUUID());
        quartzProps.put("org.quartz.plugin.shutdownhook.class", JobShutdownHookPlugin.class.getName());
        quartzProps.put("org.quartz.plugin.shutdownhook.cleanShutdown", Boolean.TRUE.toString());
        Scheduler quartzScheduler = spy(new StdSchedulerFactory(quartzProps).getScheduler());
        List<Boolean> answersOfRegisteredCheck = new CopyOnWriteArrayList<>();
        // The Quartz scheduler fails to be configured after the scheduler has put its context, so it is shut down before the scheduler has a schedule controller.
        // The check which the shutdown plugin uses to tell whether the scheduler is registered for the job is recorded, to see what it answers.
        doAnswer(invocation -> {
            SchedulerContext context = quartzScheduler.getContext();
            BooleanSupplier isRegistered = (BooleanSupplier) context.get(JobShutdownHookPlugin.CURRENT_SCHEDULER_CONTEXT_KEY);
            context.put(JobShutdownHookPlugin.CURRENT_SCHEDULER_CONTEXT_KEY, (BooleanSupplier) () -> {
                boolean result = isRegistered.getAsBoolean();
                answersOfRegisteredCheck.add(result);
                return result;
            });
            throw new SchedulerException("Quartz scheduler is unavailable.");
        }).when(quartzScheduler).getListenerManager();
        try (MockedConstruction<StdSchedulerFactory> ignored = mockConstruction(StdSchedulerFactory.class, (factory, context) -> when(factory.getScheduler()).thenReturn(quartzScheduler))) {
            assertThrows(JobSystemException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("no_controller_job")));
        } finally {
            quartzScheduler.shutdown();
        }
        assertTrue(quartzScheduler.isShutdown());
        // A scheduler without a schedule controller is not registered for the job, so the shutdown plugin keeps the instance and the leader, which another scheduler may own.
        assertFalse(answersOfRegisteredCheck.isEmpty());
        assertFalse(answersOfRegisteredCheck.contains(true));
        verify(regCenter, never()).remove(anyString());
        verify(regCenter, never()).get("/no_controller_job/leader/election/instance");
    }
    
    @Test
    void assertNotReleaseResourcesAgainWhenShutdownStartsWhileRemoteShutdownWaitsForJobLock() throws SchedulerException, InterruptedException {
        stubJobConfiguration("remote_race_job");
        JobScheduler scheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("remote_race_job"));
        SchedulerListener remoteShutdownListener = findRemoteShutdownListener(quartzSchedulersOf("remote_race_job").get(0));
        Thread remoteShutdown = new Thread(remoteShutdownListener::schedulerShutdown, "remote-shutdown");
        try (JobRegistry.JobLock jobLock = JobRegistry.getInstance().acquireJobLock("remote_race_job")) {
            ReentrantLock lock = (ReentrantLock) ReflectionUtils.getFieldValue(jobLock, "lock");
            remoteShutdown.start();
            // The Quartz scheduler is shut down by others, and the scheduler is not shut down yet, so the resources are released, which waits for the job lock.
            Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> lock.hasQueuedThread(remoteShutdown));
            scheduler.shutdown();
        }
        remoteShutdown.join(10000L);
        assertFalse(remoteShutdown.isAlive());
        // The shutdown has released the resources while the remote shutdown waited, so the remote shutdown does not release them again.
        verify(regCenter, times(1)).removeConnStateListener("/remote_race_job");
    }
    
    @Test
    void assertNotReleaseResourcesWhenShutdownAfterLastFireStartsWhileRemoteShutdownWaitsForJobLock() throws SchedulerException, InterruptedException {
        stubJobConfiguration("remote_last_fire_job");
        JobScheduler scheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("remote_last_fire_job"));
        SchedulerListener remoteShutdownListener = findRemoteShutdownListener(quartzSchedulersOf("remote_last_fire_job").get(0));
        Thread remoteShutdown = new Thread(remoteShutdownListener::schedulerShutdown, "remote-shutdown");
        try (JobRegistry.JobLock jobLock = JobRegistry.getInstance().acquireJobLock("remote_last_fire_job")) {
            ReentrantLock lock = (ReentrantLock) ReflectionUtils.getFieldValue(jobLock, "lock");
            remoteShutdown.start();
            // The Quartz scheduler is shut down by others, and the scheduler is not shutting down yet, so the resources are released, which waits for the job lock.
            Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> lock.hasQueuedThread(remoteShutdown));
            // The scheduler starts to shut down after its last fire meanwhile, and the shutdown which follows releases the resources.
            ReflectionUtils.setFieldValue(scheduler, "shuttingDownAfterLastFire", true);
        }
        remoteShutdown.join(10000L);
        assertFalse(remoteShutdown.isAlive());
        verify(regCenter, never()).removeConnStateListener("/remote_last_fire_job");
        scheduler.shutdown();
        verify(regCenter, times(1)).removeConnStateListener("/remote_last_fire_job");
    }
    
    @Test
    void assertNotShutDownStartingSchedulerWhenSchedulerCreatedMeanwhileFailsToStart() throws SchedulerException {
        stubJobConfiguration("starting_job");
        AtomicBoolean armed = new AtomicBoolean(true);
        AtomicBoolean failNextWatch = new AtomicBoolean();
        AtomicInteger shutdownsOfStarting = new AtomicInteger();
        doAnswer(invocation -> {
            if (failNextWatch.getAndSet(false)) {
                throw new IllegalStateException("Registry center is unavailable.");
            }
            if (armed.getAndSet(false)) {
                // A newer scheduler is created from a callback of the registry center while the first one starts, and the newer one fails to start.
                JobRegistry.getInstance().getJobScheduleController("starting_job").setOwnerShutdown(shutdownsOfStarting::incrementAndGet);
                failNextWatch.set(true);
                assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("starting_job")));
            }
            return null;
        }).when(regCenter).watch(anyString(), any(), any());
        assertThrows(JobSystemException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("starting_job")));
        // The scheduler which was starting cannot be shut down by the scheduler which replaced it, as its own start is not over, so it is not.
        assertThat(shutdownsOfStarting.get(), is(0));
        assertNull(JobRegistry.getInstance().getJobScheduleController("starting_job"));
        assertFalse(hasRunningQuartzScheduler("starting_job"));
    }
    
    private SchedulerListener findRemoteShutdownListener(final Scheduler quartzScheduler) throws SchedulerException {
        for (SchedulerListener each : quartzScheduler.getListenerManager().getSchedulerListeners()) {
            if (JobScheduler.class == each.getClass().getEnclosingClass()) {
                return each;
            }
        }
        throw new AssertionError("The scheduler listener of the job scheduler is not found.");
    }
    
    private JobConfiguration createJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).jobListenerTypes("DISTRIBUTE").build();
    }
    
    // The nodes of a job are kept in the returned map, which the reads of the scheduler see, so a node removed or written in a window is seen by the reads after it.
    private Map<String, String> stubNodesOfJob(final String jobName, final JobConfiguration jobConfiguration) {
        // The reconcile thread of the scheduler reads the nodes while a test writes them, so the map is safe for concurrent use.
        Map<String, String> result = new ConcurrentHashMap<>();
        result.put("/" + jobName, "");
        result.put("/" + jobName + "/config", YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfiguration)));
        lenient().when(regCenter.isExisted(anyString())).thenAnswer(invocation -> result.containsKey(invocation.getArgument(0)));
        lenient().when(regCenter.get(anyString())).thenAnswer(invocation -> result.get(invocation.getArgument(0)));
        lenient().when(regCenter.getDirectly(anyString())).thenAnswer(invocation -> result.get(invocation.getArgument(0)));
        lenient().when(regCenter.compareAndSet(anyString(), any(), any())).thenReturn(true);
        lenient().doAnswer(invocation -> {
            result.remove(invocation.getArgument(0));
            return null;
        }).when(regCenter).remove(anyString());
        return result;
    }
    
    // A job scheduler loads the job configuration from the registry center, which the mock does not keep.
    private void stubJobConfiguration(final String jobName) {
        lenient().when(regCenter.get("/" + jobName + "/config")).thenReturn(YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(createJobConfiguration(jobName))));
        // The server status is written by compare-and-set, which succeeds unless a test stubs a conflict.
        lenient().when(regCenter.compareAndSet(anyString(), any(), any())).thenReturn(true);
    }
    
    // Each scheduler of a job has its own Quartz scheduler, whose name starts with the job name.
    private boolean hasRunningQuartzScheduler(final String jobName) throws SchedulerException {
        for (Scheduler each : quartzSchedulersOf(jobName)) {
            if (!each.isShutdown()) {
                return true;
            }
        }
        return false;
    }
    
    private List<Scheduler> quartzSchedulersOf(final String jobName) throws SchedulerException {
        List<Scheduler> result = new ArrayList<>();
        for (Scheduler each : SchedulerRepository.getInstance().lookupAll()) {
            if (each.getSchedulerName().startsWith(jobName + "_")) {
                result.add(each);
            }
        }
        return result;
    }
    
    private boolean hasThreadGroupOfQuartzScheduler(final String jobName) {
        ThreadGroup parent = Thread.currentThread().getThreadGroup();
        ThreadGroup[] threadGroups = new ThreadGroup[parent.activeGroupCount() + 1];
        int count = parent.enumerate(threadGroups);
        return Arrays.stream(threadGroups, 0, count).anyMatch(each -> each.getName().startsWith("QuartzScheduler:" + jobName + "_"));
    }
    
    // A job configuration which is saved in the registry center is kept by the job scheduler instead of the one it is created with, unless that one overwrites it.
    private void stubStoredJobConfiguration(final JobConfiguration storedJobConfig) {
        String configPath = "/" + storedJobConfig.getJobName() + "/config";
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(storedJobConfig));
        lenient().when(regCenter.isExisted(configPath)).thenReturn(true);
        lenient().when(regCenter.getDirectly(configPath)).thenReturn(yaml);
        lenient().when(regCenter.get(configPath)).thenReturn(yaml);
        // The server status is written by compare-and-set, which succeeds unless a test stubs a conflict.
        lenient().when(regCenter.compareAndSet(anyString(), any(), any())).thenReturn(true);
    }
}
