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

import org.apache.shardingsphere.elasticjob.lifecycle.api.ShardingOperateAPI;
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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShardingOperateAPIImplTest {
    
    private ShardingOperateAPI shardingOperateAPI;
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        shardingOperateAPI = new ShardingOperateAPIImpl(regCenter);
    }
    
    @Test
    void assertDisableSharding() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn("jobName: test_job\nshardingTotalCount: 3\n");
        shardingOperateAPI.disable("test_job", "0");
        verify(regCenter).persist("/test_job/sharding/0/disabled", "");
    }
    
    @Test
    void assertEnableSharding() {
        shardingOperateAPI.enable("test_job", "0");
        verify(regCenter).remove("/test_job/sharding/0/disabled");
    }
    
    @Test
    void assertDisableUnknownShardingItem() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn("jobName: test_job\nshardingTotalCount: 3\n");
        for (String each : new String[]{"abc", "3", "-1", "01", "+1", "", null, "0/instance"}) {
            assertThrows(IllegalArgumentException.class, () -> shardingOperateAPI.disable("test_job", each));
        }
        verify(regCenter, never()).persist(anyString(), anyString());
    }
    
    @Test
    void assertDisableShardingOfJobWithoutConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> shardingOperateAPI.disable("test_job", "0"));
        verify(regCenter, never()).persist(anyString(), anyString());
    }
    
    @Test
    void assertEnableItemWhichIsNotNumber() {
        when(regCenter.isExisted("/test_job/sharding/abc")).thenReturn(true);
        shardingOperateAPI.enable("test_job", "abc");
        verify(regCenter).remove("/test_job/sharding/abc/disabled");
        verify(regCenter).remove("/test_job/sharding/abc");
    }
    
    @Test
    void assertEnableEmptyShardingItem() {
        assertThrows(IllegalArgumentException.class, () -> shardingOperateAPI.enable("test_job", ""));
        assertThrows(IllegalArgumentException.class, () -> shardingOperateAPI.enable("test_job", " "));
        assertThrows(IllegalArgumentException.class, () -> shardingOperateAPI.enable("test_job", "../config"));
        verifyNoInteractions(regCenter);
    }
}
