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
    
    @Test
    void assertYamlConvert() {
        JobInstance actual = YamlEngine.unmarshal(YamlEngine.marshal(new JobInstance("id", "labels")), JobInstance.class);
        assertThat(actual.getJobInstanceId(), is("id"));
        assertThat(actual.getServerIp(), is(IpUtils.getIp()));
        assertThat(actual.getLabels(), is("labels"));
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
