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
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DependencyListenerManagerTest {
    
    private final Map<String, String> registry = new ConcurrentHashMap<>();
    
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        regCenter = mock(CoordinatorRegistryCenter.class);
        when(regCenter.get(anyString())).thenAnswer(invocation -> registry.get(invocation.getArgument(0)));
        when(regCenter.getDirectly(anyString())).thenAnswer(invocation -> registry.get(invocation.getArgument(0)));
        when(regCenter.isExisted(anyString())).thenAnswer(invocation -> isExisted(invocation.getArgument(0)));
        when(regCenter.getChildrenKeys(anyString())).thenAnswer(invocation -> getChildrenKeys(invocation.getArgument(0)));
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
    
    private boolean isExisted(final String path) {
        return registry.keySet().stream().anyMatch(each -> each.equals(path) || each.startsWith(path + "/"));
    }
    
    private List<String> getChildrenKeys(final String path) {
        String prefix = path + "/";
        return registry.keySet().stream().filter(each -> each.startsWith(prefix)).map(each -> each.substring(prefix.length()).split("/")[0])
                .distinct().collect(Collectors.toList());
    }
    
    private void persistConfig(final JobConfiguration jobConfig) {
        registry.put(new JobNodePath(jobConfig.getJobName()).getConfigNodePath(), YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
    }
    
    @Test
    void assertDownstreamJobIsRegisteredWithUpstreamJobWhenItIsSetUpAfterwards() {
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, "downstream_job");
        downstream.synchronizeUpstreamJobs();
        String marker = "/upstream_job/" + DependencyNode.getDownstreamNode("downstream_job");
        // The upstream job is not set up yet, so the marker is not written, which would create its root node.
        assertFalse(registry.containsKey(marker));
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        // The next synchronization registers the downstream job with the upstream job which has been set up afterwards.
        downstream.synchronizeUpstreamJobs();
        assertThat(registry.get(marker), is("downstream_job"));
    }
    
    @Test
    void assertUpstreamJobsAreKeptWhileConfigurationCannotBeRead() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, "downstream_job");
        downstream.synchronizeUpstreamJobs();
        String marker = "/upstream_job/" + DependencyNode.getDownstreamNode("downstream_job");
        assertThat(registry.get(marker), is("downstream_job"));
        // A registry center which is disconnected reads the configuration as missing. The upstream jobs are unknown then, so the registration is kept.
        String configPath = new JobNodePath("downstream_job").getConfigNodePath();
        String config = registry.remove(configPath);
        downstream.synchronizeUpstreamJobs();
        assertThat(registry.get(marker), is("downstream_job"));
        registry.put(configPath, config);
        downstream.synchronizeUpstreamJobs();
        assertThat(registry.get(marker), is("downstream_job"));
    }
    
    private ScheduledFuture<?> getUpstreamSynchronization(final DependencyListenerManager manager) throws ReflectiveOperationException {
        Field field = DependencyListenerManager.class.getDeclaredField("upstreamSynchronization");
        field.setAccessible(true);
        return (ScheduledFuture<?>) field.get(manager);
    }
    
    @Test
    void assertUpstreamSynchronizationIsScheduledWhileConfigurationCannotBeReadAtStart() throws ReflectiveOperationException {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        String configPath = new JobNodePath("downstream_job").getConfigNodePath();
        // A registry center which is disconnected reads the configuration as missing, so the upstream jobs are not known when the job starts.
        String config = registry.remove(configPath);
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor("downstream_job");
        try {
            DependencyListenerManager downstream = new DependencyListenerManager(regCenter, "downstream_job");
            downstream.start();
            assertNotNull(getUpstreamSynchronization(downstream));
            registry.put(configPath, config);
            // The synchronization which is scheduled registers the job with the upstream job once the configuration can be read.
            downstream.synchronizeUpstreamJobs();
            assertThat(registry.get("/upstream_job/" + DependencyNode.getDownstreamNode("downstream_job")), is("downstream_job"));
        } finally {
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor("downstream_job");
        }
    }
    
    @Test
    void assertUpstreamSynchronizationIsCancelledWhenNoUpstreamJobIsLeft() throws ReflectiveOperationException {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor("downstream_job");
        try {
            DependencyListenerManager downstream = new DependencyListenerManager(regCenter, "downstream_job");
            downstream.start();
            ScheduledFuture<?> synchronization = getUpstreamSynchronization(downstream);
            assertNotNull(synchronization);
            persistConfig(JobConfiguration.newBuilder("downstream_job", 1).build());
            downstream.synchronizeUpstreamJobs();
            assertNull(getUpstreamSynchronization(downstream));
            assertTrue(synchronization.isCancelled());
        } finally {
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor("downstream_job");
        }
    }
    
    @Test
    void assertUpstreamJobIsWatchedAgainAfterWatchFails() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        doThrow(new IllegalStateException("The registry center failed.")).doNothing().when(regCenter).watch(eq("/upstream_job"), any(DataChangedEventListener.class), any());
        DependencyListenerManager downstream = new DependencyListenerManager(regCenter, "downstream_job");
        // The failure is logged rather than thrown, and the next synchronization watches the upstream job again.
        downstream.synchronizeUpstreamJobs();
        downstream.synchronizeUpstreamJobs();
        verify(regCenter, times(2)).watch(eq("/upstream_job"), any(DataChangedEventListener.class), any());
    }
    
    @Test
    void assertUpstreamSynchronizationIsCancelledWhenStopped() throws ReflectiveOperationException {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor("downstream_job");
        try {
            DependencyListenerManager downstream = new DependencyListenerManager(regCenter, "downstream_job");
            downstream.start();
            Field field = DependencyListenerManager.class.getDeclaredField("upstreamSynchronization");
            field.setAccessible(true);
            ScheduledFuture<?> synchronization = (ScheduledFuture<?>) field.get(downstream);
            assertNotNull(synchronization);
            downstream.stop();
            assertTrue(synchronization.isCancelled());
        } finally {
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor("downstream_job");
        }
    }
}
