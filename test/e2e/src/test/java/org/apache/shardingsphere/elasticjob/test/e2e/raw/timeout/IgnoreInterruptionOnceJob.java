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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.timeout;

import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public final class IgnoreInterruptionOnceJob implements SimpleJob {
    
    private final AtomicInteger executionCount = new AtomicInteger();
    
    private final List<Long> startMillis = new CopyOnWriteArrayList<>();
    
    private final CountDownLatch released = new CountDownLatch(1);
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        startMillis.add(System.currentTimeMillis());
        if (1 != executionCount.incrementAndGet()) {
            return;
        }
        // Keeps running after being interrupted, until it is released, as a job which ignores the interruption does.
        boolean interrupted = false;
        while (0 < released.getCount()) {
            try {
                released.await();
            } catch (final InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
    
    /**
     * Let the first execution return.
     */
    public void release() {
        released.countDown();
    }
    
    /**
     * Get execution count.
     *
     * @return execution count
     */
    public int getExecutionCount() {
        return executionCount.get();
    }
    
    /**
     * Get the times at which the executions started.
     *
     * @return start times in milliseconds
     */
    public List<Long> getStartMillis() {
        return startMillis;
    }
}
