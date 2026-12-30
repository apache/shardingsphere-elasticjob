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

import io.etcd.jetcd.ByteSequence;
import io.etcd.jetcd.KV;
import io.etcd.jetcd.options.CompactOption;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Test of a watch of {@link EtcdRegistryCenter} which a real etcd ends, which is skipped if Docker does not run Linux containers.
 */
@EnabledIf("isLinuxContainerAvailable")
class EtcdRegistryCenterWatchRecoveryTest {
    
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
    void assertWatchReportsChangesAfterHistoryIsCompacted() throws IOException, InterruptedException, ExecutionException {
        try (EtcdTcpProxy proxy = new EtcdTcpProxy(etcdContainer.getMappedPort(2379))) {
            EtcdRegistryCenter observer = createRegistryCenter(proxy.getServerLists());
            EtcdRegistryCenter writer = createRegistryCenter("http://127.0.0.1:" + etcdContainer.getMappedPort(2379));
            writer.persist("/job/removed", "old");
            List<String> events = new CopyOnWriteArrayList<>();
            observer.watch("/job", event -> events.add(event.getType() + " " + event.getKey() + "=" + event.getValue()), null);
            writer.persist("/job/config", "a");
            Awaitility.await().atMost(60L, TimeUnit.SECONDS).until(() -> events.contains("ADDED /job/config=a"));
            proxy.dropConnections();
            writer.remove("/job/removed");
            writer.update("/job/config", "b");
            writer.persist("/other", "value");
            writer.persist("/other", "value");
            KV kvClient = writer.getClient().getKVClient();
            long revision = kvClient.get(ByteSequence.from("/other", StandardCharsets.UTF_8)).get().getHeader().getRevision();
            kvClient.compact(revision, CompactOption.DEFAULT).get();
            proxy.allowConnections();
            Awaitility.await().atMost(60L, TimeUnit.SECONDS).until(() -> events.contains("UPDATED /job/config=b") && events.contains("DELETED /job/removed=old"));
            writer.update("/job/config", "c");
            Awaitility.await().atMost(60L, TimeUnit.SECONDS).until(() -> events.contains("UPDATED /job/config=c"));
            observer.close();
            writer.close();
        }
    }
    
    private EtcdRegistryCenter createRegistryCenter(final String serverLists) {
        EtcdRegistryCenter result = new EtcdRegistryCenter(new EtcdConfiguration(serverLists, "test"));
        result.init();
        return result;
    }
}
