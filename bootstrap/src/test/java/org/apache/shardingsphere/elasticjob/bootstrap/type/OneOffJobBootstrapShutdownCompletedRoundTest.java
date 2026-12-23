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
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OneOffJobBootstrapShutdownCompletedRoundTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void init() {
        EMBED_TESTING_SERVER.start();
        zkRegCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), OneOffJobBootstrapShutdownCompletedRoundTest.class.getSimpleName()));
        zkRegCenter.init();
    }
    
    @AfterAll
    static void tearDown() {
        zkRegCenter.close();
    }
    
    @Test
    void assertShutdownCountsCompletedRoundOfShardingItemWhichReturnsAfterShutdown() throws InterruptedException {
        String jobName = "test_one_off_job_shutdown_then_round_is_counted";
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
            started.countDown();
            // The shutdown interrupts the thread, which goes on waiting, and returns with the interrupt flag set.
            Uninterruptibles.awaitUninterruptibly(release);
        }, JobConfiguration.newBuilder(jobName, 1).build());
        try {
            bootstrap.execute();
            assertTrue(started.await(30L, TimeUnit.SECONDS));
            bootstrap.shutdown();
            release.countDown();
            // The jobs which depend on the job see the round, even though it completed after the shutdown.
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertThat(zkRegCenter.getDirectly("/" + jobName + "/dependency/completed/0"), is("1")));
        } finally {
            release.countDown();
        }
    }
}
