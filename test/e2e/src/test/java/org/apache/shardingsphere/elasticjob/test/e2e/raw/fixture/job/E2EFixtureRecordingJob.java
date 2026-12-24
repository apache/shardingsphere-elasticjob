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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job;

import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Job which records its executions in the registry center, so that a test can tell which job instance has executed which sharding item.
 */
@RequiredArgsConstructor
public final class E2EFixtureRecordingJob implements SimpleJob {
    
    private final CoordinatorRegistryCenter regCenter;
    
    private final String instanceName;
    
    private final boolean blocking;
    
    private final Map<Integer, AtomicInteger> executionTimes = new ConcurrentHashMap<>();
    
    private final CountDownLatch neverReleased = new CountDownLatch(1);
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        int times = executionTimes.computeIfAbsent(shardingContext.getShardingItem(), key -> new AtomicInteger()).incrementAndGet();
        E2EFixtureJobRecords.recordExecution(regCenter, shardingContext.getJobName(), instanceName, shardingContext.getShardingItem(), times);
        if (blocking) {
            awaitNeverReleased();
        }
    }
    
    // A blocking job is still executing the sharding item when its job instance crashes, so that the sharding item has to fail over.
    private void awaitNeverReleased() {
        try {
            neverReleased.await();
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
