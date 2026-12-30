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

package org.apache.shardingsphere.elasticjob.bootstrap.type;

import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailoverClaimShutdownTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void init() {
        EMBED_TESTING_SERVER.start();
        zkRegCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), FailoverClaimShutdownTest.class.getSimpleName()));
        zkRegCenter.init();
    }
    
    @AfterAll
    static void tearDown() {
        zkRegCenter.close();
    }
    
    @Test
    void assertShutdownHandsBackClaimedItemWhichHasNotStarted() throws InterruptedException {
        String jobName = "test_shutdown_with_claimed_failover_item";
        CountDownLatch firstRun = new CountDownLatch(1);
        HoldFailoverRunListener listener = new HoldFailoverRunListener();
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> firstRun.countDown(),
                JobConfiguration.newBuilder(jobName, 1).failover(true).monitorExecution(true).jobListenerTypes("HOLD_FAILOVER").build(), Collections.singletonList(listener));
        try {
            bootstrap.execute();
            assertTrue(firstRun.await(30L, TimeUnit.SECONDS));
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).untilAsserted(() -> assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/0/running")));
            // The item of a crashed instance, which is claimed at the end of the next run.
            zkRegCenter.persist("/" + jobName + "/leader/failover/items/0", "");
            bootstrap.execute();
            assertTrue(listener.held.await(30L, TimeUnit.SECONDS));
            bootstrap.shutdown();
        } finally {
            listener.release.countDown();
        }
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).untilAsserted(() -> {
            assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/0/failover"));
            assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/0/failovering"));
            assertFalse(zkRegCenter.isExisted("/" + jobName + "/sharding/0/running"));
            assertTrue(zkRegCenter.isExisted("/" + jobName + "/leader/failover/items/0"));
        });
    }
    
    // Holds the failover run after it has claimed its sharding item and before the item starts.
    private static final class HoldFailoverRunListener implements ElasticJobListener {
        
        private final CountDownLatch held = new CountDownLatch(1);
        
        private final CountDownLatch release = new CountDownLatch(1);
        
        @Override
        public void beforeJobExecuted(final ShardingContexts shardingContexts) {
            if (shardingContexts.getTaskId().contains("@-@FAILOVER@-@")) {
                held.countDown();
                Uninterruptibles.awaitUninterruptibly(release, 60L, TimeUnit.SECONDS);
            }
        }
        
        @Override
        public void afterJobExecuted(final ShardingContexts shardingContexts) {
        }
        
        @Override
        public String getType() {
            return "HOLD_FAILOVER";
        }
    }
}
