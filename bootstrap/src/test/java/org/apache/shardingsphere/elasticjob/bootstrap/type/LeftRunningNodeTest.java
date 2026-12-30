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
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.stubbing.Answer;

import java.util.Collection;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class LeftRunningNodeTest {
    
    private MemoryRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        regCenter = new MemoryRegistryCenter(new MemoryConfiguration("left-running-node-" + System.nanoTime()));
        regCenter.init();
    }
    
    @AfterEach
    void tearDown() {
        regCenter.close();
    }
    
    @Test
    void assertShardingItemIsExecutedAgainAfterRemovalOfItsRunningNodeFailed() {
        AtomicBoolean failOnce = new AtomicBoolean(true);
        Answer<Object> delegate = AdditionalAnswers.delegatesTo(regCenter);
        CoordinatorRegistryCenter failingRegCenter = mock(CoordinatorRegistryCenter.class, invocation -> {
            if ("removeIfEquals".equals(invocation.getMethod().getName()) && invocation.<String>getArgument(0).endsWith("/running") && failOnce.getAndSet(false)) {
                throw new RegException(new IllegalStateException("registry center is not available"));
            }
            return delegate.answer(invocation);
        });
        AtomicInteger executed = new AtomicInteger();
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(failingRegCenter, (SimpleJob) shardingContext -> executed.incrementAndGet(),
                JobConfiguration.newBuilder("left_running_node_job", 1).cron("0/1 * * * * ?").build());
        try {
            bootstrap.schedule();
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> executed.get() > 1);
        } finally {
            bootstrap.shutdown();
        }
    }
    
    @Test
    void assertDroppedShardingItemIsExecutedByNewSchedulerOfJob() throws InterruptedException {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("restarted_job", 2).cron("0/1 * * * * ?").jobExecutorThreadPoolSizeProviderType("SINGLE_THREAD")
                .failover(true).monitorExecution(true).maxWaitMillis(120_000L).overwrite(true).build();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ScheduleJobBootstrap first = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(release);
        }, jobConfig);
        try {
            first.schedule();
            assertTrue(started.await(30L, TimeUnit.SECONDS));
            // One item is executing and the other one waits for the only thread of the job.
            first.shutdown();
        } finally {
            release.countDown();
        }
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> 1 == countRunningNodes());
        Collection<Integer> executed = new ConcurrentLinkedQueue<>();
        ScheduleJobBootstrap second = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> executed.add(shardingContext.getShardingItem()), jobConfig);
        try {
            second.schedule();
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> executed.contains(0) && executed.contains(1));
        } finally {
            second.shutdown();
        }
    }
    
    private int countRunningNodes() {
        int result = 0;
        for (int i = 0; i < 2; i++) {
            if (regCenter.isExisted("/restarted_job/sharding/" + i + "/running")) {
                result++;
            }
        }
        return result;
    }
}
