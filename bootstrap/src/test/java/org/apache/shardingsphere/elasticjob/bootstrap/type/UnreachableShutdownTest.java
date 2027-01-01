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
import org.apache.curator.test.TestingServer;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnreachableShutdownTest {
    
    @Test
    void assertNodesAreRemovedOnceRegistryCenterIsReachableAfterShutdown() throws Exception {
        String jobName = "test_shutdown_while_unreachable";
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (TestingServer server = new TestingServer()) {
            ZookeeperConfiguration config = new ZookeeperConfiguration(server.getConnectString(), UnreachableShutdownTest.class.getSimpleName());
            config.setConnectionTimeoutMilliseconds(500);
            config.setMaxRetries(1);
            config.setBaseSleepTimeMilliseconds(100);
            // init() waits up to maxSleepTimeMilliseconds * maxRetries for the first connection.
            // The single retry during the outage still sleeps for the 100 ms base interval.
            config.setMaxSleepTimeMilliseconds(10_000);
            ZookeeperRegistryCenter regCenter = new ZookeeperRegistryCenter(config);
            regCenter.init();
            OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
                started.countDown();
                Uninterruptibles.awaitUninterruptibly(release);
            }, JobConfiguration.newBuilder(jobName, 1).build());
            try {
                bootstrap.execute();
                assertTrue(started.await(30L, TimeUnit.SECONDS));
                server.stop();
                bootstrap.shutdown();
                release.countDown();
                server.restart();
                Awaitility.await().atMost(30L, TimeUnit.SECONDS).ignoreExceptions().untilAsserted(() -> {
                    assertTrue(regCenter.getChildrenKeys("/" + jobName + "/instances").isEmpty());
                    assertFalse(regCenter.isExisted("/" + jobName + "/leader/election/instance"));
                    assertFalse(regCenter.isExisted("/" + jobName + "/sharding/0/running"));
                });
            } finally {
                release.countDown();
                regCenter.close();
            }
        }
    }
}
