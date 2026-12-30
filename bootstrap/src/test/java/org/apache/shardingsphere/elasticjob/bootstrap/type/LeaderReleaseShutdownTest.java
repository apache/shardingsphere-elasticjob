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
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.stubbing.Answer;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;

class LeaderReleaseShutdownTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void init() {
        EMBED_TESTING_SERVER.start();
        zkRegCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), LeaderReleaseShutdownTest.class.getSimpleName()));
        zkRegCenter.init();
    }
    
    @AfterAll
    static void tearDown() {
        zkRegCenter.close();
    }
    
    @Test
    void assertInstanceWhichIsShutDownIsNotElectedAgain() {
        String jobName = "test_leader_after_shutdown";
        AtomicBoolean shuttingDown = new AtomicBoolean();
        CountDownLatch electing = new CountDownLatch(1);
        CountDownLatch shutdownReturned = new CountDownLatch(1);
        CountDownLatch electionWritten = new CountDownLatch(1);
        Answer<Object> delegate = AdditionalAnswers.delegatesTo(zkRegCenter);
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class, invocation -> {
            String method = invocation.getMethod().getName();
            // A leader which is elected during the shutdown is written only after the shutdown.
            if (shuttingDown.get() && "persistEphemeral".equals(method) && invocation.<String>getArgument(0).endsWith("/leader/election/instance")) {
                electing.countDown();
                Uninterruptibles.awaitUninterruptibly(shutdownReturned, 30L, TimeUnit.SECONDS);
                Object result = delegate.answer(invocation);
                electionWritten.countDown();
                return result;
            }
            // Gives the listeners of the job the time to react to the removal of the leader.
            if (shuttingDown.get() && "remove".equals(method) && invocation.<String>getArgument(0).contains("/instances/")) {
                Uninterruptibles.awaitUninterruptibly(electing, 3L, TimeUnit.SECONDS);
            }
            return delegate.answer(invocation);
        });
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).build());
        shuttingDown.set(true);
        bootstrap.shutdown();
        shutdownReturned.countDown();
        if (0L == electing.getCount()) {
            Uninterruptibles.awaitUninterruptibly(electionWritten, 30L, TimeUnit.SECONDS);
        }
        assertFalse(zkRegCenter.isExisted("/" + jobName + "/leader/election/instance"));
    }
}
