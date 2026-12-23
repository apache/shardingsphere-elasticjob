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

package org.apache.shardingsphere.elasticjob.reg.zookeeper;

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

class ZookeeperRegistryCenterEphemeralOwnerTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static final String KEY = "/test_job/sharding/0/running";
    
    private final List<ZookeeperRegistryCenter> registryCenters = new LinkedList<>();
    
    private String namespace;
    
    @BeforeAll
    static void startServer() {
        EMBED_TESTING_SERVER.start();
    }
    
    @BeforeEach
    void setUp() {
        namespace = ZookeeperRegistryCenterEphemeralOwnerTest.class.getSimpleName() + "-" + UUID.randomUUID();
    }
    
    @AfterEach
    void tearDown() {
        registryCenters.forEach(ZookeeperRegistryCenter::close);
    }
    
    private ZookeeperRegistryCenter createRegistryCenter() {
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), namespace);
        zookeeperConfiguration.setConnectionTimeoutMilliseconds(30000);
        ZookeeperRegistryCenter result = new ZookeeperRegistryCenter(zookeeperConfiguration);
        result.init();
        registryCenters.add(result);
        return result;
    }
    
    @Test
    void assertEphemeralNodeWhichAnotherClientWritesStaysWithSessionOfCreator() {
        ZookeeperRegistryCenter creator = createRegistryCenter();
        ZookeeperRegistryCenter writer = createRegistryCenter();
        assertTrue(creator.compareAndSet(KEY, null, "instance-a", true));
        assertTrue(writer.compareAndSet(KEY, "instance-a", "instance-b", true));
        assertThat(writer.getDirectly(KEY), is("instance-b"));
        // The node is written over, so it is not created again by the writer, and it goes away with the session of its creator.
        creator.close();
        assertThat(writer.getDirectly(KEY), is(nullValue()));
    }
    
    @Test
    void assertEphemeralNodeWhichAnotherClientRemovedAndCreatedAgainStaysWhenSessionOfCreatorCloses() {
        ZookeeperRegistryCenter creator = createRegistryCenter();
        ZookeeperRegistryCenter taker = createRegistryCenter();
        assertTrue(creator.compareAndSet(KEY, null, "instance-a", true));
        assertTrue(taker.compareAndRemove(KEY, "instance-a"));
        assertTrue(taker.compareAndSet(KEY, null, "instance-b", true));
        creator.close();
        assertThat(taker.getDirectly(KEY), is("instance-b"));
        taker.close();
        assertThat(createRegistryCenter().getDirectly(KEY), is(nullValue()));
    }
}
