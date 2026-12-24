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
import org.junit.jupiter.params.provider.NullAndEmptySource;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobInstanceTest {
    
    // The characters are not written as escape sequences, which the code style does not allow.
    // Guava, which splits the labels of a job instance, and Java disagree about some of them, see the tests of the whitespace around the labels.
    private static final String NO_BREAK_SPACE = "" + (char) 0x00A0;
    
    private static final String FIGURE_SPACE = "" + (char) 0x2007;
    
    private static final String NARROW_NO_BREAK_SPACE = "" + (char) 0x202F;
    
    private static final String ZERO_WIDTH_SPACE = "" + (char) 0x200B;
    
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
    void assertHasLabel() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@0", "zone-a,gpu", "127.0.0.1");
        assertTrue(jobInstance.hasLabel("zone-a"));
        assertTrue(jobInstance.hasLabel("gpu"));
        assertFalse(jobInstance.hasLabel("zone"));
        assertFalse(jobInstance.hasLabel("zone-a,gpu"));
        assertFalse(jobInstance.hasLabel("ZONE-A"));
    }
    
    @Test
    void assertHasLabelIgnoresBlanksAroundLabels() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@0", " zone-a , ,gpu ", "127.0.0.1");
        assertTrue(jobInstance.hasLabel(" zone-a "));
        assertTrue(jobInstance.hasLabel("gpu"));
        assertFalse(jobInstance.hasLabel("zone-a gpu"));
    }
    
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t", " , "})
    void assertHasLabelWithBlankLabel(final String label) {
        assertFalse(new JobInstance("127.0.0.1@-@0", " ,zone-a, ", "127.0.0.1").hasLabel(label));
    }
    
    @Test
    void assertHasLabelWithoutLabels() {
        assertFalse(new JobInstance("127.0.0.1@-@0").hasLabel("zone-a"));
        assertFalse(new JobInstance("127.0.0.1@-@0", "", "127.0.0.1").hasLabel("zone-a"));
    }
    
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t"})
    void assertIsEligibleForJobWithoutLabel(final String jobLabel) {
        assertTrue(new JobInstance("127.0.0.1@-@0").isEligibleFor(jobLabel));
        assertTrue(new JobInstance("127.0.0.1@-@0", "zone-a", "127.0.0.1").isEligibleFor(jobLabel));
    }
    
    @Test
    void assertIsEligibleForJobWithLabel() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@0", "zone-a,gpu", "127.0.0.1");
        assertTrue(jobInstance.isEligibleFor("gpu"));
        assertTrue(jobInstance.isEligibleFor(" zone-a "));
        assertFalse(jobInstance.isEligibleFor("zone-b"));
        assertFalse(jobInstance.isEligibleFor("Gpu"));
        assertFalse(new JobInstance("127.0.0.1@-@0").isEligibleFor("zone-a"));
    }
    
    @ParameterizedTest(name = "U+{0}")
    @ValueSource(strings = {"00A0", "2007", "202F", "0085", "3000"})
    void assertLabelsWithWhitespaceAroundThemMatchTheSameOnBothSides(final String codePoint) {
        assertLabelsWithWhitespaceAroundThemMatch(toCharacter(codePoint));
        assertLabelsWithWhitespaceAroundThemMatch(" " + toCharacter(codePoint) + " ");
    }
    
    private void assertLabelsWithWhitespaceAroundThemMatch(final String whitespace) {
        assertTrue(new JobInstance("127.0.0.1@-@0", "gray" + whitespace + ",blue", "127.0.0.1").isEligibleFor("gray"));
        assertTrue(new JobInstance("127.0.0.1@-@0", "gray,blue", "127.0.0.1").isEligibleFor("gray" + whitespace));
        assertTrue(new JobInstance("127.0.0.1@-@0", whitespace + "gray", "127.0.0.1").isEligibleFor(whitespace + "gray" + whitespace));
        assertFalse(new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1").isEligibleFor("blue" + whitespace));
        assertFalse(new JobInstance("127.0.0.1@-@0", "gray" + whitespace + "blue", "127.0.0.1").isEligibleFor("gray"));
    }
    
    @ParameterizedTest(name = "U+{0}")
    @ValueSource(strings = {"00A0", "2007", "202F", "0085", "3000"})
    void assertJobLabelOfWhitespaceIsBlank(final String codePoint) {
        assertJobLabelIsBlank(toCharacter(codePoint));
        assertJobLabelIsBlank(" " + toCharacter(codePoint) + " ");
    }
    
    private void assertJobLabelIsBlank(final String jobLabel) {
        assertTrue(JobInstance.isBlankLabel(jobLabel));
        assertTrue(new JobInstance("127.0.0.1@-@0").isEligibleFor(jobLabel));
        assertTrue(new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1").isEligibleFor(jobLabel));
        assertFalse(new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1").hasLabel(jobLabel));
    }
    
    private String toCharacter(final String codePoint) {
        return String.valueOf((char) Integer.parseInt(codePoint, 16));
    }
    
    @Test
    void assertNormalizeLabel() {
        assertThat(JobInstance.normalizeLabel("gray"), is("gray"));
        assertThat(JobInstance.normalizeLabel(" \t" + NO_BREAK_SPACE + "gray" + FIGURE_SPACE + " " + NARROW_NO_BREAK_SPACE), is("gray"));
        assertThat(JobInstance.normalizeLabel("zone a"), is("zone a"));
        assertThat(JobInstance.normalizeLabel(null), is(""));
        assertThat(JobInstance.normalizeLabel(""), is(""));
        assertThat(JobInstance.normalizeLabel(" " + NO_BREAK_SPACE + " "), is(""));
    }
    
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t", NO_BREAK_SPACE})
    void assertIsBlankLabel(final String label) {
        assertTrue(JobInstance.isBlankLabel(label));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"gray", " gray ", "a", ",", ZERO_WIDTH_SPACE})
    void assertIsNotBlankLabel(final String label) {
        assertFalse(JobInstance.isBlankLabel(label));
    }
    
    @Test
    void assertCreateLocalInstanceNormalizesLabelsWithNonBreakingSpace() {
        System.setProperty(JobInstance.INSTANCE_LABELS, NO_BREAK_SPACE + "gray" + NO_BREAK_SPACE + ", " + FIGURE_SPACE + "blue," + NARROW_NO_BREAK_SPACE);
        assertThat(JobInstance.createLocalInstance().getLabels(), is("gray,blue"));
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
