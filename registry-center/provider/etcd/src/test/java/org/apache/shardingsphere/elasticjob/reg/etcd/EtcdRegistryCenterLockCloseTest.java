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

package org.apache.shardingsphere.elasticjob.reg.etcd;

import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test of closing {@link EtcdRegistryCenter} which waits for a leader latch of a real etcd, which is skipped if Docker does not run Linux containers.
 */
@EnabledIf("isLinuxContainerAvailable")
class EtcdRegistryCenterLockCloseTest {
    
    private static GenericContainer<?> etcdContainer;
    
    static boolean isLinuxContainerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable() && "linux".equalsIgnoreCase(DockerClientFactory.instance().getInfo().getOsType());
    }
    
    @BeforeAll
    static void startEtcd() {
        etcdContainer = new GenericContainer<>(DockerImageName.parse("quay.io/coreos/etcd:v3.5.18"))
                .withExposedPorts(2379)
                .withCommand("etcd", "--advertise-client-urls", "http://0.0.0.0:2379", "--listen-client-urls", "http://0.0.0.0:2379")
                .waitingFor(Wait.forLogMessage(".*ready to serve client requests.*", 1));
        etcdContainer.start();
    }
    
    @AfterAll
    static void stopEtcd() {
        if (null != etcdContainer) {
            etcdContainer.stop();
        }
    }
    
    @Test
    void assertWaitForLatchEndsWhenRegistryCenterIsClosed() throws InterruptedException {
        EtcdRegistryCenter holder = createRegistryCenter();
        EtcdRegistryCenter waiter = createRegistryCenter();
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        final CompletableFuture<Void> held = CompletableFuture.runAsync(() -> holder.executeInLeader("/leader/latch", () -> {
            holding.countDown();
            try {
                release.await();
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }));
        holding.await();
        AtomicBoolean executed = new AtomicBoolean();
        CompletableFuture<Void> waiting = CompletableFuture.runAsync(() -> waiter.executeInLeader("/leader/latch", () -> executed.set(true)));
        assertThrows(TimeoutException.class, () -> waiting.get(2L, TimeUnit.SECONDS));
        waiter.close();
        // The generous timeout only ends a failing test.
        ExecutionException actual = assertThrows(ExecutionException.class, () -> waiting.get(60L, TimeUnit.SECONDS));
        assertThat(actual.getCause(), instanceOf(RegException.class));
        assertFalse(executed.get());
        release.countDown();
        held.join();
        holder.close();
    }
    
    @Test
    void assertLatchCanBeHeldAfterRegistryCenterIsInitializedAgain() {
        EtcdRegistryCenter registryCenter = createRegistryCenter();
        registryCenter.close();
        registryCenter.init();
        AtomicBoolean executed = new AtomicBoolean();
        registryCenter.executeInLeader("/leader/again", () -> executed.set(true));
        assertTrue(executed.get());
        registryCenter.close();
    }
    
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertGiveUpWaitForLatch() throws InterruptedException {
        EtcdRegistryCenter holder = createRegistryCenter();
        EtcdRegistryCenter waiter = createRegistryCenter();
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        final CompletableFuture<Void> held = CompletableFuture.runAsync(() -> holder.executeInLeader("/leader/given_up", () -> {
            holding.countDown();
            try {
                release.await();
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }));
        holding.await();
        AtomicBoolean executed = new AtomicBoolean();
        waiter.executeInLeader("/leader/given_up", () -> executed.set(true), () -> true);
        assertFalse(executed.get());
        assertFalse(Thread.currentThread().isInterrupted());
        release.countDown();
        held.join();
        // The request which has been given up neither holds the lock nor queues for it any more.
        holder.executeInLeader("/leader/given_up", () -> executed.set(true));
        assertTrue(executed.get());
        assertThat(holder.getChildrenKeys("/leader/given_up").size(), is(0));
        holder.close();
        waiter.close();
    }
    
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertGiveUpWaitForLatchWhenEtcdCannotBeReached() throws IOException, InterruptedException {
        EtcdRegistryCenter holder = createRegistryCenter();
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        final CompletableFuture<Void> held = CompletableFuture.runAsync(() -> holder.executeInLeader("/leader/unreachable", () -> {
            holding.countDown();
            try {
                release.await();
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }));
        holding.await();
        try (EtcdTcpProxy proxy = new EtcdTcpProxy(etcdContainer.getMappedPort(2379))) {
            EtcdRegistryCenter waiter = new EtcdRegistryCenter(new EtcdConfiguration(proxy.getServerLists(), "test"));
            waiter.init();
            AtomicBoolean executed = new AtomicBoolean();
            AtomicBoolean dropped = new AtomicBoolean();
            try {
                // The connection is dropped once the wait for the lock is going on, and the wait is given up then.
                waiter.executeInLeader("/leader/unreachable", () -> executed.set(true), () -> {
                    if (!dropped.getAndSet(true)) {
                        proxy.dropConnections();
                    }
                    return true;
                });
            } catch (final RegException ignored) {
                // The lock request may fail by itself before it is given up.
            }
            assertTrue(dropped.get());
            assertFalse(executed.get());
            waiter.close();
        } finally {
            release.countDown();
            held.join();
        }
        AtomicBoolean acquired = new AtomicBoolean();
        holder.executeInLeader("/leader/unreachable", () -> acquired.set(true));
        assertTrue(acquired.get());
        holder.close();
    }
    
    private EtcdRegistryCenter createRegistryCenter() {
        EtcdRegistryCenter result = new EtcdRegistryCenter(new EtcdConfiguration("http://127.0.0.1:" + etcdContainer.getMappedPort(2379), "test"));
        result.init();
        return result;
    }
}
