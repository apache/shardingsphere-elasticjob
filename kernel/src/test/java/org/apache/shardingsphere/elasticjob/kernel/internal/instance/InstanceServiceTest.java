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

import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InstanceServiceTest {
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private ServerService serverService;
    
    private InstanceService instanceService;
    
    @BeforeEach
    void setUp() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        instanceService = new InstanceService(null, "test_job");
        InstanceNode instanceNode = new InstanceNode("test_job");
        ReflectionUtils.setFieldValue(instanceService, "instanceNode", instanceNode);
        ReflectionUtils.setFieldValue(instanceService, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(instanceService, "serverService", serverService);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertPersistOnline() {
        instanceService.persistOnline();
        verify(jobNodeStorage).fillEphemeralJobNode(eq("instances/127.0.0.1@-@0"), startsWith("jobInstanceId: 127.0.0.1@-@0\nserverIp: 127.0.0.1\n" + "# registration: "));
    }
    
    @Test
    void assertPersistOnlineKeepsGracefulShutdownNode() {
        instanceService.persistOnline();
        // A restoration after a reconnection calls it too, which may return after the job is shut down.
        verify(jobNodeStorage, never()).removeJobNodeIfExisted(anyString());
    }
    
    @Test
    void assertPersistOnlineWithoutJobInstance() {
        JobRegistry.getInstance().shutdown("test_job");
        instanceService.persistOnline();
        verifyNoInteractions(jobNodeStorage);
    }
    
    @Test
    void assertPersistOnlineWhenJobIsShutdownWhileInstanceNodeIsWritten() {
        doAnswer(invocation -> {
            JobRegistry.getInstance().shutdown("test_job");
            return null;
        }).when(jobNodeStorage).fillEphemeralJobNode(anyString(), anyString());
        assertDoesNotThrow(() -> instanceService.persistOnline());
    }
    
    @Test
    void assertRemoveGracefulShutdownNode() {
        instanceService.removeGracefulShutdownNode();
        verify(jobNodeStorage).removeJobNodeIfExisted("graceful-shutdown/127.0.0.1@-@0");
    }
    
    @Test
    void assertRemoveGracefulShutdownNodeWithoutJobInstance() {
        JobRegistry.getInstance().shutdown("test_job");
        instanceService.removeGracefulShutdownNode();
        verifyNoInteractions(jobNodeStorage);
    }
    
    @Test
    void assertRemoveInstanceOfShutDownJob() {
        JobRegistry.getInstance().shutdown("test_job");
        instanceService.removeInstance("127.0.0.1@-@0");
        verify(jobNodeStorage).removeJobNodeIfExisted("instances/127.0.0.1@-@0");
    }
    
    @Test
    void assertPersistGracefulShutdown() {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        instanceService.persistGracefulShutdown(Arrays.asList(0, 2));
        verify(jobNodeStorage).fillEphemeralJobNode("graceful-shutdown/127.0.0.1@-@0", "0,2");
    }
    
    @Test
    void assertPersistGracefulShutdownWhenDataOfJobIsRemoved() {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(false);
        instanceService.persistGracefulShutdown(Arrays.asList(0, 2));
        verify(jobNodeStorage, never()).fillEphemeralJobNode(anyString(), any());
    }
    
    @Test
    void assertPersistGracefulShutdownWithoutExecutingItems() {
        when(jobNodeStorage.isJobRootNodeExisted()).thenReturn(true);
        instanceService.persistGracefulShutdown(Collections.emptyList());
        verify(jobNodeStorage).fillEphemeralJobNode("graceful-shutdown/127.0.0.1@-@0", "");
    }
    
    @Test
    void assertGetGracefulShutdownItems() {
        when(jobNodeStorage.isJobNodeExisted("graceful-shutdown/127.0.0.1@-@1")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("graceful-shutdown/127.0.0.1@-@1")).thenReturn("0,2");
        assertThat(instanceService.getGracefulShutdownItems("127.0.0.1@-@1"), is(Arrays.asList(0, 2)));
    }
    
    @Test
    void assertGetGracefulShutdownItemsWhenInstanceDidNotShutDownGracefully() {
        when(jobNodeStorage.isJobNodeExisted("graceful-shutdown/127.0.0.1@-@1")).thenReturn(false);
        assertTrue(instanceService.getGracefulShutdownItems("127.0.0.1@-@1").isEmpty());
    }
    
    @Test
    void assertGetGracefulShutdownItemsWhenNoItemIsExecuting() {
        when(jobNodeStorage.isJobNodeExisted("graceful-shutdown/127.0.0.1@-@1")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("graceful-shutdown/127.0.0.1@-@1")).thenReturn("", null);
        assertTrue(instanceService.getGracefulShutdownItems("127.0.0.1@-@1").isEmpty());
        assertTrue(instanceService.getGracefulShutdownItems("127.0.0.1@-@1").isEmpty());
    }
    
    @Test
    void assertPersistOnlineWithLabels() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "zone-a,gpu", "127.0.0.1"));
        instanceService.persistOnline();
        verify(jobNodeStorage).fillEphemeralJobNode(eq("instances/127.0.0.1@-@0"), startsWith("jobInstanceId: 127.0.0.1@-@0\nlabels: zone-a,gpu\nserverIp: 127.0.0.1\n" + "# registration: "));
    }
    
    @Test
    void assertPersistOnlineWithIpv6() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("2001:db8::1@-@0", null, "2001:db8::1"));
        instanceService.persistOnline();
        verify(jobNodeStorage).fillEphemeralJobNode(eq("instances/2001:db8::1@-@0"), startsWith("jobInstanceId: 2001:db8::1@-@0\nserverIp: 2001:db8::1\n" + "# registration: "));
    }
    
    @Test
    void assertPersistOnlineWithIpv6EndingWithColons() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("fd00::@-@0", null, "fd00::"));
        instanceService.persistOnline();
        verify(jobNodeStorage).fillEphemeralJobNode(eq("instances/fd00::@-@0"), startsWith("jobInstanceId: fd00::@-@0\nserverIp: 'fd00::'\n" + "# registration: "));
    }
    
    @Test
    void assertRemoveInstance() {
        instanceService.removeInstance();
        verify(jobNodeStorage).removeJobNode("instances/127.0.0.1@-@0");
    }
    
    @Test
    void assertGetAvailableJobInstances() {
        when(jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT)).thenReturn(Arrays.asList("127.0.0.1@-@0", "127.0.0.2@-@0"));
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn("jobInstanceId: 127.0.0.1@-@0\nlabels: labels\nserverIp: 127.0.0.1\n");
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.2@-@0")).thenReturn("jobInstanceId: 127.0.0.2@-@0\nlabels: labels\nserverIp: 127.0.0.2\n");
        when(serverService.isEnableServer("127.0.0.1")).thenReturn(true);
        assertThat(instanceService.getAvailableJobInstances(), is(Collections.singletonList(new JobInstance("127.0.0.1@-@0"))));
    }
    
    @Test
    void assertGetAvailableJobInstancesWithLabels() {
        JobInstance labeledJobInstance = new JobInstance("192.0.2.1@-@1-0123abcd", "zone-a,gpu", "192.0.2.1");
        JobInstance unlabeledJobInstance = new JobInstance("192.0.2.2@-@1-4567cdef", null, "192.0.2.2");
        when(jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT)).thenReturn(Arrays.asList(labeledJobInstance.getJobInstanceId(), unlabeledJobInstance.getJobInstanceId()));
        when(jobNodeStorage.getJobNodeData("instances/192.0.2.1@-@1-0123abcd")).thenReturn(YamlEngine.marshal(labeledJobInstance));
        when(jobNodeStorage.getJobNodeData("instances/192.0.2.2@-@1-4567cdef")).thenReturn(YamlEngine.marshal(unlabeledJobInstance));
        when(serverService.isEnableServer("192.0.2.1")).thenReturn(true);
        when(serverService.isEnableServer("192.0.2.2")).thenReturn(true);
        List<JobInstance> actual = instanceService.getAvailableJobInstances();
        assertThat(actual, is(Arrays.asList(labeledJobInstance, unlabeledJobInstance)));
        assertThat(actual.get(0).getServerIp(), is("192.0.2.1"));
        assertThat(actual.get(0).getLabels(), is("zone-a,gpu"));
        assertThat(actual.get(1).getServerIp(), is("192.0.2.2"));
        assertNull(actual.get(1).getLabels());
    }
    
    @Test
    void assertGetAvailableJobInstancesWithIpv6() {
        JobInstance ipv6JobInstance = new JobInstance("2001:db8::1@-@1-0123abcd", "zone-a", "2001:db8::1");
        JobInstance ipv6EndingWithColonsJobInstance = new JobInstance("fd00::@-@1-4567cdef", null, "fd00::");
        JobInstance disabledJobInstance = new JobInstance("2001:db8::10@-@1-89ab0123", null, "2001:db8::10");
        when(jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT)).thenReturn(
                Arrays.asList(ipv6JobInstance.getJobInstanceId(), ipv6EndingWithColonsJobInstance.getJobInstanceId(), disabledJobInstance.getJobInstanceId()));
        when(jobNodeStorage.getJobNodeData("instances/2001:db8::1@-@1-0123abcd")).thenReturn(YamlEngine.marshal(ipv6JobInstance));
        when(jobNodeStorage.getJobNodeData("instances/fd00::@-@1-4567cdef")).thenReturn(YamlEngine.marshal(ipv6EndingWithColonsJobInstance));
        when(jobNodeStorage.getJobNodeData("instances/2001:db8::10@-@1-89ab0123")).thenReturn(YamlEngine.marshal(disabledJobInstance));
        when(serverService.isEnableServer("2001:db8::1")).thenReturn(true);
        when(serverService.isEnableServer("fd00::")).thenReturn(true);
        List<JobInstance> actual = instanceService.getAvailableJobInstances();
        assertThat(actual, is(Arrays.asList(ipv6JobInstance, ipv6EndingWithColonsJobInstance)));
        assertThat(actual.get(0).getServerIp(), is("2001:db8::1"));
        assertThat(actual.get(0).getLabels(), is("zone-a"));
        assertThat(actual.get(1).getServerIp(), is("fd00::"));
    }
    
    @Test
    void assertGetAvailableJobInstancesWhenInstanceRemoving() {
        when(jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT)).thenReturn(Arrays.asList("127.0.0.1@-@0", "127.0.0.2@-@0"));
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@0")).thenReturn("jobInstanceId: 127.0.0.1@-@0\nlabels: labels\nserverIp: 127.0.0.1\n");
        when(serverService.isEnableServer("127.0.0.1")).thenReturn(true);
        assertThat(instanceService.getAvailableJobInstances(), is(Collections.singletonList(new JobInstance("127.0.0.1@-@0"))));
    }
    
    @Test
    void assertIsJobInstanceOnlineAsCached() {
        when(jobNodeStorage.getJobNodeData("instances/127.0.0.1@-@1")).thenReturn("jobInstanceId: 127.0.0.1@-@1", (String) null);
        assertTrue(instanceService.isJobInstanceOnlineAsCached("127.0.0.1@-@1"));
        assertFalse(instanceService.isJobInstanceOnlineAsCached("127.0.0.1@-@1"));
    }
    
    @Test
    void assertIsLocalJobInstanceExisted() {
        when(jobNodeStorage.isJobNodeExisted("instances/127.0.0.1@-@0")).thenReturn(true);
        assertTrue(instanceService.isLocalJobInstanceExisted());
    }
    
    @Test
    void assertIsJobInstanceOnlineWhenInstanceNodeExists() {
        when(jobNodeStorage.isJobNodeExisted("instances/127.0.0.1@-@1")).thenReturn(true);
        assertTrue(instanceService.isJobInstanceOnline("127.0.0.1@-@1"));
    }
    
    @Test
    void assertIsJobInstanceOnlineWhenInstanceNodeIsGone() {
        when(jobNodeStorage.isJobNodeExisted("instances/127.0.0.1@-@1")).thenReturn(false);
        assertFalse(instanceService.isJobInstanceOnline("127.0.0.1@-@1"));
    }
    
    @Test
    void assertTriggerAllInstances() {
        when(jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT)).thenReturn(Arrays.asList("127.0.0.1@-@0", "127.0.0.2@-@0"));
        instanceService.triggerAllInstances();
        verify(jobNodeStorage).removeJobNode("trigger");
        verify(jobNodeStorage).createJobNodeIfNeeded("trigger/127.0.0.1@-@0");
        verify(jobNodeStorage).createJobNodeIfNeeded("trigger/127.0.0.2@-@0");
    }
    
    // What a cleanup writes for a registry center which a job has left. Earlier versions read it the same way.
    @Test
    void assertGetGracefulShutdownItemsIgnoresTrailingDelimiters() {
        when(jobNodeStorage.isJobNodeExisted("graceful-shutdown/127.0.0.1@-@0")).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly("graceful-shutdown/127.0.0.1@-@0")).thenReturn(",,,", "0,1,");
        assertThat(instanceService.getGracefulShutdownItems("127.0.0.1@-@0"), is(Collections.emptyList()));
        assertThat(instanceService.getGracefulShutdownItems("127.0.0.1@-@0"), is(Arrays.asList(0, 1)));
    }
    
}
