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

import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Test of the digest of {@link EtcdRegistryCenterCreator} against an etcd with authentication enabled.
 */
@EnabledIf("isLinuxContainerAvailable")
class EtcdRegistryCenterDigestTest {
    
    private static final int CLIENT_PORT = 2379;
    
    private static GenericContainer<?> etcdContainer;
    
    static boolean isLinuxContainerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable() && "linux".equalsIgnoreCase(DockerClientFactory.instance().getInfo().getOsType());
    }
    
    @BeforeAll
    static void startEtcd() throws IOException, InterruptedException {
        etcdContainer = new GenericContainer<>(DockerImageName.parse("quay.io/coreos/etcd:v3.5.18"))
                .withExposedPorts(CLIENT_PORT)
                .withCommand("etcd", "--advertise-client-urls", "http://0.0.0.0:2379", "--listen-client-urls", "http://0.0.0.0:2379")
                .waitingFor(Wait.forLogMessage(".*ready to serve client requests.*", 1));
        etcdContainer.start();
        etcdctl("user", "add", "root", "--new-user-password=rootpw");
        etcdctl("user", "add", "colon", "--new-user-password=p:w:");
        etcdctl("user", "grant-role", "colon", "root");
        etcdctl("auth", "enable");
    }
    
    private static void etcdctl(final String... args) throws IOException, InterruptedException {
        String[] command = new String[args.length + 1];
        command[0] = "etcdctl";
        System.arraycopy(args, 0, command, 1, args.length);
        assertThat(etcdContainer.execInContainer(command).getExitCode(), is(0));
    }
    
    @AfterAll
    static void stopEtcd() {
        if (null != etcdContainer) {
            etcdContainer.stop();
        }
    }
    
    @Test
    void assertPasswordWithColons() {
        CoordinatorRegistryCenter registryCenter = createRegistryCenter("colon:p:w:");
        registryCenter.init();
        registryCenter.persist("/digest/job", "value");
        assertThat(registryCenter.getDirectly("/digest/job"), is("value"));
        registryCenter.close();
    }
    
    @Test
    void assertInitFailsWithWrongPassword() {
        CoordinatorRegistryCenter registryCenter = createRegistryCenter("colon:wrong:password");
        assertThrows(RegException.class, registryCenter::init);
    }
    
    private CoordinatorRegistryCenter createRegistryCenter(final String digest) {
        return new EtcdRegistryCenterCreator().create("http://127.0.0.1:" + etcdContainer.getMappedPort(CLIENT_PORT), "digest", digest);
    }
}
