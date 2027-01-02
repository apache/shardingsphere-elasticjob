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

import org.apache.curator.framework.recipes.cache.CuratorCache;
import org.apache.curator.test.InstanceSpec;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.zookeeper.server.ServerCnxnFactory;
import org.apache.zookeeper.server.ZooKeeperServer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ZookeeperRegistryCenterServerWatchTest {
    
    private static final int RACE_ATTEMPTS = 500;
    
    private static int port;
    
    private static File dataDirectory;
    
    private static ZooKeeperServer server;
    
    private static ServerCnxnFactory serverConnectionFactory;
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void setUp(@TempDir final File directory) throws IOException, InterruptedException {
        port = InstanceSpec.getRandomPort();
        dataDirectory = directory;
        server = new ZooKeeperServer(directory, directory, 2000);
        serverConnectionFactory = ServerCnxnFactory.createFactory(port, 10);
        serverConnectionFactory.startup(server);
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration("localhost:" + port, ZookeeperRegistryCenterServerWatchTest.class.getSimpleName());
        zookeeperConfiguration.setConnectionTimeoutMilliseconds(30000);
        // Curator sends no request again, so a request which is made while the server is down fails for good.
        zookeeperConfiguration.setMaxRetries(0);
        zkRegCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
        zkRegCenter.init();
    }
    
    @AfterAll
    static void tearDown() throws IOException {
        zkRegCenter.close();
        serverConnectionFactory.shutdown();
        server.shutdown();
        // The server keeps its transaction log open, and Windows cannot delete the directory of an open file.
        server.getTxnLogFactory().close();
    }
    
    @Test
    void assertEvictCacheDataRemovesWatchOfServer() {
        zkRegCenter.addCacheData("/evicted_job");
        awaitServerWatch("/evicted_job", true);
        zkRegCenter.evictCacheData("/evicted_job");
        awaitServerWatch("/evicted_job", false);
    }
    
    @Test
    void assertRemoveDataListenersRemovesWatchOfServer() {
        zkRegCenter.watch("/watched_key", event -> {
        }, null);
        awaitServerWatch("/watched_key", true);
        zkRegCenter.removeDataListeners("/watched_key");
        awaitServerWatch("/watched_key", false);
    }
    
    @Test
    void assertEvictCacheDataKeepsWatchWhichIsStillUsed() throws InterruptedException {
        CountDownLatch changed = new CountDownLatch(1);
        zkRegCenter.watch("/shared_key", event -> changed.countDown(), null);
        zkRegCenter.addCacheData("/shared_key");
        awaitServerWatch("/shared_key", true);
        zkRegCenter.evictCacheData("/shared_key");
        zkRegCenter.persist("/shared_key", "value");
        assertTrue(changed.await(10L, TimeUnit.SECONDS));
    }
    
    @Test
    void assertEvictCacheDataRemovesWatchOfServerAfterReconnection() throws IOException, InterruptedException {
        zkRegCenter.addCacheData("/unreachable_job");
        awaitServerWatch("/unreachable_job", true);
        serverConnectionFactory.shutdown();
        zkRegCenter.evictCacheData("/unreachable_job");
        // Long enough for an attempt to reconnect to fail, which fails the requests that wait to be sent.
        Thread.sleep(3000L);
        restartServer();
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> zkRegCenter.getClient().getZookeeperClient().isConnected());
        zkRegCenter.isExisted("/unreachable_job");
        awaitServerWatch("/unreachable_job", false);
    }
    
    @Test
    void assertEvictCacheDataDoesNotFailWhileTheRegistryCenterIsClosed() {
        ScheduledExecutorService closedExecutor = mock(ScheduledExecutorService.class);
        when(closedExecutor.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenThrow(RejectedExecutionException.class);
        zkRegCenter.addCacheData("/closing_job");
        Object executor = ReflectionUtils.getFieldValue(zkRegCenter, "sessionLossReporter");
        ReflectionUtils.setFieldValue(zkRegCenter, "sessionLossReporter", closedExecutor);
        try {
            assertDoesNotThrow(() -> zkRegCenter.evictCacheData("/closing_job"));
        } finally {
            ReflectionUtils.setFieldValue(zkRegCenter, "sessionLossReporter", executor);
        }
    }
    
    // The longer outage lasts beyond the time at which the removal is first made again.
    @ParameterizedTest
    @ValueSource(longs = {1000L, 8000L})
    void assertEvictCacheDataRemovesWatchWhichIsStillBeingAddedWhenConnectionIsLost(final long outageMilliseconds) throws IOException, InterruptedException {
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration("localhost:" + port, ZookeeperRegistryCenterServerWatchTest.class.getSimpleName());
        // Curator sends a request again after a connection loss, unlike that of the other tests.
        ZookeeperRegistryCenter retryingRegCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
        retryingRegCenter.init();
        try {
            retryingRegCenter.addCacheData("/still_being_added_job");
            // Stopped at once, so that the server does not confirm the watch.
            serverConnectionFactory.shutdown();
            retryingRegCenter.evictCacheData("/still_being_added_job");
            Thread.sleep(outageMilliseconds);
            restartServer();
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> retryingRegCenter.getClient().getZookeeperClient().isConnected());
            // Long enough for the request which adds the watch to arrive, and for the removal to be made again after it.
            Thread.sleep(zookeeperConfiguration.getMaxSleepTimeMilliseconds() + 2000L);
            awaitServerWatch("/still_being_added_job", false);
        } finally {
            retryingRegCenter.close();
        }
    }
    
    private void restartServer() throws IOException, InterruptedException {
        server.getTxnLogFactory().close();
        server = new ZooKeeperServer(dataDirectory, dataDirectory, 2000);
        serverConnectionFactory = ServerCnxnFactory.createFactory(port, 10);
        serverConnectionFactory.startup(server);
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> zkRegCenter.getClient().getZookeeperClient().isConnected());
    }
    
    @Test
    void assertCacheAddedWhileThePreviousOneIsEvictedKeepsWatch() throws InterruptedException, ExecutionException {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < RACE_ATTEMPTS; i++) {
                String key = "/added_again_" + i;
                zkRegCenter.addCacheData(key);
                runTogether(executor, () -> zkRegCenter.evictCacheData(key), () -> zkRegCenter.addCacheData(key));
            }
        } finally {
            executor.shutdownNow();
        }
        awaitServerWatchesOfOpenCaches("caches");
    }
    
    @Test
    void assertWatchStartedWhileTheCacheIsEvictedKeepsWatch() throws InterruptedException, ExecutionException {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < RACE_ATTEMPTS; i++) {
                String key = "/watched_again_" + i;
                zkRegCenter.addCacheData(key);
                runTogether(executor, () -> zkRegCenter.evictCacheData(key), () -> zkRegCenter.watch(key, event -> {
                }, null));
            }
        } finally {
            executor.shutdownNow();
        }
        awaitServerWatchesOfOpenCaches("watchCaches");
    }
    
    private void runTogether(final ExecutorService executor, final Runnable first, final Runnable second) throws InterruptedException, ExecutionException {
        CyclicBarrier barrier = new CyclicBarrier(2);
        Future<?> firstResult = executor.submit(() -> {
            await(barrier);
            first.run();
        });
        Future<?> secondResult = executor.submit(() -> {
            await(barrier);
            second.run();
        });
        firstResult.get();
        secondResult.get();
    }
    
    private void await(final CyclicBarrier barrier) {
        try {
            barrier.await();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            throw new IllegalStateException(ex);
        }
    }
    
    @SuppressWarnings("unchecked")
    private void awaitServerWatchesOfOpenCaches(final String fieldName) {
        Map<String, CuratorCache> openCaches = (Map<String, CuratorCache>) ReflectionUtils.getFieldValue(zkRegCenter, fieldName);
        for (String each : openCaches.keySet()) {
            awaitServerWatch(each.substring(0, each.length() - 1), true);
        }
    }
    
    private void awaitServerWatch(final String key, final boolean expected) {
        String path = "/" + ZookeeperRegistryCenterServerWatchTest.class.getSimpleName() + key;
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> expected == server.getZKDatabase().getDataTree().getWatchesByPath().hasSessions(path));
    }
}
