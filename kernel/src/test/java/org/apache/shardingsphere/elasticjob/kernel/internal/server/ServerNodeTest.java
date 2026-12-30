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

package org.apache.shardingsphere.elasticjob.kernel.internal.server;

import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerNodeTest {
    
    private final ServerNode serverNode = new ServerNode("test_job");
    
    @BeforeAll
    static void setUp() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        JobRegistry.getInstance().addJobInstance("test_ipv6_job", new JobInstance("2001:db8::1@-@0", null, "2001:db8::1"));
    }
    
    @AfterAll
    static void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
        JobRegistry.getInstance().shutdown("test_ipv6_job");
    }
    
    @Test
    void assertIsServerPath() {
        assertTrue(serverNode.isServerPath("/test_job/servers/127.0.0.1"));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"2001:db8::1", "2001:db8:0:0:1:0:0:1", "fd00::", "::1", "1::", "1:2:3:4:5:6:7:8", "fe80::1", "64:ff9b::c000:201"})
    void assertIsServerPathWithIpv6(final String ip) {
        assertTrue(serverNode.isServerPath("/test_job/servers/" + ip));
    }
    
    @Test
    void assertIsNotServerPath() {
        assertFalse(serverNode.isServerPath("/test_job/servers/255.255.255.256"));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"/test_job/servers", "/test_job/servers/", "/test_job/servers/localhost", "/test_job/servers/127.0.0.1/child", "/test_job/servers/2001:db8::1/child",
            "/test_job/servers/2001:db8::g",
            "/test_job/servers/2001:db8:::1", "/test_job/servers/1:2:3:4:5:6:7:8:9", "/test_job/servers/[2001:db8::1]", "/test_job/servers/ 2001:db8::1", "/test_job/instances/2001:db8::1",
            "/test_job/instances/2001:db8::1@-@0", "/other_job/servers/2001:db8::1", "/test_job/servers/2001:db8::1@-@0", "test_job/servers/2001:db8::1"})
    void assertIsNotServerPathWithInvalidPath(final String path) {
        assertFalse(serverNode.isServerPath(path));
    }
    
    @Test
    void assertIsServerPathWithRegexMetacharactersInJobName() {
        ServerNode actual = new ServerNode("test.job");
        assertTrue(actual.isServerPath("/test.job/servers/127.0.0.1"));
        assertTrue(actual.isServerPath("/test.job/servers/2001:db8::1"));
        assertFalse(actual.isServerPath("/testXjob/servers/127.0.0.1"));
        assertFalse(actual.isServerPath("/testXjob/servers/2001:db8::1"));
    }
    
    @Test
    void assertIsLocalServerPath() {
        assertTrue(serverNode.isLocalServerPath("/test_job/servers/127.0.0.1"));
    }
    
    @Test
    void assertIsNotLocalServerPath() {
        assertFalse(serverNode.isLocalServerPath("/test_job/servers/127.0.0.2"));
    }
    
    @Test
    void assertIsLocalServerPathWithIpv6() {
        ServerNode actual = new ServerNode("test_ipv6_job");
        assertTrue(actual.isLocalServerPath("/test_ipv6_job/servers/2001:db8::1"));
        assertFalse(actual.isLocalServerPath("/test_ipv6_job/servers/2001:db8::10"));
        assertFalse(actual.isLocalServerPath("/test_ipv6_job/servers/2001:db8:0:0:0:0:0:1"));
    }
    
    @Test
    void assertGetServerNode() {
        assertThat(serverNode.getServerNode("127.0.0.1"), is("servers/127.0.0.1"));
    }
    
    @Test
    void assertGetServerNodeWithIpv6() {
        assertThat(serverNode.getServerNode("2001:db8::1"), is("servers/2001:db8::1"));
    }
}
