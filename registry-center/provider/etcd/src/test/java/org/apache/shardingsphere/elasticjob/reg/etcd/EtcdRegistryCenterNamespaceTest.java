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
import io.etcd.jetcd.Client;
import io.etcd.jetcd.KeyValue;
import io.etcd.jetcd.options.GetOption;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test of the namespace of {@link EtcdRegistryCenter} against a real etcd.
 */
@EnabledIf("isLinuxContainerAvailable")
class EtcdRegistryCenterNamespaceTest {
    
    private static GenericContainer<?> etcdContainer;
    
    private final List<EtcdRegistryCenter> registryCenters = new ArrayList<>();
    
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
    
    @AfterEach
    void tearDown() {
        registryCenters.forEach(EtcdRegistryCenter::close);
        registryCenters.clear();
    }
    
    @Test
    void assertKeysAreStoredBelowNamespace() throws Exception {
        EtcdRegistryCenter registryCenter = createRegistryCenter("/prefix/stored/");
        registryCenter.persist("/job/config", "value");
        registryCenter.persistEphemeral("/job/instances/1", "instance");
        String sequentialKey = registryCenter.persistSequential("/job/seq-", "sequential");
        assertTrue(sequentialKey.startsWith("/job/seq-"));
        assertThat(getRawKeys("/prefix/"), is(Arrays.asList("/prefix/stored/job/config", "/prefix/stored/job/instances/1", "/prefix/stored" + sequentialKey)));
    }
    
    @Test
    void assertKeysAreStoredAsTheyAreWithoutNamespace() throws Exception {
        createRegistryCenter("").persist("/noNamespaceJob/config", "value");
        assertThat(getRawKeys("/noNamespaceJob/"), is(Collections.singletonList("/noNamespaceJob/config")));
    }
    
    @Test
    void assertNamespacesDoNotShareKeys() throws Exception {
        EtcdRegistryCenter first = createRegistryCenter("tenant-a");
        EtcdRegistryCenter second = createRegistryCenter("tenant-b");
        first.persist("/job/config", "a");
        first.addCacheData("/job");
        second.addCacheData("/job");
        assertThat(first.get("/job/config"), is("a"));
        first.persist("/job/config", "changed");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> "changed".equals(first.get("/job/config")));
        first.persist("/job/config", "a");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> "a".equals(first.get("/job/config")));
        assertThat(second.get("/job/config"), is(nullValue()));
        assertFalse(second.isExisted("/job/config"));
        assertThat(second.getChildrenKeys("/job"), is(Collections.emptyList()));
        assertFalse(second.compareAndSet("/job/config", "a", "b"));
        assertFalse(second.removeIfEquals("/job/config", "a"));
        assertTrue(second.compareAndSet("/job/config", null, "b"));
        second.executeInTransaction(Arrays.asList(TransactionOperation.opCheckExists("/job/config"), TransactionOperation.opAdd("/job/added", "b")));
        assertFalse(first.isExisted("/job/added"));
        second.remove("/job");
        assertThat(first.getDirectly("/job/config"), is("a"));
        second.remove("/");
        assertThat(first.getDirectly("/job/config"), is("a"));
    }
    
    @Test
    void assertWatchReportsKeysOfItsNamespaceWithoutPrefix() {
        EtcdRegistryCenter watching = createRegistryCenter("watch-a");
        EtcdRegistryCenter other = createRegistryCenter("watch-b");
        List<String> events = new CopyOnWriteArrayList<>();
        watching.watch("/job", event -> events.add(event.getType() + " " + event.getKey() + "=" + event.getValue()), null);
        other.persist("/job/config", "other");
        watching.persist("/job/config", "value");
        watching.remove("/job/config");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> events.size() >= 2);
        assertThat(events, is(Arrays.asList(
                DataChangedEvent.Type.ADDED + " /job/config=value", DataChangedEvent.Type.DELETED + " /job/config=value")));
    }
    
    @Test
    void assertLeaderLatchesOfNamespacesAreIndependent() {
        EtcdRegistryCenter first = createRegistryCenter("latch-a");
        EtcdRegistryCenter second = createRegistryCenter("latch-b");
        List<String> executed = new CopyOnWriteArrayList<>();
        first.executeInLeader("/job/leader/latch", () -> {
            CompletableFuture<Void> secondTask = CompletableFuture.runAsync(() -> second.executeInLeader("/job/leader/latch", () -> executed.add("second")));
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(secondTask::isDone);
            executed.add("first");
        });
        assertThat(executed, is(Arrays.asList("second", "first")));
    }
    
    private EtcdRegistryCenter createRegistryCenter(final String namespace) {
        EtcdRegistryCenter result = new EtcdRegistryCenter(new EtcdConfiguration(getServerLists(), namespace));
        result.init();
        registryCenters.add(result);
        return result;
    }
    
    private String getServerLists() {
        return "http://127.0.0.1:" + etcdContainer.getMappedPort(2379);
    }
    
    private List<String> getRawKeys(final String prefix) throws Exception {
        ByteSequence bytes = ByteSequence.from(prefix, StandardCharsets.UTF_8);
        try (Client client = Client.builder().endpoints(getServerLists()).build()) {
            return client.getKVClient().get(bytes, GetOption.newBuilder().withPrefix(bytes).build()).get(10L, TimeUnit.SECONDS).getKvs()
                    .stream().map(KeyValue::getKey).map(each -> each.toString(StandardCharsets.UTF_8)).collect(Collectors.toList());
        }
    }
}
