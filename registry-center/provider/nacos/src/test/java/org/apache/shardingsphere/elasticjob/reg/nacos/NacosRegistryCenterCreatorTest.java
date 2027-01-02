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

package org.apache.shardingsphere.elasticjob.reg.nacos;

import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NacosRegistryCenterCreatorTest {
    
    private final NacosRegistryCenterCreator creator = new NacosRegistryCenterCreator();
    
    @Test
    void assertSupportsNacosUrl() {
        assertTrue(creator.supports("nacos://127.0.0.1:8848"));
    }
    
    @Test
    void assertNotSupportsZookeeperConnectString() {
        assertFalse(creator.supports("localhost:2181"));
    }
    
    @Test
    void assertNotSupportsEtcdConnectString() {
        assertFalse(creator.supports("http://localhost:2379"));
    }
    
    @Test
    void assertNotSupportsMemoryConnectString() {
        assertFalse(creator.supports("memory://localhost"));
    }
    
    @Test
    void assertIsNotDefault() {
        assertFalse(creator.isDefault());
    }
    
    @Test
    void assertCreate() {
        assertTrue(creator.create("nacos://127.0.0.1:8848", "test", null) instanceof NacosRegistryCenter);
    }
    
    @Test
    void assertCreateWithDigest() {
        NacosRegistryCenter registryCenter = (NacosRegistryCenter) creator.create("nacos://127.0.0.1:8848", "test", "nacos:nacos");
        assertThat(registryCenter.getNacosConfig().getUsername(), is("nacos"));
        assertThat(registryCenter.getNacosConfig().getPassword(), is("nacos"));
    }
    
    @Test
    void assertCreateWithColonsInPassword() {
        NacosRegistryCenter registryCenter = (NacosRegistryCenter) creator.create("nacos://127.0.0.1:8848", "test", "user:p:w:");
        assertThat(registryCenter.getNacosConfig().getUsername(), is("user"));
        assertThat(registryCenter.getNacosConfig().getPassword(), is("p:w:"));
    }
    
    @Test
    void assertCreateWithEmptyPassword() {
        NacosRegistryCenter registryCenter = (NacosRegistryCenter) creator.create("nacos://127.0.0.1:8848", "test", "user:");
        assertNull(registryCenter.getNacosConfig().getUsername());
        assertNull(registryCenter.getNacosConfig().getPassword());
    }
}
