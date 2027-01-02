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

package org.apache.shardingsphere.elasticjob.kernel.internal.snapshot;

import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.Arrays;
import java.util.Locale;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SnapshotServiceTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Test
    void assertNewWithInvalidPort() {
        assertThrows(IllegalArgumentException.class, () -> new SnapshotService(regCenter, -1));
        assertThrows(IllegalArgumentException.class, () -> new SnapshotService(regCenter, 0x10000));
    }
    
    @Test
    void assertDumpJobDirectlyWithoutChildren() {
        assertThat(new SnapshotService(regCenter, 0).dumpJobDirectly("test_job"), is("\n"));
        verify(regCenter, never()).get(anyString());
        verify(regCenter, never()).getDirectly(anyString());
    }
    
    @Test
    void assertDumpJobDirectlyWithSameValueInCache() {
        mockChildren("/test_job", "servers", "config");
        mockNode("/test_job/servers", "servers-value", "servers-value");
        mockChildren("/test_job/servers", "instance1");
        mockNode("/test_job/servers/instance1", "ENABLED", "ENABLED");
        mockNode("/test_job/config", "config-value", "config-value");
        String expected = "/test_job/servers | servers-value\n"
                + "/test_job/servers/instance1 | ENABLED\n"
                + "/test_job/config | config-value\n";
        assertThat(new SnapshotService(regCenter, 0).dumpJobDirectly("test_job"), is(expected));
    }
    
    @Test
    void assertDumpJobDirectlyWithDifferentValueInCache() {
        mockChildren("/test_job", "config");
        mockNode("/test_job/config", "new-value", "old-value");
        assertThat(new SnapshotService(regCenter, 0).dumpJobDirectly("test_job"), is("/test_job/config | new-value | /test_job/config | old-value\n"));
    }
    
    @Test
    void assertDumpJobDirectlyWithDifferentValueInCacheOfNestedNode() {
        mockChildren("/test_job", "servers", "config");
        mockNode("/test_job/servers", "servers-value", "servers-value");
        mockChildren("/test_job/servers", "instance1");
        mockNode("/test_job/servers/instance1", "ENABLED", "DISABLED");
        mockNode("/test_job/config", "config-value", "config-value");
        String expected = "/test_job/servers | servers-value\n"
                + "/test_job/servers/instance1 | ENABLED | /test_job/servers/instance1 | DISABLED\n"
                + "/test_job/config | config-value\n";
        assertThat(new SnapshotService(regCenter, 0).dumpJobDirectly("test_job"), is(expected));
    }
    
    @Test
    void assertDumpJobDirectlyWithNodeRemovedButStillCached() {
        mockChildren("/test_job", "config");
        mockNode("/test_job/config", null, "old-value");
        assertThat(new SnapshotService(regCenter, 0).dumpJobDirectly("test_job"), is("/test_job/config |  | /test_job/config | old-value\n"));
    }
    
    @Test
    void assertDumpJobDirectlyWithNodeNotCached() {
        mockChildren("/test_job", "config");
        mockNode("/test_job/config", "config-value", null);
        assertThat(new SnapshotService(regCenter, 0).dumpJobDirectly("test_job"), is("/test_job/config | config-value | /test_job/config | \n"));
    }
    
    @Test
    void assertDumpJobDirectlyWithoutValue() {
        mockChildren("/test_job", "leader");
        mockNode("/test_job/leader", null, null);
        assertThat(new SnapshotService(regCenter, 0).dumpJobDirectly("test_job"), is("/test_job/leader | \n"));
    }
    
    @Test
    void assertDumpJobDirectlyWithSensitiveIps() {
        mockChildren("/test_job", "servers");
        mockNode("/test_job/servers", "servers-value", "servers-value");
        mockChildren("/test_job/servers", "192.168.0.1", "192.168.0.2");
        mockNode("/test_job/servers/192.168.0.1", "ENABLED", "ENABLED");
        mockNode("/test_job/servers/192.168.0.2", "ENABLED", "DISABLED");
        String expected = "/test_job/servers | servers-value\n"
                + "/test_job/servers/ip1 | ENABLED\n"
                + "/test_job/servers/ip2 | ENABLED | /test_job/servers/ip2 | DISABLED\n";
        assertThat(new SnapshotService(regCenter, 0).dumpJobDirectly("test_job"), is(expected));
    }
    
    @Test
    void assertDumpJobDirectlyWithCredentialsOfTracingDataSource() {
        String config = "jobExtraConfigurations:\n"
                + "- !!org.apache.shardingsphere.elasticjob.kernel.tracing.yaml.YamlTracingConfiguration\n"
                + "  tracingStorageConfiguration: !!org.apache.shardingsphere.elasticjob.tracing.rdb.yaml.YamlDataSourceConfiguration\n"
                + "    props:\n"
                + "      password: %s\n"
                + "      jdbcUrl: jdbc:h2:mem:job_event_storage\n"
                + "      username: sa\n"
                + "  type: RDB\n";
        mockChildren("/test_job", "config");
        mockNode("/test_job/config", String.format(config, "new-secret"), String.format(config, "old-secret"));
        String maskedConfig = config.replace("jdbc:h2:mem:job_event_storage", "'******'").replace("username: sa", "username: '******'");
        String expectedValue = String.format(maskedConfig, "'******'");
        assertThat(new SnapshotService(regCenter, 0).dumpJobDirectly("test_job"), is("/test_job/config | " + expectedValue + " | /test_job/config | " + expectedValue + "\n"));
    }
    
    @Test
    void assertDumpJobThroughSocket() throws IOException {
        mockChildren("/test_job", "config");
        mockNode("/test_job/config", "new-value", "old-value");
        SnapshotService snapshotService = new SnapshotService(regCenter, 0);
        snapshotService.listen();
        try {
            int port = ((ServerSocket) ReflectionUtils.getFieldValue(snapshotService, "serverSocket")).getLocalPort();
            assertThat(SnapshotService.dumpJob("127.0.0.1", port, "test_job"), is("/test_job/config | new-value | /test_job/config | old-value\n"));
            mockChildren("/测试作业", "配置");
            mockNode("/测试作业/配置", "新值", "旧值");
            assertThat(SnapshotService.dumpJob("127.0.0.1", port, "测试作业"), is("/测试作业/配置 | 新值 | /测试作业/配置 | 旧值\n"));
        } finally {
            snapshotService.close();
        }
    }
    
    @ParameterizedTest
    @CsvSource({"ar, EG", "fa, IR", "bn, BD"})
    void assertListenUsesAsciiDigitsInThreadName(final String language, final String country) {
        Locale previousLocale = Locale.getDefault(Locale.Category.FORMAT);
        Locale.setDefault(Locale.Category.FORMAT, new Locale(language, country));
        SnapshotService snapshotService = new SnapshotService(regCenter, 0);
        try {
            snapshotService.listen();
            int port = ((ServerSocket) ReflectionUtils.getFieldValue(snapshotService, "serverSocket")).getLocalPort();
            String expectedThreadName = "elasticjob-snapshot-service-" + port;
            assertTrue(Thread.getAllStackTraces().keySet().stream().anyMatch(each -> expectedThreadName.equals(each.getName())),
                    () -> "Expected thread named " + expectedThreadName);
        } finally {
            snapshotService.close();
            Locale.setDefault(Locale.Category.FORMAT, previousLocale);
        }
    }
    
    private void mockChildren(final String path, final String... children) {
        when(regCenter.getChildrenKeys(path)).thenReturn(Arrays.asList(children));
    }
    
    private void mockNode(final String path, final String directValue, final String cacheValue) {
        when(regCenter.getDirectly(path)).thenReturn(directValue);
        when(regCenter.get(path)).thenReturn(cacheValue);
    }
}
