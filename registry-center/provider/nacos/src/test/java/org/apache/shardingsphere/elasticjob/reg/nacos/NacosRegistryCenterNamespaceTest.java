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

import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.NamingService;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NacosRegistryCenterNamespaceTest {
    
    private final ConfigService configService = mock(ConfigService.class);
    
    private final NamingService namingService = mock(NamingService.class);
    
    private NacosRegistryCenter registryCenter;
    
    @BeforeEach
    void setUp() {
        NacosConfiguration nacosConfig = new NacosConfiguration("nacos://127.0.0.1:8848", "elasticjob/prod");
        nacosConfig.setTimeoutMs(1000L);
        registryCenter = new NacosRegistryCenter(nacosConfig, configService, namingService);
        when(configService.getServerStatus()).thenReturn("UP");
    }
    
    @Test
    void assertNamespaceRejectedByServer() throws Exception {
        when(namingService.getAllInstances(anyString(), anyString(), anyBoolean())).thenThrow(new NacosException(NacosException.INVALID_PARAM, "Param check invalid"));
        assertRejected("Param check invalid");
        verify(namingService).getAllInstances(anyString(), anyString(), anyBoolean());
    }
    
    @Test
    void assertNamespaceRejectedByConfigClient() throws Exception {
        when(configService.getConfig(anyString(), anyString(), anyLong())).thenThrow(new NacosException(NacosException.CLIENT_INVALID_PARAM, "group invalid"));
        assertRejected("group invalid");
        verify(configService).getConfig(anyString(), anyString(), anyLong());
    }
    
    private void assertRejected(final String reason) throws Exception {
        String actual = assertThrows(RegException.class, registryCenter::awaitConnection).getMessage();
        assertThat(actual, containsString("Nacos rejects a parameter (the namespace `elasticjob/prod` is used as the config group): " + reason));
        verify(namingService).shutDown();
        verify(configService).shutDown();
        assertNull(registryCenter.getConfigService());
    }
    
    @Test
    void assertOtherFailureIsRetried() throws Exception {
        when(namingService.getAllInstances(anyString(), anyString(), anyBoolean())).thenThrow(new NacosException(NacosException.NO_RIGHT, "no right"));
        assertThat(assertThrows(RegException.class, registryCenter::awaitConnection).getMessage(), containsString("Cannot connect to the nacos server"));
        verify(namingService, atLeast(2)).getAllInstances(anyString(), anyString(), anyBoolean());
    }
    
    @Test
    void assertOtherFailureOfConfigReadIsIgnored() throws Exception {
        when(configService.getConfig(anyString(), anyString(), anyLong())).thenThrow(new NacosException(NacosException.SERVER_ERROR, "server error"));
        assertDoesNotThrow(registryCenter::awaitConnection);
        assertThat(registryCenter.getConfigService(), is(configService));
    }
}
