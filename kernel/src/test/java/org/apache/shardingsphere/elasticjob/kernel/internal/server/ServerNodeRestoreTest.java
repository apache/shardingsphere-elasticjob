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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.RegistryCenterConnectionStateListener;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.setup.SetUpFacade;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;

import static org.hamcrest.CoreMatchers.hasItem;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

@ExtendWith(MockitoExtension.class)
class ServerNodeRestoreTest {
    
    private static final String JOB_NAME = "test_server_node_restore_job";
    
    private static final String SERVER_NODE_PATH = "/" + JOB_NAME + "/servers/127.0.0.1";
    
    private static final JobInstance LOCAL_JOB_INSTANCE = new JobInstance("127.0.0.1@-@1", null, "127.0.0.1");
    
    private static MemoryRegistryCenter regCenter;
    
    @Mock
    private JobScheduleController jobScheduleController;
    
    @BeforeAll
    static void init() {
        regCenter = new MemoryRegistryCenter(new MemoryConfiguration(ServerNodeRestoreTest.class.getSimpleName()));
        regCenter.init();
    }
    
    @AfterAll
    static void close() {
        regCenter.close();
    }
    
    @BeforeEach
    void setUp() {
        regCenter.remove("/" + JOB_NAME);
        JobRegistry.getInstance().addJobInstance(JOB_NAME, LOCAL_JOB_INSTANCE);
        JobRegistry.getInstance().registerRegistryCenter(JOB_NAME, regCenter);
        JobRegistry.getInstance().registerJob(JOB_NAME, jobScheduleController);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
        regCenter.remove("/" + JOB_NAME);
    }
    
    @Test
    void assertRestoreAbsentServerNodeAsEnabledOnReconnected() {
        setUpJobConfiguration(false);
        reconnect();
        assertThat(new InstanceService(regCenter, JOB_NAME).getAvailableJobInstances(), is(Collections.singletonList(LOCAL_JOB_INSTANCE)));
        assertThat(regCenter.getDirectly(SERVER_NODE_PATH), is("ENABLED"));
    }
    
    @Test
    void assertRestoreAbsentServerNodeAsDisabledOnReconnectedIfJobIsDisabled() {
        setUpJobConfiguration(true);
        reconnect();
        assertThat(regCenter.getDirectly(SERVER_NODE_PATH), is("DISABLED"));
    }
    
    @Test
    void assertKeepDisabledServerNodeOnReconnected() {
        setUpJobConfiguration(false);
        regCenter.persist(SERVER_NODE_PATH, "DISABLED");
        reconnect();
        assertThat(regCenter.getDirectly(SERVER_NODE_PATH), is("DISABLED"));
    }
    
    @Test
    void assertKeepEnabledServerNodeOnReconnectedIfJobIsDisabled() {
        setUpJobConfiguration(true);
        regCenter.persist(SERVER_NODE_PATH, "ENABLED");
        reconnect();
        assertThat(regCenter.getDirectly(SERVER_NODE_PATH), is("ENABLED"));
    }
    
    @Test
    void assertRestoreServerNodeRemovedByOtherInstanceWhileStartingUp() {
        setUpJobConfiguration(false);
        JobInstance otherJobInstance = new JobInstance("127.0.0.2@-@2", null, "127.0.0.2");
        regCenter.persist("/" + JOB_NAME + "/servers/127.0.0.2", "ENABLED");
        regCenter.persistEphemeral("/" + JOB_NAME + "/instances/" + otherJobInstance.getJobInstanceId(), YamlEngine.marshal(otherJobInstance));
        SetUpFacade setUpFacade = new SetUpFacade(regCenter, JOB_NAME, Collections.emptyList());
        InstanceService instanceService = spy(new InstanceService(regCenter, JOB_NAME));
        ReflectionUtils.setFieldValue(setUpFacade, "instanceService", instanceService);
        doAnswer(invocation -> {
            new ServerService(regCenter, JOB_NAME).removeOfflineServers();
            return invocation.callRealMethod();
        }).when(instanceService).persistOnline();
        try {
            setUpFacade.registerStartUpInfo(true);
            assertThat(new InstanceService(regCenter, JOB_NAME).getAvailableJobInstances(), hasItem(LOCAL_JOB_INSTANCE));
            assertThat(regCenter.getDirectly(SERVER_NODE_PATH), is("ENABLED"));
        } finally {
            setUpFacade.tearDown();
        }
    }
    
    @Test
    void assertRestoreServerNodeRemovedByCleanupWhichDidNotSeeTheInstance() {
        JobInstance otherJobInstance = new JobInstance("127.0.0.2@-@2", null, "127.0.0.2");
        regCenter.persist("/" + JOB_NAME + "/servers/127.0.0.2", "ENABLED");
        regCenter.persist("/" + JOB_NAME + "/servers/127.0.0.3", "ENABLED");
        regCenter.persistEphemeral("/" + JOB_NAME + "/instances/" + otherJobInstance.getJobInstanceId(), YamlEngine.marshal(otherJobInstance));
        regCenter.persist(SERVER_NODE_PATH, "DISABLED");
        ServerService otherServerService = new ServerService(regCenter, JOB_NAME);
        JobNodeStorage otherJobNodeStorage = spy(new JobNodeStorage(regCenter, JOB_NAME));
        ReflectionUtils.setFieldValue(otherServerService, "jobNodeStorage", otherJobNodeStorage);
        // The local instance comes online after the other one has read the instance nodes, and finds its server node still present
        doAnswer(invocation -> {
            new InstanceService(regCenter, JOB_NAME).persistOnline();
            new ServerService(regCenter, JOB_NAME).persistOnlineIfAbsent(true);
            return invocation.callRealMethod();
        }).when(otherJobNodeStorage).removeJobNodeIfExisted("servers/127.0.0.1");
        doAnswer(InvocationOnMock::callRealMethod).when(otherJobNodeStorage).removeJobNodeIfExisted("servers/127.0.0.3");
        assertThat(otherServerService.removeOfflineServers(), is(1));
        assertThat(regCenter.getDirectly(SERVER_NODE_PATH), is("DISABLED"));
        assertNull(regCenter.getDirectly("/" + JOB_NAME + "/servers/127.0.0.3"));
    }
    
    // The registry center given here does not report states on the calling thread, so the job is restored when this method returns.
    private void reconnect() {
        new RegistryCenterConnectionStateListener(regCenter, JOB_NAME).onStateChanged(mock(CoordinatorRegistryCenter.class), State.RECONNECTED);
    }
    
    private void setUpJobConfiguration(final boolean disabled) {
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 3).cron("0/5 * * * * ?").disabled(disabled).build());
    }
}
