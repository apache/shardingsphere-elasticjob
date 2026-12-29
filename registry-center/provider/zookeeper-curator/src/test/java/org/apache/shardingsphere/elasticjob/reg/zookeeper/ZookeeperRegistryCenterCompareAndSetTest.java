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

import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.CuratorFrameworkFactory;
import org.apache.curator.retry.RetryOneTime;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.env.RegistryCenterEnvironmentPreparer;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZookeeperRegistryCenterCompareAndSetTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void setUp() {
        EMBED_TESTING_SERVER.start();
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), ZookeeperRegistryCenterCompareAndSetTest.class.getName());
        zookeeperConfiguration.setConnectionTimeoutMilliseconds(30000);
        zkRegCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
        zkRegCenter.init();
        RegistryCenterEnvironmentPreparer.persist(zkRegCenter);
    }
    
    @AfterAll
    static void tearDown() {
        zkRegCenter.close();
    }
    
    @Test
    void assertCompareAndSetAbsentKeyOnlyOnce() {
        assertTrue(zkRegCenter.compareAndSet("/cas/absent", null, "1", false));
        assertFalse(zkRegCenter.compareAndSet("/cas/absent", null, "2", false));
        assertThat(zkRegCenter.getDirectly("/cas/absent"), is("1"));
    }
    
    @Test
    void assertCompareAndSetOnlyWhenExpectedValueMatches() {
        zkRegCenter.persist("/cas/matched", "1");
        assertFalse(zkRegCenter.compareAndSet("/cas/matched", "0", "2", false));
        assertThat(zkRegCenter.getDirectly("/cas/matched"), is("1"));
        assertTrue(zkRegCenter.compareAndSet("/cas/matched", "1", "2", false));
        assertThat(zkRegCenter.getDirectly("/cas/matched"), is("2"));
    }
    
    @Test
    void assertCompareAndSetFailsWhenKeyIsExpectedAbsentButExists() {
        zkRegCenter.persist("/cas/existed", "1");
        assertFalse(zkRegCenter.compareAndSet("/cas/existed", null, "2", false));
        assertThat(zkRegCenter.getDirectly("/cas/existed"), is("1"));
    }
    
    @Test
    void assertCompareAndSetCreatesEphemeralKey() throws Exception {
        assertTrue(zkRegCenter.compareAndSet("/cas/ephemeral", null, "owner", true));
        try (CuratorFramework client = CuratorFrameworkFactory.newClient(EMBED_TESTING_SERVER.getConnectionString(), new RetryOneTime(2000))) {
            client.start();
            assertNotEquals(0L, client.checkExists().forPath(namespacedPath("/cas/ephemeral")).getEphemeralOwner());
        }
    }
    
    // Otherwise a removal which has read the replaced node removes the new one, as ZooKeeper compares the versions.
    @Test
    void assertReplacedEphemeralNodeDoesNotKeepItsVersion() throws Exception {
        try (CuratorFramework client = CuratorFrameworkFactory.newClient(EMBED_TESTING_SERVER.getConnectionString(), new RetryOneTime(2000))) {
            client.start();
            zkRegCenter.persistEphemeral("/cas/replaced", "0");
            int version = client.checkExists().forPath(namespacedPath("/cas/replaced")).getVersion();
            for (int i = 1; i <= 40; i++) {
                zkRegCenter.persistEphemeral("/cas/replaced", String.valueOf(i));
                int replacement = client.checkExists().forPath(namespacedPath("/cas/replaced")).getVersion();
                assertNotEquals(version, replacement);
                version = replacement;
            }
        }
    }
    
    // A request of more than 1 MB is refused by ZooKeeper, so the value is sent once only.
    @Test
    void assertBigEphemeralNodeIsReplacedAgainAndAgain() {
        String value = String.join("", Collections.nCopies(100 * 1024, "x"));
        zkRegCenter.persistEphemeral("/cas/big", value);
        for (int i = 1; i <= 40; i++) {
            zkRegCenter.persistEphemeral("/cas/big", value + i);
            assertThat(zkRegCenter.getDirectly("/cas/big"), is(value + i));
        }
    }
    
    private String namespacedPath(final String path) {
        return "/" + ZookeeperRegistryCenterCompareAndSetTest.class.getName() + path;
    }
}
