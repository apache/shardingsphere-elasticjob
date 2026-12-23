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

package org.apache.shardingsphere.elasticjob.reg.memory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryRegistryCenterCompareAndSetTest {
    
    private String namespace;
    
    private MemoryRegistryCenter registryCenter;
    
    @BeforeEach
    void setUp() {
        namespace = "test-" + UUID.randomUUID();
        registryCenter = new MemoryRegistryCenter(new MemoryConfiguration(namespace));
        registryCenter.init();
    }
    
    @AfterEach
    void tearDown() {
        registryCenter.close();
        MemoryRegistryCenter.clear(namespace);
    }
    
    @Test
    void assertCompareAndSetAbsentKeyOnlyOnce() {
        assertTrue(registryCenter.compareAndSet("/job/token", null, "1", false));
        assertFalse(registryCenter.compareAndSet("/job/token", null, "2", false));
        assertThat(registryCenter.getDirectly("/job/token"), is("1"));
    }
    
    @Test
    void assertCompareAndSetOnlyWhenExpectedValueMatches() {
        registryCenter.persist("/job/token", "1");
        assertFalse(registryCenter.compareAndSet("/job/token", "0", "2", false));
        assertThat(registryCenter.getDirectly("/job/token"), is("1"));
        assertTrue(registryCenter.compareAndSet("/job/token", "1", "2", false));
        assertThat(registryCenter.getDirectly("/job/token"), is("2"));
    }
    
    @Test
    void assertCompareAndSetFailsWhenKeyIsExpectedAbsentButExists() {
        registryCenter.persist("/job/token", "1");
        assertFalse(registryCenter.compareAndSet("/job/token", null, "2", false));
        assertThat(registryCenter.getDirectly("/job/token"), is("1"));
    }
    
    @Test
    void assertCompareAndSetEphemeralKeyIsRemovedWhenRegistryCenterIsClosed() {
        assertTrue(registryCenter.compareAndSet("/job/running", null, "instance-a", true));
        assertTrue(registryCenter.compareAndSet("/job/token", null, "1", false));
        registryCenter.close();
        MemoryRegistryCenter another = new MemoryRegistryCenter(new MemoryConfiguration(namespace));
        try {
            another.init();
            assertThat(another.getDirectly("/job/running"), is(nullValue()));
            assertThat(another.getDirectly("/job/token"), is("1"));
        } finally {
            another.close();
        }
    }
    
    @Test
    void assertCompareAndSetEphemeralDoesNotMakeKeyWhichExistsEphemeral() {
        registryCenter.persist("/job/token", "1");
        // The ephemeral flag applies to a key which the call creates, as on ZooKeeper and Nacos, so the key which exists stays when the registry center is closed.
        assertTrue(registryCenter.compareAndSet("/job/token", "1", "2", true));
        registryCenter.close();
        MemoryRegistryCenter another = new MemoryRegistryCenter(new MemoryConfiguration(namespace));
        try {
            another.init();
            assertThat(another.getDirectly("/job/token"), is("2"));
        } finally {
            another.close();
        }
    }
    
    @Test
    void assertCompareAndRemoveOnlyWhenExpectedValueMatches() {
        registryCenter.persist("/job/running", "instance-a");
        assertFalse(registryCenter.compareAndRemove("/job/running", "instance-b"));
        assertThat(registryCenter.getDirectly("/job/running"), is("instance-a"));
        assertTrue(registryCenter.compareAndRemove("/job/running", "instance-a"));
        assertFalse(registryCenter.isExisted("/job/running"));
        assertFalse(registryCenter.compareAndRemove("/job/running", "instance-a"));
    }
}
