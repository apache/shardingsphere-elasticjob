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

package org.apache.shardingsphere.elasticjob.kernel.executor;

import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;

import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Job whose given sharding items are stuck, also when they are interrupted, until they are released.
 */
final class StuckJob implements Answer<Object> {
    
    private final Collection<Integer> stuckItems;
    
    private final boolean failAfterRelease;
    
    private final CountDownLatch started;
    
    private final CountDownLatch interrupted;
    
    private final CountDownLatch released = new CountDownLatch(1);
    
    private volatile Thread stuckThread;
    
    StuckJob(final boolean failAfterRelease, final Integer... stuckItems) {
        this.stuckItems = Arrays.asList(stuckItems);
        this.failAfterRelease = failAfterRelease;
        started = new CountDownLatch(stuckItems.length);
        interrupted = new CountDownLatch(stuckItems.length);
    }
    
    @Override
    public Object answer(final InvocationOnMock invocation) {
        ShardingContext shardingContext = invocation.getArgument(3);
        if (!stuckItems.contains(shardingContext.getShardingItem())) {
            return null;
        }
        stuckThread = Thread.currentThread();
        started.countDown();
        while (0L < released.getCount()) {
            try {
                released.await();
            } catch (final InterruptedException ex) {
                interrupted.countDown();
            }
        }
        if (failAfterRelease) {
            throw new IllegalStateException("Failed after timeout.");
        }
        return null;
    }
    
    boolean awaitStarted() throws InterruptedException {
        return started.await(5L, TimeUnit.SECONDS);
    }
    
    Thread getStuckThread() {
        return stuckThread;
    }
    
    boolean awaitInterrupted() throws InterruptedException {
        return interrupted.await(5L, TimeUnit.SECONDS);
    }
    
    void release() {
        released.countDown();
    }
}
