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

package org.apache.shardingsphere.elasticjob.kernel.internal.server;

import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ServerServiceTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private JobScheduleController jobScheduleController;
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    private ServerService serverService;
    
    @BeforeEach
    void setUp() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        serverService = new ServerService(null, "test_job");
        ServerNode serverNode = new ServerNode("test_job");
        ReflectionUtils.setFieldValue(serverService, "serverNode", serverNode);
        ReflectionUtils.setFieldValue(serverService, "jobNodeStorage", jobNodeStorage);
        lenient().when(jobNodeStorage.compareAndSetJobNode(anyString(), any(), anyString())).thenReturn(true);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnlineForInstanceShutdown() {
        JobRegistry.getInstance().shutdown("test_job");
        serverService.persistOnline(false);
        verify(jobNodeStorage, times(0)).fillJobNode("servers/127.0.0.1", ServerStatus.DISABLED.name());
    }
    
    @Test
    void assertPersistOnlineForDisabledServer() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        serverService.persistOnline(false);
        verify(jobNodeStorage).compareAndSetJobNode("servers/127.0.0.1", null, ServerStatus.DISABLED.name());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnlineForEnabledServer() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        serverService.persistOnline(true);
        verify(jobNodeStorage).compareAndSetJobNode("servers/127.0.0.1", null, ServerStatus.ENABLED.name());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnlineIfAbsentForInstanceShutdown() {
        JobRegistry.getInstance().shutdown("test_job");
        serverService.persistOnlineIfAbsent(true);
        verify(jobNodeStorage, never()).getJobNodeDataDirectly("servers/127.0.0.1");
        verify(jobNodeStorage, never()).fillJobNode(anyString(), any());
    }
    
    @Test
    void assertPersistOnlineIfAbsentForAbsentServerNode() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        serverService.persistOnlineIfAbsent(true);
        verify(jobNodeStorage).compareAndSetJobNode("servers/127.0.0.1", null, ServerStatus.ENABLED.name());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnlineIfAbsentForAbsentServerNodeWhenDisabled() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        serverService.persistOnlineIfAbsent(false);
        verify(jobNodeStorage).compareAndSetJobNode("servers/127.0.0.1", null, ServerStatus.DISABLED.name());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnlineIfAbsentForServerNodeWithoutData() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.getJobNodeDataDirectly("servers/127.0.0.1")).thenReturn("");
        serverService.persistOnlineIfAbsent(true);
        verify(jobNodeStorage).compareAndSetJobNode("servers/127.0.0.1", "", ServerStatus.ENABLED.name());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnlineIfAbsentForExistedServerNode() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.getJobNodeDataDirectly("servers/127.0.0.1")).thenReturn(ServerStatus.DISABLED.name());
        serverService.persistOnlineIfAbsent(true);
        verify(jobNodeStorage, never()).fillJobNode(anyString(), any());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnlineForEnabledServerWithIpv6() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("2001:db8::1@-@0", null, "2001:db8::1"));
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        serverService.persistOnline(true);
        verify(jobNodeStorage).compareAndSetJobNode("servers/2001:db8::1", null, ServerStatus.ENABLED.name());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnlineReplacesStatusOfServerNodeByCompareAndSet() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.getJobNodeDataDirectly("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        ServerService.ServerStatusReplacement actual = serverService.persistOnline(false);
        assertThat(actual.getPrevious(), is(ServerStatus.ENABLED.name()));
        assertThat(actual.getCurrent(), is(ServerStatus.DISABLED.name()));
        verify(jobNodeStorage).compareAndSetJobNode("servers/127.0.0.1", ServerStatus.ENABLED.name(), ServerStatus.DISABLED.name());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnlineReadsStatusAgainWhenItChangedMeanwhile() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        // Another instance creates the node between the read and the write, so the first write fails and the status is read again.
        when(jobNodeStorage.getJobNodeDataDirectly("servers/127.0.0.1")).thenReturn(null, ServerStatus.DISABLED.name());
        when(jobNodeStorage.compareAndSetJobNode("servers/127.0.0.1", null, ServerStatus.ENABLED.name())).thenReturn(false);
        ServerService.ServerStatusReplacement actual = serverService.persistOnline(true);
        assertThat(actual.getPrevious(), is(ServerStatus.DISABLED.name()));
        verify(jobNodeStorage).compareAndSetJobNode("servers/127.0.0.1", ServerStatus.DISABLED.name(), ServerStatus.ENABLED.name());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnlineFailsWhenStatusKeepsChanging() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.compareAndSetJobNode(anyString(), any(), anyString())).thenReturn(false);
        assertThrows(JobSystemException.class, () -> serverService.persistOnline(true));
        verify(jobNodeStorage, times(3)).compareAndSetJobNode(anyString(), any(), anyString());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertRestoreServerStatusKeepsStatusWrittenByAnotherInstance() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.getJobNodeDataDirectly("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        ServerService.ServerStatusReplacement replacement = serverService.persistOnline(false);
        // Another instance writes the status after this one, so the status written by this one is not restored over it.
        when(jobNodeStorage.compareAndSetJobNode("servers/127.0.0.1", ServerStatus.DISABLED.name(), ServerStatus.ENABLED.name())).thenReturn(false);
        serverService.restoreServerStatus(replacement);
        verify(jobNodeStorage).compareAndSetJobNode("servers/127.0.0.1", ServerStatus.DISABLED.name(), ServerStatus.ENABLED.name());
        verify(jobNodeStorage, never()).fillJobNode(anyString(), any());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertRestoreServerStatusWhenItIsNotChangedMeanwhile() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.getJobNodeDataDirectly("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        ServerService.ServerStatusReplacement replacement = serverService.persistOnline(false);
        serverService.restoreServerStatus(replacement);
        verify(jobNodeStorage).compareAndSetJobNode("servers/127.0.0.1", ServerStatus.DISABLED.name(), ServerStatus.ENABLED.name());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertNotRestoreServerStatusOfServerNodeWhichWasAbsentBeforeStart() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        ServerService.ServerStatusReplacement replacement = serverService.persistOnline(true);
        serverService.restoreServerStatus(replacement);
        // Only the write of the start is made, and the node is not removed unconditionally, as another instance may have written it.
        verify(jobNodeStorage, times(1)).compareAndSetJobNode(anyString(), any(), anyString());
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(anyString());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertNotRestoreServerStatusWhenAnotherInstanceOfServerIsRegistered() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.getJobNodeDataDirectly("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        ServerService.ServerStatusReplacement replacement = serverService.persistOnline(false);
        // Another instance of the server is registered, so it manages the status, and the one of this start is not restored.
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Collections.singletonList("127.0.0.1@-@1"));
        serverService.restoreServerStatus(replacement);
        verify(jobNodeStorage, times(1)).compareAndSetJobNode(anyString(), any(), anyString());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertRestoreServerStatusWhenOnlyThisInstanceAndInstancesOfOtherServersAreRegistered() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(jobNodeStorage.getJobNodeDataDirectly("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        ServerService.ServerStatusReplacement replacement = serverService.persistOnline(false);
        // The instance of this start and the instance of another server are registered, but no other instance of this server is, so nobody else manages the status and it is restored.
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Arrays.asList("127.0.0.1@-@0", "127.0.0.2@-@0"));
        serverService.restoreServerStatus(replacement);
        verify(jobNodeStorage).compareAndSetJobNode("servers/127.0.0.1", ServerStatus.DISABLED.name(), ServerStatus.ENABLED.name());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertHasAvailableServers() {
        when(jobNodeStorage.getJobNodeChildrenKeys("servers")).thenReturn(Arrays.asList("127.0.0.1", "127.0.0.2", "127.0.0.3"));
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn(ServerStatus.DISABLED.name());
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.2")).thenReturn(ServerStatus.ENABLED.name());
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.3")).thenReturn(ServerStatus.ENABLED.name());
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Collections.singletonList("127.0.0.3@-@0"));
        assertTrue(serverService.hasAvailableServers());
    }
    
    @Test
    void assertHasNotAvailableServers() {
        when(jobNodeStorage.getJobNodeChildrenKeys("servers")).thenReturn(Arrays.asList("127.0.0.1", "127.0.0.2"));
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn(ServerStatus.DISABLED.name());
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.2")).thenReturn(ServerStatus.DISABLED.name());
        assertFalse(serverService.hasAvailableServers());
    }
    
    @Test
    void assertIsNotAvailableServerWhenDisabled() {
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn(ServerStatus.DISABLED.name());
        assertFalse(serverService.isAvailableServer("127.0.0.1"));
    }
    
    @Test
    void assertIsNotAvailableServerWithoutOnlineInstances() {
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Collections.singletonList("127.0.0.2@-@0"));
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        assertFalse(serverService.isAvailableServer("127.0.0.1"));
    }
    
    @Test
    void assertIsAvailableServer() {
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Collections.singletonList("127.0.0.1@-@0"));
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        assertTrue(serverService.isAvailableServer("127.0.0.1"));
    }
    
    @Test
    void assertIsNotAvailableServerWhenOnlyInstanceOfServerWithSameIpPrefixIsOnline() {
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Collections.singletonList("127.0.0.10@-@0"));
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        assertFalse(serverService.isAvailableServer("127.0.0.1"));
    }
    
    @Test
    void assertIsAvailableServerWhenInstanceOfServerWithSameIpPrefixIsAlsoOnline() {
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Arrays.asList("127.0.0.10@-@0", "127.0.0.1@-@0"));
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        assertTrue(serverService.isAvailableServer("127.0.0.1"));
    }
    
    @Test
    void assertIsNotAvailableServerWhenInstanceKeyHasNoDelimiter() {
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Collections.singletonList("127.0.0.1"));
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        assertFalse(serverService.isAvailableServer("127.0.0.1"));
    }
    
    @Test
    void assertHasNotAvailableServersWhenOnlyInstanceOfDisabledServerWithSameIpPrefixIsOnline() {
        when(jobNodeStorage.getJobNodeChildrenKeys("servers")).thenReturn(Arrays.asList("127.0.0.1", "127.0.0.10"));
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.10")).thenReturn(ServerStatus.DISABLED.name());
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Collections.singletonList("127.0.0.10@-@0"));
        assertFalse(serverService.hasAvailableServers());
    }
    
    @Test
    void assertIsAvailableServerWithIpv6() {
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Collections.singletonList("2001:db8::1@-@0"));
        when(jobNodeStorage.getJobNodeData("servers/2001:db8::1")).thenReturn(ServerStatus.ENABLED.name());
        assertTrue(serverService.isAvailableServer("2001:db8::1"));
    }
    
    @Test
    void assertIsNotAvailableServerWhenOnlyInstanceOfIpv6ServerWithSameIpPrefixIsOnline() {
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Collections.singletonList("2001:db8::10@-@0"));
        when(jobNodeStorage.getJobNodeData("servers/2001:db8::1")).thenReturn(ServerStatus.ENABLED.name());
        assertFalse(serverService.isAvailableServer("2001:db8::1"));
    }
    
    @Test
    void assertHasAvailableServersWithIpv6() {
        when(jobNodeStorage.getJobNodeChildrenKeys("servers")).thenReturn(Arrays.asList("2001:db8::1", "fd00::", "192.0.2.1"));
        when(jobNodeStorage.getJobNodeData("servers/2001:db8::1")).thenReturn(ServerStatus.DISABLED.name());
        when(jobNodeStorage.getJobNodeData("servers/fd00::")).thenReturn(ServerStatus.ENABLED.name());
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Arrays.asList("2001:db8::1@-@0", "fd00::@-@0"));
        assertTrue(serverService.hasAvailableServers());
    }
    
    @Test
    void assertIsNotEnableServer() {
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn("", ServerStatus.DISABLED.name());
        assertFalse(serverService.isEnableServer("127.0.0.1"));
    }
    
    @Test
    void assertIsEnableServer() {
        when(jobNodeStorage.getJobNodeData("servers/127.0.0.1")).thenReturn("", ServerStatus.ENABLED.name());
        assertTrue(serverService.isEnableServer("127.0.0.1"));
    }
    
    @Test
    void assertServerNodeAbsent() {
        assertFalse(serverService.isEnableServer("127.0.0.1"));
    }
    
    @Test
    void assertRemoveOfflineServers() {
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Arrays.asList("127.0.0.10@-@0", "invalid_instance"));
        when(jobNodeStorage.getJobNodeChildrenKeys("servers")).thenReturn(Arrays.asList("127.0.0.1", "127.0.0.10"));
        when(jobNodeStorage.getJobNodeDataDirectly("servers/127.0.0.1")).thenReturn(ServerStatus.ENABLED.name());
        assertThat(serverService.removeOfflineServers(), is(1));
        verify(jobNodeStorage).removeJobNodeIfExisted("servers/127.0.0.1");
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted("servers/127.0.0.10");
    }
    
    @Test
    void assertRemoveOfflineServersWithIpv6() {
        when(jobNodeStorage.getJobNodeChildrenKeys("instances")).thenReturn(Arrays.asList("2001:db8::10@-@0", "fd00::@-@0"));
        when(jobNodeStorage.getJobNodeChildrenKeys("servers")).thenReturn(Arrays.asList("2001:db8::1", "2001:db8::10", "fd00::"));
        when(jobNodeStorage.getJobNodeDataDirectly("servers/2001:db8::1")).thenReturn(ServerStatus.ENABLED.name());
        assertThat(serverService.removeOfflineServers(), is(1));
        verify(jobNodeStorage).removeJobNodeIfExisted("servers/2001:db8::1");
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted("servers/2001:db8::10");
        verify(jobNodeStorage, times(0)).removeJobNodeIfExisted("servers/fd00::");
    }
}
