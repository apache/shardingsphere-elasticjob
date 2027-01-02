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

package org.apache.shardingsphere.elasticjob.spi.listener.param;

import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShardingContextsTest {
    
    @Test
    void assertCreateShardingContext() {
        ShardingContexts shardingContexts = createShardingContexts();
        ShardingContext actual = shardingContexts.createShardingContext(1);
        assertThat(actual.getJobName(), is(shardingContexts.getJobName()));
        assertThat(actual.getTaskId(), is(shardingContexts.getTaskId()));
        assertThat(actual.getShardingTotalCount(), is(shardingContexts.getShardingTotalCount()));
        assertThat(actual.getJobParameter(), is(shardingContexts.getJobParameter()));
        assertThat(actual.getShardingItem(), is(1));
        assertThat(actual.getShardingParameter(), is(shardingContexts.getShardingItemParameters().get(1)));
    }
    
    @Test
    void assertCreateShardingContextWithFencingTokenOfShardingItem() {
        ShardingContexts shardingContexts = createShardingContexts();
        Map<Integer, Long> fencingTokens = new HashMap<>(2, 1F);
        fencingTokens.put(0, 3L);
        fencingTokens.put(1, 8L);
        shardingContexts.setFencingTokens(fencingTokens);
        assertThat(shardingContexts.createShardingContext(0).getFencingToken(), is(3L));
        assertThat(shardingContexts.createShardingContext(1).getFencingToken(), is(8L));
    }
    
    @Test
    void assertGetFencingTokenOfShardingItemWithoutToken() {
        ShardingContexts shardingContexts = createShardingContexts();
        assertThat(shardingContexts.getFencingToken(1), is(0L));
        shardingContexts.setFencingTokens(Collections.singletonMap(0, 3L));
        assertThat(shardingContexts.getFencingToken(0), is(3L));
        assertThat(shardingContexts.getFencingToken(1), is(0L));
        assertThat(shardingContexts.createShardingContext(1).getFencingToken(), is(0L));
    }
    
    @Test
    void assertNewShardingContextsWithJobEventSamplingCountHasNoFencingToken() {
        Map<Integer, String> map = new HashMap<>(1, 1F);
        map.put(0, "A");
        ShardingContexts shardingContexts = new ShardingContexts("fake_task_id", "test_job", 1, "", map, 5);
        assertThat(shardingContexts.getJobEventSamplingCount(), is(5));
        assertTrue(shardingContexts.getFencingTokens().isEmpty());
        assertThat(shardingContexts.getFencingToken(0), is(0L));
    }
    
    private ShardingContexts createShardingContexts() {
        Map<Integer, String> map = new HashMap<>(2, 1F);
        map.put(0, "A");
        map.put(1, "B");
        return new ShardingContexts("fake_task_id", "test_job", 2, "", map);
    }
}
