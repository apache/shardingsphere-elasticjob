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

import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent.ExecutionSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShardingItemExecutionTest {
    
    @Test
    void assertStart() throws InterruptedException {
        ShardingItemExecution first = createExecution(0);
        ShardingItemExecution second = createExecution(1);
        BlockingQueue<ShardingItemExecution> startedExecutions = new LinkedBlockingQueue<>();
        first.start(startedExecutions);
        second.start(startedExecutions);
        assertThat(startedExecutions.take(), is(first));
        assertThat(startedExecutions.take(), is(second));
        assertThat(first.getThread(), is(Thread.currentThread()));
        assertTrue(second.getStartNanos() - first.getStartNanos() >= 0L);
    }
    
    @Test
    void assertIsReturnedOnlyAfterMarkReturned() {
        ShardingItemExecution execution = createExecution(0);
        assertFalse(execution.isReturned());
        execution.start(new LinkedBlockingQueue<>());
        assertTrue(execution.markStarted());
        // The execution may have ended by its timeout, but the thread is still executing the sharding item until it returns.
        assertTrue(execution.complete(() -> {
        }));
        assertFalse(execution.isReturned());
        execution.markReturned();
        assertTrue(execution.isReturned());
    }
    
    @Test
    void assertAbandonedBeforeStartIsNeverStarted() {
        ShardingItemExecution execution = createExecution(0);
        assertTrue(execution.abandonIfNotStarted());
        assertFalse(execution.markStarted());
        assertFalse(execution.isReturned());
    }
    
    @Test
    void assertIsExecutingOnlyWhileStartedAndNotReturned() {
        ShardingItemExecution execution = createExecution(0);
        execution.start(new LinkedBlockingQueue<>());
        assertFalse(execution.isExecuting());
        assertTrue(execution.markStarted());
        assertTrue(execution.isExecuting());
        assertTrue(execution.complete(() -> {
        }));
        assertTrue(execution.isExecuting());
        execution.markReturned();
        assertFalse(execution.isExecuting());
    }
    
    @Test
    void assertAbandonedAsFencedIsNotExecuting() {
        ShardingItemExecution execution = createExecution(0);
        execution.start(new LinkedBlockingQueue<>());
        assertTrue(execution.abandonAsFenced());
        assertFalse(execution.isExecuting());
    }
    
    @Test
    void assertAbandonAsFencedSucceedsOnlyOnce() {
        ShardingItemExecution execution = createExecution(0);
        assertFalse(execution.isFenced());
        assertTrue(execution.abandonAsFenced());
        assertTrue(execution.isFenced());
        assertTrue(execution.isAbandoned());
        assertFalse(execution.abandonAsFenced());
        assertTrue(execution.isFenced());
    }
    
    @Test
    void assertAbandonAsFencedFailsWhenShardingItemWasAbandonedBeforeStart() {
        ShardingItemExecution execution = createExecution(0);
        assertTrue(execution.abandonIfNotStarted());
        assertFalse(execution.abandonAsFenced());
        assertFalse(execution.isFenced());
        assertTrue(execution.isAbandoned());
    }
    
    @Test
    void assertAbandonAsFencedFailsWhenShardingItemHasStarted() {
        ShardingItemExecution execution = createExecution(0);
        assertTrue(execution.markStarted());
        assertFalse(execution.abandonAsFenced());
        assertFalse(execution.isFenced());
        assertFalse(execution.isAbandoned());
        assertTrue(execution.isExecuting());
    }
    
    @Test
    void assertCompleteSucceedsOnlyOnce() {
        ShardingItemExecution execution = createExecution(0);
        AtomicInteger reportCount = new AtomicInteger();
        assertTrue(execution.complete(reportCount::incrementAndGet));
        assertFalse(execution.complete(reportCount::incrementAndGet));
        assertThat(reportCount.get(), is(1));
    }
    
    @Test
    @Timeout(10)
    void assertCompleteReturnsAfterTheReportOfAnotherThread() throws InterruptedException {
        ShardingItemExecution execution = createExecution(0);
        CountDownLatch reporting = new CountDownLatch(1);
        CountDownLatch reportReleased = new CountDownLatch(1);
        AtomicBoolean reported = new AtomicBoolean();
        Thread first = new Thread(() -> execution.complete(() -> {
            reporting.countDown();
            Uninterruptibles.awaitUninterruptibly(reportReleased);
            reported.set(true);
        }));
        AtomicBoolean secondCompleted = new AtomicBoolean(true);
        AtomicBoolean reportedWhenSecondReturned = new AtomicBoolean();
        Thread second = new Thread(() -> {
            secondCompleted.set(execution.complete(() -> {
            }));
            reportedWhenSecondReturned.set(reported.get());
        });
        first.start();
        assertTrue(reporting.await(5L, TimeUnit.SECONDS));
        second.start();
        second.join(100L);
        assertTrue(second.isAlive());
        reportReleased.countDown();
        first.join();
        second.join();
        assertFalse(secondCompleted.get());
        assertTrue(reportedWhenSecondReturned.get());
    }
    
    private ShardingItemExecution createExecution(final int item) {
        return new ShardingItemExecution(item, new JobExecutionEvent("localhost", "127.0.0.1", "fake_task_id", "test_job", ExecutionSource.NORMAL_TRIGGER, item));
    }
}
