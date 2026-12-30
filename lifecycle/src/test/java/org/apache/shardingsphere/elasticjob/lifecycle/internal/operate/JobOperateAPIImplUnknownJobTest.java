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

package org.apache.shardingsphere.elasticjob.lifecycle.internal.operate;

import org.apache.shardingsphere.elasticjob.lifecycle.api.JobOperateAPI;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class JobOperateAPIImplUnknownJobTest {
    
    private JobOperateAPI jobOperateAPI;
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        jobOperateAPI = new JobOperateAPIImpl(regCenter);
    }
    
    @Test
    void assertDisableUnknownJobWithServerIp() {
        assertThrows(IllegalArgumentException.class, () -> jobOperateAPI.disable("unknown_job", "localhost"));
        verify(regCenter, never()).persist(anyString(), anyString());
    }
    
    @Test
    void assertEnableUnknownJobWithServerIp() {
        assertThrows(IllegalArgumentException.class, () -> jobOperateAPI.enable("unknown_job", "localhost"));
        verify(regCenter, never()).persist(anyString(), anyString());
    }
    
    @Test
    void assertDisableUnknownJob() {
        assertThrows(IllegalArgumentException.class, () -> jobOperateAPI.disable("unknown_job", null));
        verify(regCenter, never()).persist(anyString(), anyString());
    }
    
    @Test
    void assertEnableUnknownJob() {
        assertThrows(IllegalArgumentException.class, () -> jobOperateAPI.enable("unknown_job", null));
        verify(regCenter, never()).persist(anyString(), anyString());
    }
}
