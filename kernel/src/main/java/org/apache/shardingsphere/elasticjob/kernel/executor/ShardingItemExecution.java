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
 *
 * <p>
 * When the job is shut down while the sharding item is executing, its running node is kept, so that the others do not run it at the same time.
 * The node is released when the sharding item returns, as the job has then finished it. A sharding item which is abandoned before it starts never runs.
 * </p>
 */
@RequiredArgsConstructor
final class ShardingItemExecution {
    
    /**
     * Outcome of the sharding item when the execution is over, while the job is shut down.
     */
    enum Outcome {
        
        FINISHED, KEPT, NOT_RUN
    }
    
    private enum State {
        
        NEW, STARTED, RETURNED, ABANDONED
    }
    
    @Getter
    private final int item;
    
    @Getter
    private final JobExecutionEvent startEvent;
    
    @Getter
    @Setter
    private String jobInstanceId;
    
    @Getter
    @Setter
    private long connectionVersion;
    
    @Getter
    @Setter
    private long fencingToken;
    
    private State state = State.NEW;
    
    private boolean completed;
    
    // Read without the lock, which a thread holds while it reports the result.
    @Getter
    private volatile boolean reported;
    
    private boolean keptRunningNode;
    
    private boolean fenced;
    
    private boolean interruptedByConnectionLoss;
    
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
        reported = true;
        return true;
    }
    
    /**
     * Start the execution, unless the sharding item has been abandoned before it started.
     *
     * @return whether the sharding item may run
     */
    synchronized boolean markStarted() {
        if (State.NEW != state) {
            return false;
        }
        state = State.STARTED;
        return true;
    }
    
    /**
     * Abandon the sharding item, if it has not started yet, so that it never runs.
     *
     * @return whether the sharding item has been abandoned by this call
     */
    synchronized boolean abandonIfNotStarted() {
        if (State.NEW != state) {
            return false;
        }
        state = State.ABANDONED;
        return true;
    }
    
    /**
     * Abandon the sharding item as fenced, if it has not started yet, so that it never runs.
     *
     * @return whether the sharding item has been abandoned as fenced by this call
     */
    synchronized boolean abandonAsFenced() {
        if (!abandonIfNotStarted()) {
            return false;
        }
        fenced = true;
        return true;
    }
    
    /**
     * Judge whether the sharding item has been abandoned as fenced.
     *
     * @return whether the sharding item has been fenced
     */
    synchronized boolean isFenced() {
        return fenced;
    }
    
    /**
     * Mark that the thread of the sharding item has been interrupted while it executed, as the registry center connection has been lost.
     */
    synchronized void markInterruptedByConnectionLoss() {
        interruptedByConnectionLoss = true;
    }
    
    /**
     * Judge whether the thread of the sharding item has been interrupted while it executed, as the registry center connection has been lost.
     *
     * @return whether the execution has been interrupted by the loss of the connection
     */
    synchronized boolean isInterruptedByConnectionLoss() {
        return interruptedByConnectionLoss;
    }
    
    /**
     * Judge whether the job has returned for the sharding item, so that it has run and nothing executes it any more.
     *
     * @return whether the sharding item has returned
     */
    synchronized boolean isReturned() {
        return State.RETURNED == state;
    }
    
    /**
     * Judge whether the sharding item has started and has not returned yet, so that its thread may still be executing it, even if its execution has ended.
     *
     * @return whether the sharding item is executing on its thread
     */
    synchronized boolean isExecuting() {
        return State.STARTED == state;
    }
    
    /**
     * Judge whether the sharding item has been abandoned, so that it never runs.
     *
     * @return whether the sharding item is abandoned
     */
    synchronized boolean isAbandoned() {
        return State.ABANDONED == state;
    }
    
    /**
     * Mark that the job has returned for the sharding item, whether it succeeded or failed.
     *
     * @return whether the sharding item was kept at the completion of its execution, so its running node and its failover have to be completed now
     */
    synchronized boolean markReturned() {
        state = State.RETURNED;
        return keptRunningNode;
    }
    
    /**
     * Decide the outcome of the sharding item when the execution is over, while the job is shut down.
     *
     * <p>
     * A sharding item which has returned is finished. One which has not started is abandoned here, so that it never runs, even if the pool still has
     * it queued, or it has never been submitted to the pool. Any other one may still be running, so its running node is kept, to be released when it returns.
     * </p>
     *
     * @return the outcome of the sharding item
     */
    synchronized Outcome decideOutcomeAtCompletion() {
        if (State.RETURNED == state) {
            return Outcome.FINISHED;
        }
        if (State.NEW == state) {
            state = State.ABANDONED;
        }
        if (State.ABANDONED == state) {
            return Outcome.NOT_RUN;
        }
        keptRunningNode = true;
        return Outcome.KEPT;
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
