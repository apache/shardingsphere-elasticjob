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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.sharding;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedList;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunningNodeOwnerE2ETest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static final String JOB_NAME = "running_node_owner_test_job";
    
    private static final String RUNNING_NODE = "/" + JOB_NAME + "/sharding/0/running";
    
    private final List<ZookeeperRegistryCenter> registryCenters = new LinkedList<>();
    
    private String namespace;
    
    @BeforeAll
    static void startServer() {
        EMBED_TESTING_SERVER.start();
    }
    
    @BeforeEach
    void setUp() {
        namespace = RunningNodeOwnerE2ETest.class.getSimpleName() + "-" + UUID.randomUUID();
    }
    
    @AfterEach
    void tearDown() {
        registryCenters.forEach(ZookeeperRegistryCenter::close);
    }
    
    // Each registry center has a session of its own, as the registry center of each job instance does.
    private ZookeeperRegistryCenter createRegistryCenter() {
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), namespace);
        zookeeperConfiguration.setConnectionTimeoutMilliseconds(30000);
        ZookeeperRegistryCenter result = new ZookeeperRegistryCenter(zookeeperConfiguration);
        result.init();
        registryCenters.add(result);
        return result;
    }
    
    private void setUpJobConfiguration(final ZookeeperRegistryCenter registryCenter, final boolean failover) {
        new ConfigurationService(registryCenter, JOB_NAME).setUpJobConfiguration("org.apache.shardingsphere.elasticjob.test.Job",
                JobConfiguration.newBuilder(JOB_NAME, 1).cron("0 0 0 1 1 ? 2099").monitorExecution(true).failover(failover).overwrite(true).build());
    }
    
    @Test
    void assertRunningNodeWhichAnotherJobInstanceLeftBehindStaysWhenItsSessionEnds() {
        ZookeeperRegistryCenter previousOwner = createRegistryCenter();
        ZookeeperRegistryCenter currentOwner = createRegistryCenter();
        setUpJobConfiguration(previousOwner, false);
        assertTrue(new ExecutionService(previousOwner, JOB_NAME).registerRunningNode(0, "instance-a"));
        assertTrue(new ExecutionService(currentOwner, JOB_NAME).registerRunningNode(0, "instance-b"));
        assertThat(currentOwner.getDirectly(RUNNING_NODE), is("instance-b"));
        // The sharding item runs on the current owner, so its running node must not go away with the session of the job instance which left the node behind.
        previousOwner.close();
        assertThat(currentOwner.getDirectly(RUNNING_NODE), is("instance-b"));
        currentOwner.close();
        assertThat(createRegistryCenter().getDirectly(RUNNING_NODE), is(nullValue()));
    }
    
    @Test
    void assertReleaseByJobInstanceWhichLeftRunningNodeBehindKeepsNodeOfCurrentOwner() {
        ZookeeperRegistryCenter previousOwner = createRegistryCenter();
        ZookeeperRegistryCenter currentOwner = createRegistryCenter();
        setUpJobConfiguration(previousOwner, false);
        ExecutionService previousExecutionService = new ExecutionService(previousOwner, JOB_NAME);
        assertTrue(previousExecutionService.registerRunningNode(0, "instance-a"));
        assertTrue(new ExecutionService(currentOwner, JOB_NAME).registerRunningNode(0, "instance-b"));
        // The job instance which left the node behind returns from the sharding item, which it still ran. It does not remove the node which the current owner has written.
        previousExecutionService.releaseRunningNodeIfOwned(0, "instance-a");
        assertThat(currentOwner.getDirectly(RUNNING_NODE), is("instance-b"));
    }
    
    @Test
    void assertRunningNodeWithFailoverStaysWhenSessionOfItsJobInstanceEnds() {
        ZookeeperRegistryCenter previousOwner = createRegistryCenter();
        ZookeeperRegistryCenter currentOwner = createRegistryCenter();
        setUpJobConfiguration(previousOwner, true);
        assertTrue(new ExecutionService(previousOwner, JOB_NAME).registerRunningNode(0, "instance-a"));
        assertTrue(new ExecutionService(currentOwner, JOB_NAME).registerRunningNode(0, "instance-b"));
        // The running node is persistent with failover, so that the failover of another job instance can take the sharding item over when the job instance has gone.
        previousOwner.close();
        currentOwner.close();
        assertThat(createRegistryCenter().getDirectly(RUNNING_NODE), is("instance-b"));
    }
}
