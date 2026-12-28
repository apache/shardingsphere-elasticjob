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

import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.Scheduler;
import org.quartz.SchedulerContext;
import org.quartz.SchedulerException;

import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobShutdownHookPluginTest {
    
    private static final String JOB_NAME = "test_job_shutdown_hook_plugin_graceful_shutdown";
    
    private static final String INSTANCE_PATH = "/" + JOB_NAME + "/instances/127.0.0.1@-@0";
    
    private static final String GRACEFUL_SHUTDOWN_PATH = "/" + JOB_NAME + "/graceful-shutdown/127.0.0.1@-@0";
    
    @Mock
    private Scheduler scheduler;
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private ElasticJobExecutor executor;
    
    private final List<Thread> shutdownHooks = new LinkedList<>();
    
    private final List<String> jobNames = new LinkedList<>();
    
    @AfterEach
    void tearDown() {
        shutdownHooks.forEach(Runtime.getRuntime()::removeShutdownHook);
        jobNames.forEach(each -> JobRegistry.getInstance().shutdown(each));
    }
    
    @Test
    void assertShutdownRemovesShutdownHook() throws SchedulerException {
        SchedulerContext context = new SchedulerContext();
        context.put(JobShutdownHookPlugin.JOB_NAME_CONTEXT_KEY, "test_job_shutdown_hook_plugin");
        when(scheduler.getContext()).thenReturn(context);
        JobShutdownHookPlugin plugin = new JobShutdownHookPlugin();
        plugin.initialize("shutdownhook", scheduler, null);
        Thread shutdownHook = (Thread) ReflectionUtils.getFieldValue(plugin, "shutdownHook");
        try {
            assertThrows(IllegalArgumentException.class, () -> Runtime.getRuntime().addShutdownHook(shutdownHook));
            plugin.shutdown();
            assertDoesNotThrow(() -> Runtime.getRuntime().addShutdownHook(shutdownHook));
        } finally {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        }
    }
    
    @Test
    void assertShutdownTwice() throws SchedulerException {
        SchedulerContext context = new SchedulerContext();
        context.put(JobShutdownHookPlugin.JOB_NAME_CONTEXT_KEY, "test_job_shutdown_hook_plugin_twice");
        when(scheduler.getContext()).thenReturn(context);
        JobShutdownHookPlugin plugin = new JobShutdownHookPlugin();
        plugin.initialize("shutdownhook", scheduler, null);
        plugin.shutdown();
        assertDoesNotThrow(plugin::shutdown);
    }
    
    @Test
    void assertShutdownKeepsInstanceAndLeaderOfAnotherSchedulerOfJob() throws SchedulerException {
        SchedulerContext context = new SchedulerContext();
        context.put(JobShutdownHookPlugin.JOB_NAME_CONTEXT_KEY, "test_job_shutdown_hook_plugin_not_current");
        // Another scheduler of the job has been created after this one, so this one does not own the instance and the leader any more.
        context.put(JobShutdownHookPlugin.CURRENT_SCHEDULER_CONTEXT_KEY, (BooleanSupplier) () -> false);
        context.put(JobShutdownHookPlugin.REG_CENTER_CONTEXT_KEY, regCenter);
        when(scheduler.getContext()).thenReturn(context);
        JobShutdownHookPlugin plugin = new JobShutdownHookPlugin();
        plugin.initialize("shutdownhook", scheduler, null);
        plugin.shutdown();
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertShutdownKeepsInstanceWhenJobNameIsMissing() throws SchedulerException {
        when(scheduler.getContext()).thenReturn(new SchedulerContext());
        JobShutdownHookPlugin plugin = new JobShutdownHookPlugin();
        plugin.initialize("shutdownhook", scheduler, null);
        plugin.shutdown();
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertShutdownRemovesLeaderAndInstanceOfCurrentScheduler() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_remove";
        registerJob(jobName);
        when(regCenter.get(getLeaderPath(jobName))).thenReturn("127.0.0.1@-@0");
        when(regCenter.isExisted(getLeaderPath(jobName))).thenReturn(true);
        when(regCenter.isExisted(getInstancePath(jobName))).thenReturn(true);
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> true, true));
        createPlugin().shutdown();
        InOrder inOrder = inOrder(regCenter);
        inOrder.verify(regCenter).remove(getLeaderPath(jobName));
        inOrder.verify(regCenter).remove(getInstancePath(jobName));
    }
    
    @Test
    void assertShutdownKeepsLeaderOfAnotherInstance() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_not_leader";
        registerJob(jobName);
        when(regCenter.get(getLeaderPath(jobName))).thenReturn("127.0.0.1@-@1");
        when(regCenter.isExisted(getInstancePath(jobName))).thenReturn(true);
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> true, true));
        createPlugin().shutdown();
        verify(regCenter).remove(getInstancePath(jobName));
        verify(regCenter, never()).remove(getLeaderPath(jobName));
    }
    
    @Test
    void assertShutdownKeepsInstanceAndLeaderWhenSchedulerIsReplacedBeforeLeaderIsChecked() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_replaced_before_leader_check";
        registerJob(jobName);
        // Another scheduler of the job is created after the registry center of this one is found, so the leader is not even read.
        when(scheduler.getContext()).thenReturn(createContext(jobName, isCurrentForFirstChecks(1), true));
        createPlugin().shutdown();
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertShutdownKeepsInstanceAndLeaderWhenSchedulerIsReplacedWhileLeaderIsChecked() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_replaced_while_leader_check";
        registerJob(jobName);
        // The registry center can notify a listener which creates a new scheduler of the job, while the leader is read.
        when(regCenter.get(getLeaderPath(jobName))).thenReturn("127.0.0.1@-@0");
        when(scheduler.getContext()).thenReturn(createContext(jobName, isCurrentForFirstChecks(2), true));
        createPlugin().shutdown();
        verify(regCenter).get(getLeaderPath(jobName));
        verifyNoMoreInteractions(regCenter);
    }
    
    @Test
    void assertShutdownKeepsInstanceWhenSchedulerIsReplacedWhileLeaderIsRemoved() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_replaced_while_leader_removal";
        registerJob(jobName);
        when(regCenter.get(getLeaderPath(jobName))).thenReturn("127.0.0.1@-@0");
        when(regCenter.isExisted(getLeaderPath(jobName))).thenReturn(true);
        when(scheduler.getContext()).thenReturn(createContext(jobName, isCurrentForFirstChecks(3), true));
        createPlugin().shutdown();
        verify(regCenter).remove(getLeaderPath(jobName));
        verify(regCenter, never()).remove(getInstancePath(jobName));
    }
    
    @Test
    void assertShutdownDoesNotUseRegistryCenterWhichIsNotKnown() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_without_registry_center";
        registerJob(jobName);
        AtomicInteger checks = new AtomicInteger();
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> {
            checks.incrementAndGet();
            return true;
        }, false));
        JobShutdownHookPlugin plugin = createPlugin();
        assertDoesNotThrow(plugin::shutdown);
        // Only the ownership is checked, which is the check before the registry center is looked up.
        assertThat(checks.get(), is(1));
    }
    
    @Test
    void assertShutdownDoesNotFailWhenRegistryCenterFails() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_registry_center_failure";
        registerJob(jobName);
        when(regCenter.get(getLeaderPath(jobName))).thenThrow(new RegException(new IllegalStateException("Registry center is unavailable.")));
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> true, true));
        JobShutdownHookPlugin plugin = createPlugin();
        // Quartz stops shutting the scheduler down if its plugin fails, so the failure is only logged.
        assertDoesNotThrow(plugin::shutdown);
        verify(regCenter).get(getLeaderPath(jobName));
    }
    
    @Test
    void assertShutdownRemovesInstanceWhenLeaderCannotBeRemoved() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_leader_removal_failure";
        registerJob(jobName);
        when(regCenter.get(getLeaderPath(jobName))).thenReturn("127.0.0.1@-@0");
        when(regCenter.isExisted(getLeaderPath(jobName))).thenReturn(true);
        when(regCenter.isExisted(getInstancePath(jobName))).thenReturn(true);
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(regCenter).remove(getLeaderPath(jobName));
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> true, true));
        JobShutdownHookPlugin plugin = createPlugin();
        assertDoesNotThrow(plugin::shutdown);
        // The instance which is left behind stays registered while the JVM is alive, and the others assign sharding items to it, so it is removed although the leader is not.
        verify(regCenter).remove(getInstancePath(jobName));
    }
    
    @Test
    void assertShutdownRemovesInstanceWhenLeaderCannotBeChecked() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_leader_check_failure";
        registerJob(jobName);
        when(regCenter.get(getLeaderPath(jobName))).thenThrow(new RegException(new IllegalStateException("Registry center is unavailable.")));
        when(regCenter.isExisted(getInstancePath(jobName))).thenReturn(true);
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> true, true));
        JobShutdownHookPlugin plugin = createPlugin();
        assertDoesNotThrow(plugin::shutdown);
        verify(regCenter, never()).remove(getLeaderPath(jobName));
        verify(regCenter).remove(getInstancePath(jobName));
    }
    
    @Test
    void assertShutdownDoesNotFailWhenInstanceCannotBeRemoved() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_instance_removal_failure";
        registerJob(jobName);
        when(regCenter.get(getLeaderPath(jobName))).thenReturn("127.0.0.1@-@0");
        when(regCenter.isExisted(getLeaderPath(jobName))).thenReturn(true);
        when(regCenter.isExisted(getInstancePath(jobName))).thenReturn(true);
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(regCenter).remove(getInstancePath(jobName));
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> true, true));
        JobShutdownHookPlugin plugin = createPlugin();
        // Quartz stops shutting the scheduler down if its plugin fails, so the failure is only logged.
        assertDoesNotThrow(plugin::shutdown);
        verify(regCenter).remove(getLeaderPath(jobName));
    }
    
    @Test
    void assertShutdownUsesRegistryCenterOfJobRegistryWhenContextHasNone() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_registered_registry_center";
        registerJob(jobName);
        CoordinatorRegistryCenter registeredRegCenter = mock(CoordinatorRegistryCenter.class);
        JobRegistry.getInstance().registerRegistryCenter(jobName, registeredRegCenter);
        when(registeredRegCenter.get(getLeaderPath(jobName))).thenReturn("127.0.0.1@-@1");
        when(registeredRegCenter.isExisted(getInstancePath(jobName))).thenReturn(true);
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> true, false));
        createPlugin().shutdown();
        verify(registeredRegCenter).remove(getInstancePath(jobName));
    }
    
    @Test
    void assertShutdownUsesRegistryCenterOfJobRegistryWhenContextIsNotAvailable() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_context_failure";
        registerJob(jobName);
        CoordinatorRegistryCenter registeredRegCenter = mock(CoordinatorRegistryCenter.class);
        JobRegistry.getInstance().registerRegistryCenter(jobName, registeredRegCenter);
        when(registeredRegCenter.get(getLeaderPath(jobName))).thenReturn("127.0.0.1@-@1");
        when(registeredRegCenter.isExisted(getInstancePath(jobName))).thenReturn(true);
        SchedulerContext context = createContext(jobName, () -> true, true);
        // The context is read for the name of the job, for the ownership, and then for the registry center, which fails, and then again for the executor and for the ownership.
        when(scheduler.getContext()).thenReturn(context, context).thenThrow(new SchedulerException("The scheduler context is not available.")).thenReturn(context);
        createPlugin().shutdown();
        verify(registeredRegCenter).remove(getInstancePath(jobName));
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertShutdownKeepsInstanceAndLeaderWhenContextIsNotAvailableForJobName() throws SchedulerException {
        when(scheduler.getContext()).thenThrow(new SchedulerException("The scheduler context is not available."));
        JobShutdownHookPlugin plugin = createPlugin();
        Thread shutdownHook = (Thread) ReflectionUtils.getFieldValue(plugin, "shutdownHook");
        assertThrows(IllegalArgumentException.class, () -> Runtime.getRuntime().addShutdownHook(shutdownHook));
        assertDoesNotThrow(plugin::shutdown);
        assertDoesNotThrow(() -> Runtime.getRuntime().addShutdownHook(shutdownHook));
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertShutdownKeepsInstanceAndLeaderWhenContextIsNotAvailableForOwnership() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_ownership_failure";
        registerJob(jobName);
        // The ownership cannot be told, so the scheduler fails closed, as if another scheduler of the job owned the instance and the leader.
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> true, true)).thenThrow(new SchedulerException("The scheduler context is not available."));
        assertDoesNotThrow(createPlugin()::shutdown);
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertShutdownHookDoesNothingWithoutJobName() throws SchedulerException {
        when(scheduler.getContext()).thenReturn(new SchedulerContext());
        JobShutdownHookPlugin plugin = createPlugin();
        Thread shutdownHook = (Thread) ReflectionUtils.getFieldValue(plugin, "shutdownHook");
        assertDoesNotThrow(shutdownHook::run);
    }
    
    @Test
    void assertShutdownHookShutsDownScheduleControllerOfJob() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_hook";
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        registerJob(jobName, jobScheduleController);
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> true, true));
        JobShutdownHookPlugin plugin = createPlugin();
        plugin.setCleanShutdown(false);
        Thread shutdownHook = (Thread) ReflectionUtils.getFieldValue(plugin, "shutdownHook");
        shutdownHook.run();
        verify(jobScheduleController).shutdown(false);
    }
    
    @Test
    void assertShutdownRemovesInstanceWhenJvmIsShuttingDownAndShutdownHookCannotBeRemoved() throws SchedulerException {
        String jobName = "test_job_shutdown_hook_plugin_jvm_shutting_down";
        registerJob(jobName);
        when(regCenter.get(getLeaderPath(jobName))).thenReturn("127.0.0.1@-@1");
        when(regCenter.isExisted(getInstancePath(jobName))).thenReturn(true);
        when(scheduler.getContext()).thenReturn(createContext(jobName, () -> true, true));
        Runtime runtime = mock(Runtime.class);
        doThrow(new IllegalStateException("Shutdown in progress")).when(runtime).removeShutdownHook(any(Thread.class));
        try (MockedStatic<Runtime> mockedRuntime = mockStatic(Runtime.class)) {
            mockedRuntime.when(Runtime::getRuntime).thenReturn(runtime);
            JobShutdownHookPlugin plugin = createPlugin();
            // The JVM is shutting down, so the shutdown hook cannot be removed any more, which does not keep the instance from being removed.
            assertDoesNotThrow(plugin::shutdown);
            verify(runtime).removeShutdownHook((Thread) ReflectionUtils.getFieldValue(plugin, "shutdownHook"));
        }
        verify(regCenter).remove(getInstancePath(jobName));
    }
    
    @Test
    void assertShutdownDoesNotPersistGracefulShutdownOfSchedulerWhichIsNotCurrent() throws SchedulerException {
        registerJob(JOB_NAME);
        SchedulerContext context = createContext(JOB_NAME, () -> false, true);
        context.put(JobShutdownHookPlugin.EXECUTOR_CONTEXT_KEY, executor);
        when(scheduler.getContext()).thenReturn(context);
        createPlugin().shutdown();
        // Another scheduler of the job owns the job instance, which is online. This scheduler neither writes the node, nor reads the sharding items which its executor
        // still processes, as that keeps the executor from starting any more sharding item.
        verifyNoInteractions(regCenter, executor);
    }
    
    @Test
    void assertShutdownPersistsGracefulShutdownBeforeRemovingInstance() throws SchedulerException {
        registerJob(true);
        when(executor.getProcessingItems()).thenReturn(Arrays.asList(0, 2));
        when(scheduler.getContext()).thenReturn(createSchedulerContext());
        createPlugin().shutdown();
        InOrder inOrder = inOrder(regCenter);
        inOrder.verify(regCenter).persistEphemeral(GRACEFUL_SHUTDOWN_PATH, "0,2");
        inOrder.verify(regCenter).remove(INSTANCE_PATH);
    }
    
    @Test
    void assertShutdownDoesNotPersistGracefulShutdownWhenRegistryCenterIsUnavailable() throws SchedulerException {
        registerJob(true);
        // The sharding items are executing, so that the node would be written if the registry center were available.
        lenient().when(executor.getProcessingItems()).thenReturn(Arrays.asList(0, 2));
        lenient().when(scheduler.getContext()).thenReturn(createSchedulerContext());
        JobRegistry.getInstance().markRegistryCenterUnavailable(JOB_NAME);
        createPlugin().shutdown();
        verify(regCenter, never()).persistEphemeral(anyString(), anyString());
        verify(regCenter).remove(INSTANCE_PATH);
    }
    
    @Test
    void assertShutdownPersistsGracefulShutdownWhenRegistryCenterIsReconnected() throws SchedulerException {
        registerJob(true);
        JobRegistry.getInstance().markRegistryCenterUnavailable(JOB_NAME);
        JobRegistry.getInstance().beginRegistryCenterRestoration(JOB_NAME).run();
        when(executor.getProcessingItems()).thenReturn(Arrays.asList(1));
        when(scheduler.getContext()).thenReturn(createSchedulerContext());
        createPlugin().shutdown();
        verify(regCenter).persistEphemeral(GRACEFUL_SHUTDOWN_PATH, "1");
        verify(regCenter).remove(INSTANCE_PATH);
    }
    
    @Test
    void assertShutdownDoesNotPersistGracefulShutdownWhenDataOfJobIsRemoved() throws SchedulerException {
        registerJob(true);
        // The job is removed from the registry center, and writing the node would leave a job without configuration behind.
        lenient().when(regCenter.isExisted("/" + JOB_NAME)).thenReturn(false);
        when(executor.getProcessingItems()).thenReturn(Arrays.asList(0, 2));
        when(scheduler.getContext()).thenReturn(createSchedulerContext());
        createPlugin().shutdown();
        verify(regCenter, never()).persistEphemeral(anyString(), anyString());
        verify(regCenter).remove(INSTANCE_PATH);
    }
    
    @Test
    void assertShutdownDoesNotPersistGracefulShutdownWithoutExecutor() throws SchedulerException {
        registerJob(true);
        when(scheduler.getContext()).thenReturn(createContext(JOB_NAME, () -> true, false));
        createPlugin().shutdown();
        verify(regCenter, never()).persistEphemeral(anyString(), anyString());
        verify(regCenter).remove(INSTANCE_PATH);
    }
    
    @Test
    void assertShutdownDoesNotPersistGracefulShutdownWithoutJobInstance() throws SchedulerException {
        registerJob(false);
        lenient().when(executor.getProcessingItems()).thenReturn(Arrays.asList(0, 2));
        lenient().when(scheduler.getContext()).thenReturn(createSchedulerContext());
        assertDoesNotThrow(() -> createPlugin().shutdown());
        verify(regCenter, never()).persistEphemeral(anyString(), anyString());
    }
    
    @Test
    void assertShutdownRemovesInstanceWhenExecutorCannotBeReadFromSchedulerContext() throws SchedulerException {
        registerJob(true);
        SchedulerContext context = createSchedulerContext();
        // The context is read for the name of the job, for the ownership and for the registry center, and then for the executor, which fails.
        when(scheduler.getContext()).thenReturn(context, context, context).thenThrow(new SchedulerException("The scheduler has been shut down.")).thenReturn(context);
        createPlugin().shutdown();
        verify(regCenter, never()).persistEphemeral(anyString(), anyString());
        verify(regCenter).remove(INSTANCE_PATH);
    }
    
    @Test
    void assertShutdownRemovesInstanceWhenPersistingGracefulShutdownFails() throws SchedulerException {
        registerJob(true);
        when(executor.getProcessingItems()).thenReturn(Arrays.asList(0, 2));
        when(scheduler.getContext()).thenReturn(createSchedulerContext());
        doThrow(new IllegalStateException("The registry center cannot be reached.")).when(regCenter).persistEphemeral(GRACEFUL_SHUTDOWN_PATH, "0,2");
        createPlugin().shutdown();
        verify(regCenter).remove(INSTANCE_PATH);
    }
    
    private void registerJob(final String jobName) {
        registerJob(jobName, mock(JobScheduleController.class));
    }
    
    private void registerJob(final String jobName, final JobScheduleController jobScheduleController) {
        jobNames.add(jobName);
        JobRegistry.getInstance().addJobInstance(jobName, new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob(jobName, jobScheduleController);
    }
    
    private void registerJob(final boolean withJobInstance) {
        jobNames.add(JOB_NAME);
        JobRegistry.getInstance().registerRegistryCenter(JOB_NAME, regCenter);
        if (withJobInstance) {
            JobRegistry.getInstance().addJobInstance(JOB_NAME, new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
            when(regCenter.isExisted(INSTANCE_PATH)).thenReturn(true);
            lenient().when(regCenter.isExisted("/" + JOB_NAME)).thenReturn(true);
        }
    }
    
    private SchedulerContext createContext(final String jobName, final BooleanSupplier isCurrentScheduler, final boolean withRegCenter) {
        SchedulerContext result = new SchedulerContext();
        result.put(JobShutdownHookPlugin.JOB_NAME_CONTEXT_KEY, jobName);
        result.put(JobShutdownHookPlugin.CURRENT_SCHEDULER_CONTEXT_KEY, isCurrentScheduler);
        if (withRegCenter) {
            result.put(JobShutdownHookPlugin.REG_CENTER_CONTEXT_KEY, regCenter);
        }
        return result;
    }
    
    private SchedulerContext createSchedulerContext() {
        SchedulerContext result = createContext(JOB_NAME, () -> true, false);
        result.put(JobShutdownHookPlugin.EXECUTOR_CONTEXT_KEY, executor);
        return result;
    }
    
    // The scheduler is the current one of the job for the first checks of the ownership, and another scheduler of the job replaces it afterwards.
    private BooleanSupplier isCurrentForFirstChecks(final int checks) {
        AtomicInteger count = new AtomicInteger();
        return () -> count.incrementAndGet() <= checks;
    }
    
    private JobShutdownHookPlugin createPlugin() throws SchedulerException {
        JobShutdownHookPlugin result = new JobShutdownHookPlugin();
        result.initialize("shutdownhook", scheduler, null);
        shutdownHooks.add((Thread) ReflectionUtils.getFieldValue(result, "shutdownHook"));
        return result;
    }
    
    private String getLeaderPath(final String jobName) {
        return "/" + jobName + "/leader/election/instance";
    }
    
    private String getInstancePath(final String jobName) {
        return "/" + jobName + "/instances/127.0.0.1@-@0";
    }
}
