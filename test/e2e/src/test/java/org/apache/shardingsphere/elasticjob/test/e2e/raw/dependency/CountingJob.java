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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.dependency;

import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class CountingJob implements SimpleJob {
    
    private final Map<Integer, AtomicInteger> executionCounts = new ConcurrentHashMap<>();
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        // Counted before the sharding item completes, so a completed round is always counted.
        executionCounts.computeIfAbsent(shardingContext.getShardingItem(), key -> new AtomicInteger()).incrementAndGet();
    }
    
    /**
     * Get execution count of a sharding item.
     *
     * @param item sharding item
     * @return execution count
     */
    public int getExecutionCount(final int item) {
        return executionCounts.getOrDefault(item, new AtomicInteger()).get();
    }
}
