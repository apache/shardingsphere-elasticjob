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

package org.apache.shardingsphere.elasticjob.kernel.internal.sharding;

import org.apache.shardingsphere.elasticjob.kernel.infra.env.IpUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.management.ManagementFactory;
import java.util.Optional;
import java.util.regex.Pattern;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.junit.jupiter.api.Assertions.assertNull;

class JobInstanceTest {
    
    @AfterEach
    void tearDown() {
        System.clearProperty(JobInstance.INSTANCE_LABELS);
    }
    
    @Test
    void assertGetJobInstanceId() {
        assertThat(new JobInstance("127.0.0.1@-@0").getJobInstanceId(), is("127.0.0.1@-@0"));
    }
    
    @Test
    void assertGetDefaultJobInstanceId() {
        String actual = new JobInstance().getJobInstanceId();
        assertThat(actual, startsWith(IpUtils.getIp() + JobInstance.DELIMITER));
        assertThat(actual.indexOf(JobInstance.DELIMITER), is(actual.lastIndexOf(JobInstance.DELIMITER)));
        String processId = ManagementFactory.getRuntimeMXBean().getName().split("@")[0];
        assertThat(actual.substring(actual.indexOf(JobInstance.DELIMITER) + JobInstance.DELIMITER.length()), matchesPattern(Pattern.quote(processId) + "-[0-9a-f]{8}"));
    }
    
    @Test
    void assertGetDefaultJobInstanceIdInSameJvm() {
        String expected = new JobInstance().getJobInstanceId();
        assertThat(new JobInstance().getJobInstanceId(), is(expected));
        assertThat(JobInstance.createLocalInstance().getJobInstanceId(), is(expected));
    }
    
    @Test
    void assertGetDefaultJobInstanceIdInDifferentJvms() {
        Object originalLocalInstanceSuffix = ReflectionUtils.getStaticFieldValue(JobInstance.class, "localInstanceSuffix");
        try {
            String actual = new JobInstance().getJobInstanceId();
            ReflectionUtils.setStaticFieldValue(JobInstance.class, "localInstanceSuffix", null);
            assertThat(new JobInstance().getJobInstanceId(), not(actual));
        } finally {
            ReflectionUtils.setStaticFieldValue(JobInstance.class, "localInstanceSuffix", originalLocalInstanceSuffix);
        }
    }
    
    @Test
    void assertGetIp() {
        assertThat(new JobInstance().getServerIp(), is(IpUtils.getIp()));
    }
    
    @Test
    void assertCreateLocalInstance() {
        System.setProperty(JobInstance.INSTANCE_LABELS, " zone-a, ,gpu ,");
        JobInstance actual = JobInstance.createLocalInstance();
        assertThat(actual.getJobInstanceId(), is(new JobInstance().getJobInstanceId()));
        assertThat(actual.getServerIp(), is(IpUtils.getIp()));
        assertThat(actual.getLabels(), is("zone-a,gpu"));
    }
    
    @Test
    void assertCreateLocalInstanceWithoutValidLabels() {
        System.setProperty(JobInstance.INSTANCE_LABELS, " , ,");
        JobInstance actual = JobInstance.createLocalInstance();
        assertNull(actual.getLabels());
        assertThat(YamlEngine.marshal(actual), is("jobInstanceId: " + actual.getJobInstanceId() + "\nserverIp: " + IpUtils.getIp() + "\n"));
    }
    
    @Test
    void assertNewJobInstanceWithoutLoadingLabels() {
        System.setProperty(JobInstance.INSTANCE_LABELS, "zone-a");
        assertNull(new JobInstance().getLabels());
    }
    
    @Test
    void assertParseServerIp() {
        assertThat(JobInstance.parseServerIp("127.0.0.1@-@0"), is(Optional.of("127.0.0.1")));
    }
    
    @Test
    void assertParseServerIpWithoutDelimiter() {
        assertThat(JobInstance.parseServerIp("127.0.0.1"), is(Optional.empty()));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"2001:db8::1", "2001:db8:0:0:1:0:0:1", "fd00::", "::1", "1::", "1:2:3:4:5:6:7:8", "fe80::1", "64:ff9b::c000:201"})
    void assertParseServerIpWithIpv6(final String ip) {
        assertThat(JobInstance.parseServerIp(ip + "@-@1234-0123abcd"), is(Optional.of(ip)));
    }
    
    @Test
    void assertParseServerIpWithIpv6WithoutDelimiter() {
        assertThat(JobInstance.parseServerIp("2001:db8::1"), is(Optional.empty()));
    }
    
    @Test
    void assertYamlConvert() {
        JobInstance actual = YamlEngine.unmarshal(YamlEngine.marshal(new JobInstance("id", "labels")), JobInstance.class);
        assertThat(actual.getJobInstanceId(), is("id"));
        assertThat(actual.getServerIp(), is(IpUtils.getIp()));
        assertThat(actual.getLabels(), is("labels"));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"2001:db8::1", "2001:db8:0:0:1:0:0:1", "fd00::", "::1", "1::", "2001:1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8", "fe80::1", "64:ff9b::c000:201"})
    void assertYamlConvertWithIpv6(final String ip) {
        JobInstance expected = new JobInstance(ip + JobInstance.DELIMITER + "1234-0123abcd", "zone-a,gpu", ip);
        JobInstance actual = YamlEngine.unmarshal(YamlEngine.marshal(expected), JobInstance.class);
        assertThat(actual.getJobInstanceId(), is(expected.getJobInstanceId()));
        assertThat(actual.getServerIp(), is(ip));
        assertThat(actual.getLabels(), is("zone-a,gpu"));
        assertThat(JobInstance.parseServerIp(actual.getJobInstanceId()), is(Optional.of(ip)));
    }
    
    @Test
    void assertYamlMarshalWithIpv6() {
        assertThat(YamlEngine.marshal(new JobInstance("2001:db8::1@-@1234-0123abcd", null, "2001:db8::1")), is("jobInstanceId: 2001:db8::1@-@1234-0123abcd\nserverIp: 2001:db8::1\n"));
        assertThat(YamlEngine.marshal(new JobInstance("fd00::@-@1234-0123abcd", null, "fd00::")), is("jobInstanceId: fd00::@-@1234-0123abcd\nserverIp: 'fd00::'\n"));
    }
    
    @Test
    void assertCreateLocalInstanceWithIpv6InstanceIp() {
        Object originalCachedIpAddress = ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedIpAddress");
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", null);
        System.setProperty(IpUtils.INSTANCE_IP, "2001:DB8:0:0:0:0:0:1");
        try {
            JobInstance actual = JobInstance.createLocalInstance();
            assertThat(actual.getServerIp(), is("2001:db8::1"));
            assertThat(actual.getJobInstanceId(), startsWith("2001:db8::1" + JobInstance.DELIMITER));
            assertThat(actual.getJobInstanceId().indexOf(JobInstance.DELIMITER), is(actual.getJobInstanceId().lastIndexOf(JobInstance.DELIMITER)));
            assertThat(JobInstance.parseServerIp(actual.getJobInstanceId()), is(Optional.of("2001:db8::1")));
            JobInstance unmarshalled = YamlEngine.unmarshal(YamlEngine.marshal(actual), JobInstance.class);
            assertThat(unmarshalled.getJobInstanceId(), is(actual.getJobInstanceId()));
            assertThat(unmarshalled.getServerIp(), is("2001:db8::1"));
        } finally {
            System.clearProperty(IpUtils.INSTANCE_IP);
            ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", originalCachedIpAddress);
        }
    }
    
    @Test
    void assertYamlConvertLocalInstanceWithLabels() {
        System.setProperty(JobInstance.INSTANCE_LABELS, "zone-a,gpu");
        JobInstance expected = JobInstance.createLocalInstance();
        String yaml = YamlEngine.marshal(expected);
        assertThat(yaml, containsString("labels: zone-a,gpu\n"));
        JobInstance actual = YamlEngine.unmarshal(yaml, JobInstance.class);
        assertThat(actual.getJobInstanceId(), is(expected.getJobInstanceId()));
        assertThat(actual.getServerIp(), is(expected.getServerIp()));
        assertThat(actual.getLabels(), is("zone-a,gpu"));
    }
    
    @Test
    void assertYamlConvertWithoutLabelsNotFilledWithLocalLabels() {
        System.setProperty(JobInstance.INSTANCE_LABELS, "zone-a");
        JobInstance actual = YamlEngine.unmarshal("jobInstanceId: 192.0.2.1@-@1-0123abcd\nserverIp: 192.0.2.1\n", JobInstance.class);
        assertThat(actual.getJobInstanceId(), is("192.0.2.1@-@1-0123abcd"));
        assertThat(actual.getServerIp(), is("192.0.2.1"));
        assertNull(actual.getLabels());
    }
}
