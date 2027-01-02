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

package org.apache.shardingsphere.elasticjob.kernel.infra.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

class SensitiveInfoUtilsTest {
    
    @Test
    void assertFilterContentWithoutIp() {
        List<String> actual = Arrays.asList("/simpleElasticDemoJob/servers", "/simpleElasticDemoJob/leader");
        assertThat(SensitiveInfoUtils.filterSensitiveIps(actual), is(actual));
    }
    
    @Test
    void assertFilterContentWithSensitiveIp() {
        List<String> actual = Arrays.asList("/simpleElasticDemoJob/servers/127.0.0.1", "/simpleElasticDemoJob/servers/192.168.0.1/hostName | 192.168.0.1",
                "/simpleElasticDemoJob/servers/192.168.0.11", "/simpleElasticDemoJob/servers/192.168.0.111");
        List<String> expected = Arrays.asList("/simpleElasticDemoJob/servers/ip1", "/simpleElasticDemoJob/servers/ip2/hostName | ip2",
                "/simpleElasticDemoJob/servers/ip3", "/simpleElasticDemoJob/servers/ip4");
        assertThat(SensitiveInfoUtils.filterSensitiveIps(actual), is(expected));
    }
    
    @Test
    void assertFilterContentWithSameIpv4PrefixInOneLine() {
        List<String> actual = Collections.singletonList("/simpleElasticDemoJob/servers/192.168.0.1 | 192.168.0.11 | 192.168.0.1");
        assertThat(SensitiveInfoUtils.filterSensitiveIps(actual), is(Collections.singletonList("/simpleElasticDemoJob/servers/ip1 | ip2 | ip1")));
    }
    
    @Test
    void assertFilterContentWithSensitiveIpv6() {
        List<String> actual = Arrays.asList("/simpleElasticDemoJob/servers/2001:db8::1",
                "/simpleElasticDemoJob/instances/2001:db8::1@-@1234-0123abcd | jobInstanceId: 2001:db8::1@-@1234-0123abcd\nserverIp: 2001:db8::1\n",
                "/simpleElasticDemoJob/servers/fd00::", "/simpleElasticDemoJob/servers/fd00::10", "/simpleElasticDemoJob/servers/fd00::1",
                "/simpleElasticDemoJob/instances/fd00::@-@1234-0123abcd | jobInstanceId: fd00::@-@1234-0123abcd\nserverIp: 'fd00::'\n");
        List<String> expected = Arrays.asList("/simpleElasticDemoJob/servers/ip1",
                "/simpleElasticDemoJob/instances/ip1@-@1234-0123abcd | jobInstanceId: ip1@-@1234-0123abcd\nserverIp: ip1\n",
                "/simpleElasticDemoJob/servers/ip2", "/simpleElasticDemoJob/servers/ip3", "/simpleElasticDemoJob/servers/ip4",
                "/simpleElasticDemoJob/instances/ip2@-@1234-0123abcd | jobInstanceId: ip2@-@1234-0123abcd\nserverIp: 'ip2'\n");
        assertThat(SensitiveInfoUtils.filterSensitiveIps(actual), is(expected));
    }
    
    @Test
    void assertFilterContentWithSameIpv6PrefixInOneLine() {
        List<String> actual = Collections.singletonList("/simpleElasticDemoJob/servers/fd00::1 | fd00::10 | fd00::1 | fd00::1:2");
        assertThat(SensitiveInfoUtils.filterSensitiveIps(actual), is(Collections.singletonList("/simpleElasticDemoJob/servers/ip1 | ip2 | ip1 | ip3")));
    }
    
    @Test
    void assertFilterContentWithIpv4AndIpv6() {
        List<String> actual =
                Arrays.asList("/simpleElasticDemoJob/servers/192.168.0.1", "/simpleElasticDemoJob/servers/2001:db8::1", "/simpleElasticDemoJob/servers/192.168.0.1 | 2001:db8::1 | 192.168.0.2",
                        "/simpleElasticDemoJob/servers/2001:DB8::1");
        List<String> expected =
                Arrays.asList("/simpleElasticDemoJob/servers/ip1", "/simpleElasticDemoJob/servers/ip2", "/simpleElasticDemoJob/servers/ip1 | ip2 | ip3", "/simpleElasticDemoJob/servers/ip4");
        assertThat(SensitiveInfoUtils.filterSensitiveIps(actual), is(expected));
    }
    
    @Test
    void assertFilterContentWithIpAndPort() {
        List<String> actual = Arrays.asList("zk: 192.168.0.1:2181,192.168.0.2:2181", "etcd: [2001:db8::1]:2379", "net: 2001:db8::/64", "mapped: ::ffff:192.0.2.1");
        List<String> expected = Arrays.asList("zk: ip1:2181,ip2:2181", "etcd: [ip3]:2379", "net: ip4/64", "mapped: ::ffff:ip5");
        assertThat(SensitiveInfoUtils.filterSensitiveIps(actual), is(expected));
    }
    
    @Test
    void assertFilterContentWithIpv6NextToPunctuation() {
        List<String> actual = Arrays.asList("failed to reach 2001:db8::1.", "2001:db8::1: connection refused", "jobParameter: ip:2001:db8::1",
                "description: primary=fd00::5.backup=fd00::6", "node:fd00::5", "fd00::: connection refused");
        List<String> expected = Arrays.asList("failed to reach ip1.", "ip1: connection refused", "jobParameter: ip:ip1",
                "description: primary=ip2.backup=ip3", "node:ip2", "ip4: connection refused");
        assertThat(SensitiveInfoUtils.filterSensitiveIps(actual), is(expected));
    }
    
    @ParameterizedTest
    @ValueSource(
            strings = {"12:30:45", "a:b", "10:20", "key:value", "cron: 0/5 * * * * ?", "2026-12-09 13:41:00", "2026-12-09T13:41:00.123", "2026-12-09 13:41:00,123", "host1:2181,host2:2181", "deadbeef",
                    "Foo::bar", "std::string", "aa:bb:cc:dd:ee:ff", "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "2001:db8:::1", "2001:db8::g", "2001:db8::1:2:3:4:5:6:7", "jobParameter: ab:cd", "host:80"})
    void assertFilterContentWithoutIpv6(final String content) {
        List<String> actual = Collections.singletonList("/simpleElasticDemoJob/config | " + content);
        assertThat(SensitiveInfoUtils.filterSensitiveIps(actual), is(actual));
    }
    
    @Test
    void assertMaskSensitiveJobExtraConfigurationsWithDifferentValueStyles() {
        // A character outside the Basic Multilingual Plane takes two chars but one position of SnakeYAML.
        String description = "description: " + new String(Character.toChars(0x1F600)) + "\n";
        String actual = SensitiveInfoUtils.maskSensitiveJobExtraConfigurations(description
                + "jobExtraConfigurations:\n"
                + "- props:\n"
                + "    password: 'first line\n"
                + "      second line'\n"
                + "    keyStorePassword: |-\n"
                + "      block\n"
                + "    user: \"quoted\"\n"
                + "    URL: jdbc:h2:mem:foo\n"
                + "    healthCheck: {Password: flow, maximumPoolSize: 1}\n"
                + "    idleTimeout: 1\n");
        assertThat(actual, is(description
                + "jobExtraConfigurations:\n"
                + "- props:\n"
                + "    password: '******'\n"
                + "    keyStorePassword: '******'\n"
                + "    user: '******'\n"
                + "    URL: '******'\n"
                + "    healthCheck: {Password: '******', maximumPoolSize: 1}\n"
                + "    idleTimeout: 1\n"));
    }
    
    @Test
    void assertMaskSensitiveJobExtraConfigurationsWithTokensSecretsAndUserOverrides() {
        String actual = SensitiveInfoUtils.maskSensitiveJobExtraConfigurations("jobExtraConfigurations:\n"
                + "- props:\n"
                + "    accessToken: foo\n"
                + "    accessTokenCallbackClass: com.example.Callback\n"
                + "    keyStoreSecret: foo\n"
                + "    aADSecurePrincipalSecret: foo\n"
                + "    userOverridesAsString: HexAsciiSerializedMap[ACED0005]\n");
        assertThat(actual, is("jobExtraConfigurations:\n"
                + "- props:\n"
                + "    accessToken: '******'\n"
                + "    accessTokenCallbackClass: com.example.Callback\n"
                + "    keyStoreSecret: '******'\n"
                + "    aADSecurePrincipalSecret: '******'\n"
                + "    userOverridesAsString: '******'\n"));
    }
    
    @Test
    void assertMaskSensitiveJobExtraConfigurationsWithApiKey() {
        assertThat(SensitiveInfoUtils.maskSensitiveJobExtraConfigurations("jobExtraConfigurations:\n- props:\n    apiKey: foo\n    apiKeyEnabled: true\n"),
                is("jobExtraConfigurations:\n- props:\n    apiKey: '******'\n    apiKeyEnabled: true\n"));
    }
    
    @Test
    void assertMaskSensitiveJobExtraConfigurationsWithUserList() {
        String jobConfig = "jobExtraConfigurations:\n- props:\n    allUsers:\n    - %s\n    - %s\n    maximumPoolSize: 10\n";
        assertThat(SensitiveInfoUtils.maskSensitiveJobExtraConfigurations(String.format(jobConfig, "sa", "admin")), is(String.format(jobConfig, "'******'", "'******'")));
    }
    
    @Test
    void assertMaskSensitiveJobExtraConfigurationsWithConnectionProperties() {
        String actual = SensitiveInfoUtils.maskSensitiveJobExtraConfigurations("jobExtraConfigurations:\n"
                + "- props:\n"
                + "    connectionProperties: trustStorePassword=foo;\n"
                + "    properties: '{trustStorePassword=foo}'\n"
                + "    dataSourceProperties: {key: foo}\n"
                + "    propertiesLoaded: true\n");
        assertThat(actual, is("jobExtraConfigurations:\n"
                + "- props:\n"
                + "    connectionProperties: '******'\n"
                + "    properties: '******'\n"
                + "    dataSourceProperties: {key: '******'}\n"
                + "    propertiesLoaded: true\n"));
    }
    
    @Test
    void assertMaskSensitiveJobExtraConfigurationsWithAliasedMapping() {
        String jobConfig = "jobExtraConfigurations:\n"
                + "- props: &id001\n"
                + "    password: %s\n"
                + "    maximumPoolSize: 10\n"
                + "- props: *id001\n";
        assertThat(SensitiveInfoUtils.maskSensitiveJobExtraConfigurations(String.format(jobConfig, "foo")), is(String.format(jobConfig, "'******'")));
    }
    
    @Test
    void assertMaskSensitiveJobExtraConfigurationsWithAliasedValue() {
        String actual = SensitiveInfoUtils.maskSensitiveJobExtraConfigurations("jobExtraConfigurations:\n- password: &id001 foo\n  user: *id001\n  maximumPoolSize: 10\n");
        assertThat(actual, is("jobExtraConfigurations:\n- password: '******'\n  user: *id001\n  maximumPoolSize: 10\n"));
    }
    
    @Test
    void assertMaskSensitiveJobExtraConfigurationsWithRecursiveAlias() {
        String jobConfig = "jobExtraConfigurations:\n- &id001\n  password: %s\n  self: *id001\n";
        assertThat(SensitiveInfoUtils.maskSensitiveJobExtraConfigurations(String.format(jobConfig, "foo")), is(String.format(jobConfig, "'******'")));
    }
    
    @Test
    void assertMaskSensitiveJobExtraConfigurationsKeepsOtherContent() {
        String jobConfig = "jobExtraConfigurations:\n- type: RDB\nprops:\n  email.password: foo\n";
        assertThat(SensitiveInfoUtils.maskSensitiveJobExtraConfigurations(jobConfig), is(jobConfig));
    }
    
    @Test
    void assertMaskSensitiveJobExtraConfigurationsWithInvalidYaml() {
        assertThat(SensitiveInfoUtils.maskSensitiveJobExtraConfigurations("jobExtraConfigurations:\n- password: 'foo"), is("'******'"));
    }
}
