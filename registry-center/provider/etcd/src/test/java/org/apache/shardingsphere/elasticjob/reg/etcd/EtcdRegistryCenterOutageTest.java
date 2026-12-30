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

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Test of {@link EtcdRegistryCenter} which cannot reach a real etcd, which is skipped if Docker does not run Linux containers.
 */
@EnabledIf("isLinuxContainerAvailable")
class EtcdRegistryCenterOutageTest {
    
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
    void assertRequestsEndWhileEtcdCannotBeReached() throws IOException {
        try (EtcdTcpProxy proxy = new EtcdTcpProxy(etcdContainer.getMappedPort(2379))) {
            EtcdRegistryCenter registryCenter = createRegistryCenter(proxy, 3000L);
            // A dropped connection can fail a request at once, so the connection is stalled, which leaves the request unanswered.
            proxy.stallConnections();
            // The requests wait without end without a deadline, so the generous timeout only ends a failing test.
            CompletableFuture<String> actual = CompletableFuture.supplyAsync(() -> registryCenter.getDirectly("/key"));
            assertDoesNotThrow(() -> assertNull(actual.get(60L, TimeUnit.SECONDS)));
            registryCenter.close();
        }
    }
    
    // The registry center gives up on a pending request before it closes the client, unless the request is sent while it is being closed.
    // So the client is closed here, which is what such a request sees.
    @Test
    void assertPendingRequestEndsWhenClientIsClosed() throws IOException {
        try (EtcdTcpProxy proxy = new EtcdTcpProxy(etcdContainer.getMappedPort(2379))) {
            EtcdRegistryCenter registryCenter = createRegistryCenter(proxy, 30000L);
            proxy.stallConnections();
            CompletableFuture<String> pending = CompletableFuture.supplyAsync(() -> registryCenter.getDirectly("/key"));
            assertThrows(TimeoutException.class, () -> pending.get(1L, TimeUnit.SECONDS));
            registryCenter.getClient().close();
            assertDoesNotThrow(() -> assertNull(pending.get(60L, TimeUnit.SECONDS)));
            registryCenter.close();
        }
    }
    
    private EtcdRegistryCenter createRegistryCenter(final EtcdTcpProxy proxy, final long timeoutMilliseconds) {
        EtcdConfiguration config = new EtcdConfiguration(proxy.getServerLists(), "test");
        config.setConnectionTimeoutMilliseconds(timeoutMilliseconds);
        EtcdRegistryCenter result = new EtcdRegistryCenter(config);
        result.init();
        return result;
    }
}
