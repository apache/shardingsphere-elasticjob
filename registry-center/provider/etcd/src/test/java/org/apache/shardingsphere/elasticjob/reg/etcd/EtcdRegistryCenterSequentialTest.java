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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThan;

/**
 * Test of the sequential keys of {@link EtcdRegistryCenter} against a real etcd, which is skipped if Docker does not run Linux containers.
 */
@EnabledIf("isLinuxContainerAvailable")
class EtcdRegistryCenterSequentialTest {
    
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
    void assertSequentialKeysOfInstancesDoNotOverwriteEachOther() {
        EtcdRegistryCenter first = createRegistryCenter();
        EtcdRegistryCenter second = createRegistryCenter();
        final String firstKey = first.persistSequential("/sequential/task-", "first");
        final String secondKey = second.persistSequential("/sequential/task-", "second");
        second.persistEphemeralSequential("/sequential/task-");
        first.close();
        second.close();
        EtcdRegistryCenter restarted = createRegistryCenter();
        String thirdKey = restarted.persistSequential("/sequential/task-", "third");
        assertThat(secondKey, greaterThan(firstKey));
        assertThat(thirdKey, greaterThan(secondKey));
        assertThat(restarted.getDirectly(firstKey), is("first"));
        assertThat(restarted.getDirectly(secondKey), is("second"));
        assertThat(restarted.getNumChildren("/sequential"), is(3));
        restarted.close();
    }
    
    @Test
    void assertSequentialKeysOfConcurrentCallsAreDistinct() {
        EtcdRegistryCenter registryCenter = createRegistryCenter();
        List<CompletableFuture<String>> futures = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            futures.add(CompletableFuture.supplyAsync(() -> registryCenter.persistSequential("/concurrent/task-", "value")));
        }
        assertThat((int) futures.stream().map(CompletableFuture::join).distinct().count(), is(8));
        assertThat(registryCenter.getNumChildren("/concurrent"), is(8));
        registryCenter.close();
    }
    
    @Test
    void assertSequentialKeySkipsNumberWhichIsTaken() {
        EtcdRegistryCenter registryCenter = createRegistryCenter();
        String previousKey = registryCenter.persistSequential("/taken/task-", "value");
        // The next number is taken by a key which is written like any other key, two revisions later.
        String takenKey = String.format("/taken/task-%010d", Long.parseLong(previousKey.substring("/taken/task-".length())) + 2L);
        registryCenter.persist(takenKey, "taken");
        String actual = registryCenter.persistSequential("/taken/task-", "next");
        assertThat(actual, greaterThan(takenKey));
        assertThat(registryCenter.getDirectly(takenKey), is("taken"));
        registryCenter.close();
    }
    
    private EtcdRegistryCenter createRegistryCenter() {
        EtcdRegistryCenter result = new EtcdRegistryCenter(new EtcdConfiguration("http://127.0.0.1:" + etcdContainer.getMappedPort(2379), "test"));
        result.init();
        return result;
    }
}
