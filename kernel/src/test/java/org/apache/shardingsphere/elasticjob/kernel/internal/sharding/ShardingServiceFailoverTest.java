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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShardingServiceFailoverTest {
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private LeaderService leaderService;
    
    @Mock
    private ConfigurationService configService;
    
    @Mock
    private ExecutionService executionService;
    
    @Mock
    private InstanceService instanceService;
    
    private final ShardingService shardingService = new ShardingService(null, "test_job");
    
    private final Map<String, String> fences = new HashMap<>();
    
    @BeforeEach
    void setUp() {
        ReflectionUtils.setFieldValue(shardingService, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(shardingService, "leaderService", leaderService);
        ReflectionUtils.setFieldValue(shardingService, "configService", configService);
        ReflectionUtils.setFieldValue(shardingService, "executionService", executionService);
        ReflectionUtils.setFieldValue(shardingService, "instanceService", instanceService);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        lenient().when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        lenient().when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        lenient().when(jobNodeStorage.isJobNodeExisted(anyString())).thenAnswer(invocation -> "leader/sharding/necessary".equals(invocation.getArgument(0)));
        lenient().when(jobNodeStorage.compareAndSetJobNode(anyString(), any(), any(), eq(false))).thenReturn(true);
        lenient().when(jobNodeStorage.compareAndSetJobNode(eq(ShardingNode.DEFERRED), any(), any(), eq(true))).thenReturn(true);
        lenient().when(jobNodeStorage.compareAndSetJobNode(argThat(node -> null != node && node.endsWith("/fence")), any(), anyString(), eq(false))).thenAnswer(invocation -> {
            fences.put(invocation.getArgument(0), invocation.getArgument(2));
            return true;
        });
        lenient().when(jobNodeStorage.getJobNodeDataDirectly(anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            if (!key.endsWith("/instance")) {
                return fences.get(key);
            }
            String fence = fences.get(key.replace("/instance", "/fence"));
            return null == fence ? null : ItemFence.parse(fence).getJobInstanceId();
        });
        lenient().when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenReturn(true);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertShardingReplacesFenceOfShardingItemWhichIsBeingFailedOverWhenFailoverIsDisabled() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").monitorExecution(false).build());
        lenient().when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(true);
        fences.put("sharding/0/fence", "3:127.0.0.2@-@0");
        shardingService.shardingIfNecessary();
        assertThat(fences.get("sharding/0/fence"), is("1:127.0.0.1@-@0"));
    }
    
    @Test
    void assertShardingKeepsFenceOfShardingItemWhichFailoverClaimsSinceItsFenceWasRead() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).failover(true).build());
        // A failover claims the flagged sharding item 1 right after the sharding has read its fence.
        lenient().when(jobNodeStorage.isJobNodeExisted("leader/failover/items/1")).thenReturn(true);
        doReturn(false).when(jobNodeStorage).compareAndSetJobNode(eq("sharding/1/fence"), any(), any(), eq(false));
        shardingService.shardingIfNecessary();
        assertThat(fences.get("sharding/2/fence"), is("1:127.0.0.1@-@0"));
        verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertShardingKeepsFenceOfShardingItemWhichFailoverHasClaimedSinceItsFenceWasRead() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).failover(true).build());
        // The claim is complete, so the sharding item has its failover node and is no longer flagged when the compare-and-set of the sharding fails.
        when(jobNodeStorage.isJobNodeExisted("sharding/1/failover")).thenReturn(false, true);
        doReturn(false).when(jobNodeStorage).compareAndSetJobNode(eq("sharding/1/fence"), any(), any(), eq(false));
        shardingService.shardingIfNecessary();
        assertThat(fences.get("sharding/2/fence"), is("1:127.0.0.1@-@0"));
        verify(jobNodeStorage).executeInTransactionStrict(any(List.class));
        verify(jobNodeStorage, never()).createJobNodeIfNeeded("leader/sharding/necessary");
    }
    
    @Test
    void assertTakeBackShardingItemsTakesItemWithLeftOverFailoverNodesWhenFailoverIsDisabled() {
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        fences.put("sharding/0/fence", "3:127.0.0.2@-@0");
        lenient().when(jobNodeStorage.isJobNodeExisted(anyString())).thenReturn(false);
        lenient().when(jobNodeStorage.isJobNodeExisted("leader/failover/items/0")).thenReturn(true);
        lenient().when(jobNodeStorage.isJobNodeExisted("sharding/0/failover")).thenReturn(true);
        lenient().when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance")).thenReturn("127.0.0.1@-@0");
        lenient().when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/instance/fenced")).thenReturn("3");
        lenient().when(jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip")).thenReturn(null);
        assertThat(shardingService.takeBackShardingItems(Collections.singletonList(0), "127.0.0.1@-@0"), is(Collections.singletonMap(0, "1:127.0.0.1@-@0")));
    }
}
