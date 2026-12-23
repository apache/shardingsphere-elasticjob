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

import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.env.RegistryCenterEnvironmentPreparer;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.apache.zookeeper.KeeperException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZookeeperRegistryCenterTransactionTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void setUp() {
        EMBED_TESTING_SERVER.start();
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), ZookeeperRegistryCenterTransactionTest.class.getName());
        zkRegCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
        zookeeperConfiguration.setConnectionTimeoutMilliseconds(30000);
        zkRegCenter.init();
    }
    
    @BeforeEach
    void setup() {
        RegistryCenterEnvironmentPreparer.persist(zkRegCenter);
    }
    
    @Test
    void assertExecuteInTransactionSucceeded() throws Exception {
        List<TransactionOperation> operations = new ArrayList<>(3);
        operations.add(TransactionOperation.opCheckExists("/test"));
        operations.add(TransactionOperation.opCheckExists("/test/child"));
        operations.add(TransactionOperation.opCheckExists("/test/deep/nested"));
        operations.add(TransactionOperation.opAdd("/test/transaction", "transaction"));
        zkRegCenter.executeInTransaction(operations);
        assertThat(zkRegCenter.getDirectly("/test/transaction"), is("transaction"));
    }
    
    @Test
    void assertCompareAndSetReplacesOnlyExpectedValue() {
        zkRegCenter.persist("/test/counter", "1");
        assertTrue(zkRegCenter.compareAndSet("/test/counter", "1", "2"));
        assertFalse(zkRegCenter.compareAndSet("/test/counter", "1", "3"));
        assertThat(zkRegCenter.getDirectly("/test/counter"), is("2"));
    }
    
    @Test
    void assertCompareAndSetCreatesOnlyAbsentNode() {
        assertTrue(zkRegCenter.compareAndSet("/test/absent/counter", null, "1"));
        assertFalse(zkRegCenter.compareAndSet("/test/absent/counter", null, "2"));
        assertThat(zkRegCenter.getDirectly("/test/absent/counter"), is("1"));
        assertFalse(zkRegCenter.compareAndSet("/test/absent/missing", "1", "2"));
        assertNull(zkRegCenter.getDirectly("/test/absent/missing"));
    }
    
    @Test
    void assertExecuteInTransactionFailed() throws Exception {
        List<TransactionOperation> operations = new ArrayList<>(3);
        operations.add(TransactionOperation.opAdd("/test/shouldnotexists", ""));
        operations.add(TransactionOperation.opCheckExists("/test/notexists"));
        try {
            zkRegCenter.executeInTransaction(operations);
        } catch (KeeperException ignored) {
        }
        assertFalse(zkRegCenter.isExisted("/test/shouldnotexists"));
    }
}
