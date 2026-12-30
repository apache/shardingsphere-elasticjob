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

import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ZookeeperRegistryCenterExecuteInLeaderTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void setUp() {
        EMBED_TESTING_SERVER.start();
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), ZookeeperRegistryCenterExecuteInLeaderTest.class.getName());
        zkRegCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
        zookeeperConfiguration.setConnectionTimeoutMilliseconds(30000);
        zkRegCenter.init();
    }
    
    @AfterAll
    static void tearDown() {
        zkRegCenter.close();
    }
    
    @Test
    @Timeout(value = 10000L, unit = TimeUnit.MILLISECONDS)
    void assertExecuteInLeader() throws InterruptedException {
        final int threads = 10;
        CountDownLatch countDownLatch = new CountDownLatch(threads);
        SerialOnlyExecutionCallback serialOnlyExecutionCallback = new SerialOnlyExecutionCallback(countDownLatch, Thread.currentThread());
        ExecutorService executorService = Executors.newFixedThreadPool(threads);
        for (int i = 0; i < threads; i++) {
            executorService.execute(() -> zkRegCenter.executeInLeader("/leader", serialOnlyExecutionCallback));
        }
        executorService.shutdown();
        countDownLatch.await();
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertExecuteInLeaderFailsWhenRegistryCenterIsClosedWhileWaitingForLatch() throws InterruptedException {
        ZookeeperRegistryCenter waiting = new ZookeeperRegistryCenter(
                new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), ZookeeperRegistryCenterExecuteInLeaderTest.class.getName()));
        waiting.init();
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> zkRegCenter.executeInLeader("/closed_leader", () -> {
            holding.countDown();
            try {
                release.await();
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }));
        holder.setDaemon(true);
        holder.start();
        AtomicBoolean executed = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread waiter = new Thread(() -> waiting.executeInLeader("/closed_leader", () -> executed.set(true)));
        waiter.setDaemon(true);
        waiter.setUncaughtExceptionHandler((thread, ex) -> failure.set(ex));
        try {
            holding.await();
            waiter.start();
            // The waiter is in line for the latch once its node is there.
            while (2 > zkRegCenter.getNumChildren("/closed_leader")) {
                Thread.sleep(10L);
            }
            waiting.close();
            waiter.join(10000L);
            assertFalse(waiter.isAlive());
            assertFalse(executed.get());
            assertThat(failure.get(), instanceOf(RegException.class));
        } finally {
            release.countDown();
            holder.join();
        }
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertGiveUpWaitForLatch() throws InterruptedException {
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> zkRegCenter.executeInLeader("/give_up_leader", () -> {
            holding.countDown();
            try {
                release.await();
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }));
        holder.setDaemon(true);
        holder.start();
        holding.await();
        AtomicBoolean executed = new AtomicBoolean();
        try {
            zkRegCenter.executeInLeader("/give_up_leader", () -> executed.set(true), () -> true);
            org.junit.jupiter.api.Assertions.assertFalse(executed.get());
            org.junit.jupiter.api.Assertions.assertFalse(Thread.currentThread().isInterrupted());
        } finally {
            release.countDown();
            holder.join();
        }
        // The latch which has been given up does not keep the next one from the leadership.
        zkRegCenter.executeInLeader("/give_up_leader", () -> executed.set(true), () -> false);
        org.junit.jupiter.api.Assertions.assertTrue(executed.get());
    }
    
    @RequiredArgsConstructor
    private static class SerialOnlyExecutionCallback implements LeaderExecutionCallback {
        
        private final AtomicBoolean executing = new AtomicBoolean(false);
        
        private final CountDownLatch countDownLatch;
        
        private final Thread waitingThread;
        
        @Override
        public void execute() {
            if (executing.get() || !executing.compareAndSet(false, true)) {
                handleConcurrentExecution();
            }
            try {
                Thread.sleep(100L);
            } catch (final InterruptedException ex) {
                waitingThread.interrupt();
            }
            countDownLatch.countDown();
            if (!executing.compareAndSet(true, false)) {
                handleConcurrentExecution();
            }
        }
        
        private void handleConcurrentExecution() {
            waitingThread.interrupt();
            throw new IllegalStateException("Callback is executing concurrently");
        }
    }
}
