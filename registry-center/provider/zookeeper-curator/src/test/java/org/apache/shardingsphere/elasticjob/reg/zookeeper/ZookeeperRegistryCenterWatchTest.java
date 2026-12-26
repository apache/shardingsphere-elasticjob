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

import org.apache.curator.utils.ThreadUtils;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.env.RegistryCenterEnvironmentPreparer;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZookeeperRegistryCenterWatchTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void setUp() {
        EMBED_TESTING_SERVER.start();
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), ZookeeperRegistryCenterWatchTest.class.getName());
        zkRegCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
        zookeeperConfiguration.setConnectionTimeoutMilliseconds(30000);
        zkRegCenter.init();
        RegistryCenterEnvironmentPreparer.persist(zkRegCenter);
    }
    
    @AfterAll
    static void tearDown() {
        zkRegCenter.close();
    }
    
    @Test
    @Timeout(value = 120000L, unit = TimeUnit.MILLISECONDS)
    void assertCloseWithActiveCacheAndWatchDoesNotThrow() throws InterruptedException {
        // Smoke test only: close() keeps a 500 ms wait for Curator's cache, so keep the iteration count small. The asynchronous watcher removal cannot be asserted here.
        for (int i = 0; i < 3; i++) {
            ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(),
                    ZookeeperRegistryCenterWatchTest.class.getName() + "-close-race-" + i);
            zookeeperConfiguration.setConnectionTimeoutMilliseconds(30000);
            ZookeeperRegistryCenter regCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
            try {
                regCenter.init();
                String key = "/test-close-race-" + i;
                regCenter.addCacheData(key);
                CountDownLatch watchReady = new CountDownLatch(1);
                regCenter.watch(key, event -> watchReady.countDown(), null);
                regCenter.persist(key, "value");
                assertTrue(watchReady.await(5000L, TimeUnit.MILLISECONDS));
                assertDoesNotThrow(regCenter::close);
            } finally {
                regCenter.close();
            }
        }
    }
    
    @Test
    @Timeout(value = 20000L, unit = TimeUnit.MILLISECONDS)
    void assertWatchPathWhichDoesNotExistYet() throws InterruptedException {
        String key = "/test-watch-uncached-absent";
        CountDownLatch configCreated = new CountDownLatch(1);
        // The path is not cached, and it does not exist yet, so the watch is started on a cache of its own, which sees the path when it is created.
        zkRegCenter.watch(key, event -> {
            if (DataChangedEvent.Type.ADDED == event.getType() && (key + "/config").equals(event.getKey())) {
                configCreated.countDown();
            }
        }, null);
        zkRegCenter.persist(key + "/config", "yaml");
        assertTrue(configCreated.await(10000L, TimeUnit.MILLISECONDS));
        zkRegCenter.removeDataListeners(key);
        zkRegCenter.remove(key);
    }
    
    @Test
    @Timeout(value = 20000L, unit = TimeUnit.MILLISECONDS)
    void assertWatchSeesReplacedEphemeralNodeRemovedAndAdded() throws InterruptedException {
        String key = "/test-watch-replaced";
        BlockingQueue<DataChangedEvent.Type> actual = new LinkedBlockingQueue<>();
        zkRegCenter.watch(key, event -> {
            if ((key + "/node").equals(event.getKey())) {
                actual.add(event.getType());
            }
        }, null);
        zkRegCenter.persistEphemeral(key + "/node", "old");
        assertThat(actual.take(), is(DataChangedEvent.Type.ADDED));
        zkRegCenter.persistEphemeral(key + "/node", "new");
        assertThat(actual.take(), is(DataChangedEvent.Type.DELETED));
        assertThat(actual.take(), is(DataChangedEvent.Type.ADDED));
        zkRegCenter.removeDataListeners(key);
        zkRegCenter.remove(key);
    }
    
    @Test
    @Timeout(value = 10000L, unit = TimeUnit.MILLISECONDS)
    void assertWatchWithoutExecutor() throws InterruptedException {
        CountDownLatch waitingForCountDownValue = new CountDownLatch(1);
        String key = "/test-watch-without-executor";
        zkRegCenter.addCacheData(key);
        CountDownLatch waitingForWatchReady = new CountDownLatch(1);
        zkRegCenter.watch(key, event -> {
            waitingForWatchReady.countDown();
            if (DataChangedEvent.Type.UPDATED == event.getType() && "countDown".equals(event.getValue())) {
                waitingForCountDownValue.countDown();
            }
        }, null);
        zkRegCenter.persist(key, "");
        waitingForWatchReady.await();
        zkRegCenter.update(key, "countDown");
        waitingForCountDownValue.await();
    }
    
    @Test
    @Timeout(value = 10000L, unit = TimeUnit.MILLISECONDS)
    void assertWatchWithExecutor() throws InterruptedException {
        CountDownLatch waitingForCountDownValue = new CountDownLatch(1);
        String key = "/test-watch-with-executor";
        zkRegCenter.addCacheData(key);
        CountDownLatch waitingForWatchReady = new CountDownLatch(1);
        String threadNamePrefix = "ListenerNotify";
        ThreadFactory threadFactory = ThreadUtils.newGenericThreadFactory(threadNamePrefix);
        ExecutorService executor = Executors.newSingleThreadExecutor(threadFactory);
        zkRegCenter.watch(key, event -> {
            assertThat(Thread.currentThread().getName(), startsWith(threadNamePrefix));
            waitingForWatchReady.countDown();
            if (DataChangedEvent.Type.UPDATED == event.getType() && "countDown".equals(event.getValue())) {
                waitingForCountDownValue.countDown();
            }
        }, executor);
        zkRegCenter.persist(key, "");
        waitingForWatchReady.await();
        zkRegCenter.update(key, "countDown");
        waitingForCountDownValue.await();
        executor.shutdown();
    }
}
