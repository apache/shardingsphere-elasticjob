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

import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.Scheduler;
import org.quartz.SchedulerContext;
import org.quartz.SchedulerException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobShutdownHookPluginTest {
    
    @Mock
    private Scheduler scheduler;
    
    @Test
    void assertShutdownRemovesShutdownHook() throws SchedulerException {
        when(scheduler.getSchedulerName()).thenReturn("test_job_shutdown_hook_plugin");
        when(scheduler.getContext()).thenReturn(new SchedulerContext());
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
        when(scheduler.getContext()).thenReturn(new SchedulerContext());
        JobShutdownHookPlugin plugin = new JobShutdownHookPlugin();
        plugin.initialize("shutdownhook", scheduler, null);
        plugin.shutdown();
        assertDoesNotThrow(plugin::shutdown);
    }
}
