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
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.Scheduler;
import org.quartz.SchedulerContext;
import org.quartz.SchedulerException;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
    }
    
    @Test
    void assertShutdownRemovesShutdownHook() throws SchedulerException {
        when(scheduler.getSchedulerName()).thenReturn("test_job_shutdown_hook_plugin");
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
        when(scheduler.getSchedulerName()).thenReturn("test_job_shutdown_hook_plugin_twice");
        JobShutdownHookPlugin plugin = new JobShutdownHookPlugin();
        plugin.initialize("shutdownhook", scheduler, null);
        plugin.shutdown();
        assertDoesNotThrow(plugin::shutdown);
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
        when(scheduler.getContext()).thenReturn(new SchedulerContext());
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
    void assertShutdownRemovesInstanceWhenSchedulerContextIsNotAvailable() throws SchedulerException {
        registerJob(true);
        when(scheduler.getContext()).thenThrow(new SchedulerException("The scheduler has been shut down."));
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
    
    private void registerJob(final boolean withJobInstance) {
        JobRegistry.getInstance().registerRegistryCenter(JOB_NAME, regCenter);
        if (withJobInstance) {
            JobRegistry.getInstance().addJobInstance(JOB_NAME, new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
            when(regCenter.isExisted(INSTANCE_PATH)).thenReturn(true);
            lenient().when(regCenter.isExisted("/" + JOB_NAME)).thenReturn(true);
        }
    }
    
    private SchedulerContext createSchedulerContext() {
        SchedulerContext result = new SchedulerContext();
        result.put(JobShutdownHookPlugin.EXECUTOR_CONTEXT_KEY, executor);
        return result;
    }
    
    private JobShutdownHookPlugin createPlugin() throws SchedulerException {
        when(scheduler.getSchedulerName()).thenReturn(JOB_NAME);
        JobShutdownHookPlugin result = new JobShutdownHookPlugin();
        result.initialize("shutdownhook", scheduler, null);
        return result;
    }
}
