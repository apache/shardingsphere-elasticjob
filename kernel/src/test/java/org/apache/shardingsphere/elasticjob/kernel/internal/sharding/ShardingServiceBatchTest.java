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
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShardingServiceBatchTest {
    
    private static final String JOB_NAME = "test_sharding_batch_job";
    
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
    
    private final ShardingService shardingService = new ShardingService(null, JOB_NAME);
    
    @BeforeEach
    void setUp() {
        ReflectionUtils.setFieldValue(shardingService, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(shardingService, "leaderService", leaderService);
        ReflectionUtils.setFieldValue(shardingService, "configService", configService);
        ReflectionUtils.setFieldValue(shardingService, "executionService", executionService);
        ReflectionUtils.setFieldValue(shardingService, "instanceService", instanceService);
        JobRegistry.getInstance().addJobInstance(JOB_NAME, new JobInstance("127.0.0.1@-@0", null, "127.0.0.1"));
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(new JobInstance("127.0.0.1@-@0")));
        when(leaderService.isLeaderUntilBlock()).thenReturn(true);
        lenient().when(jobNodeStorage.isJobNodeExisted(anyString())).thenAnswer(invocation -> "leader/sharding/necessary".equals(invocation.getArgument(0)));
        // The fences and the instance nodes read as they were written, or the leader would shard again.
        Map<String, String> fences = new HashMap<>();
        when(jobNodeStorage.compareAndSetJobNode(anyString(), any(), any(), eq(false))).thenAnswer(invocation -> {
            fences.put(invocation.getArgument(0), String.valueOf((Object) invocation.getArgument(2)));
            return true;
        });
        lenient().when(jobNodeStorage.compareAndSetJobNode(eq(ShardingNode.DEFERRED), any(), any(), eq(true))).thenReturn(true);
        when(jobNodeStorage.getJobNodeDataDirectly(anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            return key.endsWith("/instance") ? "127.0.0.1@-@0" : fences.get(key);
        });
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
    }
    
    @SuppressWarnings("unchecked")
    @Test
    void assertShardingResultOfLargeJobIsWrittenInBatches() {
        // An instance node and a fence marker for each sharding item, and the removal of the sharding flag, more than one transaction takes.
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder(JOB_NAME, 1500).cron("0/1 * * * * ?").monitorExecution(false).build());
        List<List<TransactionOperation>> batches = new ArrayList<>();
        when(jobNodeStorage.executeInTransactionStrict(any(List.class))).thenAnswer(invocation -> batches.add(new ArrayList<>(invocation.getArgument(0))));
        shardingService.shardingIfNecessary();
        assertThat(batches.size(), is(2));
        assertTrue(batches.stream().allMatch(each -> 2000 >= each.size()));
        // The instance node and the fence marker of a sharding item are written in one transaction, and the sharding flag is removed by the last one.
        for (List<TransactionOperation> each : batches) {
            List<String> instanceNodes = each.stream().map(TransactionOperation::getKey).filter(key -> key.endsWith("/instance")).collect(Collectors.toList());
            assertTrue(instanceNodes.stream().allMatch(key -> each.stream().anyMatch(operation -> (key + "/fenced").equals(operation.getKey()))));
        }
        List<String> last = describe(batches.get(1));
        assertThat(last.get(last.size() - 1), is("DELETE /test_sharding_batch_job/leader/sharding/necessary"));
        assertFalse(describe(batches.get(0)).contains("DELETE /test_sharding_batch_job/leader/sharding/necessary"));
    }
    
    private List<String> describe(final List<TransactionOperation> operations) {
        return operations.stream().map(each -> each.getType() + " " + each.getKey()).collect(Collectors.toList());
    }
}
