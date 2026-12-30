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

import org.apache.curator.test.InstanceSpec;
import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;

class EtcdRegistryCenterCreatorTest {
    
    private final EtcdRegistryCenterCreator creator = new EtcdRegistryCenterCreator();
    
    @Test
    void assertSupportsHttpUrl() {
        assertThat(creator.supports("http://localhost:" + InstanceSpec.getRandomPort()), is(true));
    }
    
    @Test
    void assertSupportsHttpsUrl() {
        assertThat(creator.supports("https://localhost:" + InstanceSpec.getRandomPort()), is(true));
    }
    
    @Test
    void assertNotSupportsZookeeperConnectString() {
        assertThat(creator.supports("localhost:" + InstanceSpec.getRandomPort()), is(false));
    }
    
    @Test
    void assertNotSupportsMultipleZookeeperConnectString() {
        assertThat(creator.supports("host1:2181,host2:2181"), is(false));
    }
    
    @Test
    void assertIsNotDefault() {
        assertThat(creator.isDefault(), is(false));
    }
    
    @Test
    void assertCreateWithColonsInPassword() {
        EtcdConfiguration actual = ((EtcdRegistryCenter) creator.create("http://localhost:2379", "test", "user:p:w:")).getEtcdConfig();
        assertThat(actual.getUsername(), is("user"));
        assertThat(actual.getPassword(), is("p:w:"));
    }
    
    @Test
    void assertCreateWithEmptyPassword() {
        EtcdConfiguration actual = ((EtcdRegistryCenter) creator.create("http://localhost:2379", "test", "user:")).getEtcdConfig();
        assertNull(actual.getUsername());
        assertNull(actual.getPassword());
    }
}
