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

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Execution of one sharding item in one round of the job.
 *
 * <p>
 * With an execution timeout, two threads race to report the result of the sharding item: the thread executing it when the job returns or fails,
 * and the thread waiting for it when the timeout elapses or when it is interrupted. Whoever completes the execution first reports the result,
 * the other one discards its own.
 * </p>
 */
@RequiredArgsConstructor
final class ShardingItemExecution {
    
    @Getter
    private final int item;
    
    @Getter
    private final JobExecutionEvent startEvent;
    
    private boolean completed;
    
    private boolean returned;
    
    @Getter
    private volatile long startNanos;
    
    @Getter
    private volatile Thread thread;
    
    @Getter
    @Setter
    private Future<?> future;
    
    /**
     * Start the execution on the current thread.
     *
     * <p>
     * The start time is taken and the execution is queued at the same moment, so that the order of the queue is the order of the start times.
     * As every sharding item has the same timeout, it is also the order of the deadlines.
     * </p>
     *
     * @param startedExecutions queue of the started executions
     */
    void start(final BlockingQueue<ShardingItemExecution> startedExecutions) {
        thread = Thread.currentThread();
        synchronized (startedExecutions) {
            startNanos = System.nanoTime();
            startedExecutions.add(this);
        }
    }
    
    /**
     * Complete the execution and report its result, unless it has already been completed.
     *
     * <p>
     * The result is reported while the execution is locked, so when this method returns, the result has been reported, no matter by which thread.
     * </p>
     *
     * @param report reports the result of the sharding item
     * @return {@code true} if the execution is completed by this call, {@code false} if it has already been completed by another thread
     */
    synchronized boolean complete(final Runnable report) {
        if (completed) {
            return false;
        }
        completed = true;
        report.run();
        return true;
    }
    
    /**
     * Mark that the job has returned for the sharding item, whether it succeeded or failed.
     */
    synchronized void markReturned() {
        returned = true;
    }
    
    /**
     * Judge whether the sharding item has finished.
     *
     * <p>
     * A sharding item has finished when the job has returned for it, or when its execution has been completed by the timeout or the cancellation.
     * A sharding item which has finished may still be running, when it has timed out, but its execution is over for the job.
     * </p>
     *
     * @return whether the sharding item has finished
     */
    synchronized boolean isFinished() {
        return completed || returned;
    }
    
    /**
     * Get milliseconds elapsed since the execution started.
     *
     * @return elapsed milliseconds
     */
    long getElapsedMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }
}
