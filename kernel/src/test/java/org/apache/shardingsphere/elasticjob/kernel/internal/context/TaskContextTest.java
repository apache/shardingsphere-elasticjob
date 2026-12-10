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

package org.apache.shardingsphere.elasticjob.kernel.internal.context;

import org.apache.shardingsphere.elasticjob.kernel.infra.env.IpUtils;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.kernel.internal.context.TaskContext.MetaInfo;
import org.apache.shardingsphere.elasticjob.kernel.internal.context.fixture.TaskNode;
import org.hamcrest.CoreMatchers;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskContextTest {
    
    @Test
    void assertNew() {
        TaskContext actual = new TaskContext("test_job", Collections.singletonList(0), ExecutionType.READY, "slave-S0");
        assertThat(actual.getMetaInfo().getJobName(), is("test_job"));
        assertThat(actual.getMetaInfo().getShardingItems().get(0), is(0));
        assertThat(actual.getType(), CoreMatchers.is(ExecutionType.READY));
        assertThat(actual.getSlaveId(), is("slave-S0"));
        assertThat(actual.getId(), startsWith(TaskNode.builder().build().getTaskNodeValue().substring(0, TaskNode.builder().build().getTaskNodeValue().length() - 1)));
    }
    
    @Test
    void assertNewWithoutSlaveId() {
        TaskContext actual = new TaskContext("test_job", Collections.singletonList(0), ExecutionType.READY);
        assertThat(actual.getSlaveId(), is("unassigned-slave"));
    }
    
    @Test
    void assertNewWithConsecutiveShardingItems() {
        TaskContext actual = new TaskContext("test_job", Arrays.asList(0, 1, 2, 3), ExecutionType.READY, "slave-S0");
        assertThat(actual.getId(), startsWith("test_job@-@0-3@-@READY@-@slave-S0@-@"));
        assertThat(actual.getMetaInfo().getShardingItems(), is(Arrays.asList(0, 1, 2, 3)));
    }
    
    @Test
    void assertGetMetaInfo() {
        TaskContext actual = new TaskContext("test_job", Collections.singletonList(0), ExecutionType.READY, "slave-S0");
        assertThat(actual.getMetaInfo().toString(), is("test_job@-@0"));
    }
    
    @Test
    void assertMetaInfoToStringWithConsecutiveShardingItems() {
        assertThat(new MetaInfo("test_job", Arrays.asList(0, 1, 2, 3, 5, 7, 8, 9)).toString(), is("test_job@-@0-3,5,7-9"));
    }
    
    @Test
    void assertMetaInfoToStringWithTwoConsecutiveShardingItems() {
        assertThat(new MetaInfo("test_job", Arrays.asList(0, 1, 3, 4)).toString(), is("test_job@-@0,1,3,4"));
    }
    
    @Test
    void assertMetaInfoToStringWithUnorderedAndDuplicatedShardingItems() {
        assertThat(new MetaInfo("test_job", Arrays.asList(9, 2, 0, 1, 2, 7, 8, 5, 9)).toString(), is("test_job@-@0-2,5,7-9"));
    }
    
    @Test
    void assertMetaInfoToStringWithoutShardingItems() {
        assertThat(new MetaInfo("test_job", Collections.emptyList()).toString(), is("test_job@-@"));
    }
    
    @Test
    void assertTaskContextFrom() {
        TaskContext actual = TaskContext.from(TaskNode.builder().build().getTaskNodeValue());
        assertThat(actual.getId(), is(TaskNode.builder().build().getTaskNodeValue()));
        assertThat(actual.getMetaInfo().getJobName(), is("test_job"));
        assertThat(actual.getMetaInfo().getShardingItems().get(0), is(0));
        assertThat(actual.getType(), CoreMatchers.is(ExecutionType.READY));
        assertThat(actual.getSlaveId(), is("slave-S0"));
    }
    
    @Test
    void assertTaskContextFromWithJobInstanceId() {
        TaskContext actual = TaskContext.from("test_job@-@0,1@-@READY@-@172.17.0.2@-@1-3f2a9c1e");
        assertThat(actual.getMetaInfo().getJobName(), is("test_job"));
        assertThat(actual.getMetaInfo().getShardingItems(), is(Arrays.asList(0, 1)));
        assertThat(actual.getType(), is(ExecutionType.READY));
        assertThat(actual.getSlaveId(), is("172.17.0.2"));
    }
    
    @Test
    void assertTaskContextFromWithLocalJobInstanceId() {
        TaskContext actual = TaskContext.from(String.join(JobInstance.DELIMITER, "test_job", "", "READY", new JobInstance().getJobInstanceId()));
        assertThat(actual.getMetaInfo().getJobName(), is("test_job"));
        assertTrue(actual.getMetaInfo().getShardingItems().isEmpty());
        assertThat(actual.getType(), is(ExecutionType.READY));
        assertThat(actual.getSlaveId(), is(IpUtils.getIp()));
    }
    
    @Test
    void assertMetaInfoFromWithMetaInfo() {
        MetaInfo actual = MetaInfo.from("test_job@-@1");
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getShardingItems().get(0), is(1));
    }
    
    @Test
    void assertMetaInfoFromWithTaskId() {
        MetaInfo actual = MetaInfo.from("test_job@-@1@-@READY@-@unassigned-slave@-@0");
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getShardingItems().get(0), is(1));
    }
    
    @Test
    void assertMetaInfoFromWithMetaInfoWithoutShardingItems() {
        MetaInfo actual = MetaInfo.from("test_job@-@");
        assertThat(actual.getJobName(), is("test_job"));
        assertTrue(actual.getShardingItems().isEmpty());
    }
    
    @Test
    void assertMetaInfoFromWithTaskIdWithoutShardingItems() {
        MetaInfo actual = MetaInfo.from("test_job@-@@-@READY@-@unassigned-slave@-@0");
        assertThat(actual.getJobName(), is("test_job"));
        assertTrue(actual.getShardingItems().isEmpty());
    }
    
    @Test
    void assertMetaInfoFromWithShardingItemsRanges() {
        MetaInfo actual = MetaInfo.from("test_job@-@0-3,5,7-9");
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getShardingItems(), is(Arrays.asList(0, 1, 2, 3, 5, 7, 8, 9)));
    }
    
    @Test
    void assertMetaInfoFromWithLegacyShardingItems() {
        MetaInfo actual = MetaInfo.from("test_job@-@0,1,2,3,5,7,8,9@-@READY@-@127.0.0.1@-@1");
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getShardingItems(), is(Arrays.asList(0, 1, 2, 3, 5, 7, 8, 9)));
    }
    
    @Test
    void assertMetaInfoFromWithInvalidShardingItemsRange() {
        assertThrows(IllegalStateException.class, () -> MetaInfo.from("test_job@-@3-1"));
    }
    
    @Test
    void assertTaskContextFromWithLargeNumberOfConsecutiveShardingItems() {
        List<Integer> shardingItems = IntStream.range(0, 1000).boxed().collect(Collectors.toList());
        String taskId = String.join("@-@", new MetaInfo("test_job", shardingItems).toString(), "READY", "127.0.0.1@-@1");
        assertThat(taskId, is("test_job@-@0-999@-@READY@-@127.0.0.1@-@1"));
        TaskContext actual = TaskContext.from(taskId);
        assertThat(actual.getMetaInfo().getShardingItems(), is(shardingItems));
        assertThat(actual.getSlaveId(), is("127.0.0.1"));
    }
    
    @Test
    void assertGetIdForUnassignedSlave() {
        assertThat(TaskContext.getIdForUnassignedSlave("test_job@-@0@-@READY@-@slave-S0@-@0"), is("test_job@-@0@-@READY@-@unassigned-slave@-@0"));
    }
    
    @Test
    void assertGetTaskName() {
        TaskContext actual = TaskContext.from(TaskNode.builder().build().getTaskNodeValue());
        assertThat(actual.getTaskName(), is("test_job@-@0@-@READY@-@slave-S0"));
    }
    
    @Test
    void assertGetExecutorId() {
        TaskContext actual = TaskContext.from(TaskNode.builder().build().getTaskNodeValue());
        assertThat(actual.getExecutorId("app"), is("app@-@slave-S0"));
    }
    
    @Test
    void assertSetSlaveId() {
        TaskContext actual = new TaskContext("test_job", Collections.singletonList(0), ExecutionType.READY, "slave-S0");
        assertThat(actual.getSlaveId(), is("slave-S0"));
        actual.setSlaveId("slave-S1");
        assertThat(actual.getSlaveId(), is("slave-S1"));
    }
    
    @Test
    void assertSetIdle() {
        TaskContext actual = new TaskContext("test_job", Collections.singletonList(0), ExecutionType.READY, "slave-S0");
        assertFalse(actual.isIdle());
        actual.setIdle(true);
        assertTrue(actual.isIdle());
    }
}
