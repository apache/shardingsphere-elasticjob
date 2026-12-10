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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.lastfire;

import lombok.Getter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Job whose first execution runs until it is released.
 */
final class BlockingFirstExecutionJob implements SimpleJob {
    
    private final CountDownLatch firstExecutionStarted = new CountDownLatch(1);
    
    private final CountDownLatch firstExecutionReleased = new CountDownLatch(1);
    
    @Getter
    private final List<Integer> executedItems = new CopyOnWriteArrayList<>();
    
    @Getter
    private volatile boolean interrupted;
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        executedItems.add(shardingContext.getShardingItem());
        if (1 != executedItems.size()) {
            return;
        }
        firstExecutionStarted.countDown();
        try {
            firstExecutionReleased.await(30L, TimeUnit.SECONDS);
        } catch (final InterruptedException ex) {
            interrupted = true;
            Thread.currentThread().interrupt();
        }
    }
    
    boolean awaitFirstExecutionStarted() throws InterruptedException {
        return firstExecutionStarted.await(30L, TimeUnit.SECONDS);
    }
    
    void releaseFirstExecution() {
        firstExecutionReleased.countDown();
    }
}
