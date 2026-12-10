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

package org.apache.shardingsphere.elasticjob.kernel.listener;

import com.google.common.base.Preconditions;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.infra.time.TimeService;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.kernel.internal.guarantee.GuaranteeService;

import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/**
 * Distributed once ElasticJob listener.
 */
@Slf4j
public abstract class AbstractDistributeOnceElasticJobListener implements ElasticJobListener {
    
    private static final long REGISTRATION_CHECK_INTERVAL_MILLISECONDS = 100L;
    
    private static final long MAX_WAIT_SLICE_MILLISECONDS = 1000L;
    
    private static final long LONG_WAIT_WARNING_INTERVAL_MILLISECONDS = 60000L;
    
    private final long startedTimeoutMilliseconds;
    
    private final Object startedWait = new Object();
    
    private final long completedTimeoutMilliseconds;
    
    private final Object completedWait = new Object();
    
    @Setter
    private GuaranteeService guaranteeService;
    
    private final TimeService timeService = new TimeService();
    
    /**
     * Construct distributed once ElasticJob listener.
     *
     * @param startedTimeoutMilliseconds max milliseconds to wait for all sharding items to start, must be positive, use {@link Long#MAX_VALUE} to wait without a time limit
     * @param completedTimeoutMilliseconds max milliseconds to wait for all sharding items to complete, must be positive, use {@link Long#MAX_VALUE} to wait without a time limit
     * @throws IllegalArgumentException if any timeout is not positive
     */
    public AbstractDistributeOnceElasticJobListener(final long startedTimeoutMilliseconds, final long completedTimeoutMilliseconds) {
        Preconditions.checkArgument(startedTimeoutMilliseconds > 0L,
                "startedTimeoutMilliseconds must be positive, but was %s. Use Long.MAX_VALUE to wait without a time limit.", startedTimeoutMilliseconds);
        Preconditions.checkArgument(completedTimeoutMilliseconds > 0L,
                "completedTimeoutMilliseconds must be positive, but was %s. Use Long.MAX_VALUE to wait without a time limit.", completedTimeoutMilliseconds);
        this.startedTimeoutMilliseconds = startedTimeoutMilliseconds;
        this.completedTimeoutMilliseconds = completedTimeoutMilliseconds;
    }
    
    @Override
    public final void beforeJobExecuted(final ShardingContexts shardingContexts) {
        Set<Integer> shardingItems = shardingContexts.getShardingItemParameters().keySet();
        if (shardingItems.isEmpty()) {
            return;
        }
        GuaranteeWait guaranteeWait = new GuaranteeWait(startedWait, startedTimeoutMilliseconds, shardingContexts, "started", guaranteeService::getStartedCount);
        guaranteeService.registerStart(shardingItems);
        if (guaranteeWait.waitUntil(() -> guaranteeService.isRegisterStartSuccess(shardingItems), REGISTRATION_CHECK_INTERVAL_MILLISECONDS)) {
            if (guaranteeService.isAllStarted()) {
                guaranteeService.executeInLeaderForLastStarted(this, shardingContexts);
                return;
            }
            if (guaranteeWait.waitUntil(() -> !guaranteeService.isRegisterStartSuccess(shardingItems), MAX_WAIT_SLICE_MILLISECONDS)) {
                return;
            }
        }
        if (guaranteeWait.isTimeout()) {
            guaranteeService.clearAllStartedInfo();
            handleTimeout(startedTimeoutMilliseconds);
        }
    }
    
    @Override
    public final void afterJobExecuted(final ShardingContexts shardingContexts) {
        Set<Integer> shardingItems = shardingContexts.getShardingItemParameters().keySet();
        if (shardingItems.isEmpty()) {
            return;
        }
        GuaranteeWait guaranteeWait = new GuaranteeWait(completedWait, completedTimeoutMilliseconds, shardingContexts, "completed", guaranteeService::getCompletedCount);
        guaranteeService.registerComplete(shardingItems);
        if (guaranteeWait.waitUntil(() -> guaranteeService.isRegisterCompleteSuccess(shardingItems), REGISTRATION_CHECK_INTERVAL_MILLISECONDS)) {
            if (guaranteeService.isAllCompleted()) {
                guaranteeService.executeInLeaderForLastCompleted(this, shardingContexts);
                return;
            }
            if (guaranteeWait.waitUntil(() -> !guaranteeService.isRegisterCompleteSuccess(shardingItems), MAX_WAIT_SLICE_MILLISECONDS)) {
                return;
            }
        }
        if (guaranteeWait.isTimeout()) {
            guaranteeService.clearAllCompletedInfo();
            handleTimeout(completedTimeoutMilliseconds);
        }
    }
    
    private void handleTimeout(final long timeoutMilliseconds) {
        throw new JobSystemException("Job timeout. timeout mills is %s.", timeoutMilliseconds);
    }
    
    /**
     * Do before job executed at last sharding job started.
     *
     * @param shardingContexts sharding contexts
     */
    public abstract void doBeforeJobExecutedAtLastStarted(ShardingContexts shardingContexts);
    
    /**
     * Do after job executed at last sharding job completed.
     *
     * @param shardingContexts sharding contexts
     */
    public abstract void doAfterJobExecutedAtLastCompleted(ShardingContexts shardingContexts);
    
    /**
     * Notify waiting task start.
     */
    public void notifyWaitingTaskStart() {
        synchronized (startedWait) {
            startedWait.notifyAll();
        }
    }
    
    /**
     * Notify waiting task complete.
     */
    public void notifyWaitingTaskComplete() {
        synchronized (completedWait) {
            completedWait.notifyAll();
        }
    }
    
    private final class GuaranteeWait {
        
        private final Object monitor;
        
        private final long timeoutMilliseconds;
        
        private final ShardingContexts shardingContexts;
        
        private final String state;
        
        private final IntSupplier registeredCountSupplier;
        
        private final long beginMilliseconds;
        
        private long nextWarningMilliseconds = LONG_WAIT_WARNING_INTERVAL_MILLISECONDS;
        
        GuaranteeWait(final Object monitor, final long timeoutMilliseconds, final ShardingContexts shardingContexts, final String state, final IntSupplier registeredCountSupplier) {
            this.monitor = monitor;
            this.timeoutMilliseconds = timeoutMilliseconds;
            this.shardingContexts = shardingContexts;
            this.state = state;
            this.registeredCountSupplier = registeredCountSupplier;
            beginMilliseconds = timeService.getCurrentMillis();
        }
        
        boolean waitUntil(final BooleanSupplier condition, final long maxWaitSliceMilliseconds) {
            // Check the condition while holding the monitor so that a notification sent after the check is not lost, and wait in slices in case a notification never arrives.
            synchronized (monitor) {
                while (!Thread.currentThread().isInterrupted()) {
                    if (condition.getAsBoolean()) {
                        return true;
                    }
                    long elapsedMilliseconds = getElapsedMilliseconds();
                    if (elapsedMilliseconds >= timeoutMilliseconds) {
                        return false;
                    }
                    warnIfWaitingLong(elapsedMilliseconds);
                    try {
                        monitor.wait(Math.min(timeoutMilliseconds - elapsedMilliseconds, maxWaitSliceMilliseconds));
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
                return false;
            }
        }
        
        boolean isTimeout() {
            return getElapsedMilliseconds() >= timeoutMilliseconds;
        }
        
        private long getElapsedMilliseconds() {
            return Math.max(0L, timeService.getCurrentMillis() - beginMilliseconds);
        }
        
        private void warnIfWaitingLong(final long elapsedMilliseconds) {
            if (elapsedMilliseconds < nextWarningMilliseconds) {
                return;
            }
            log.warn("Job '{}' has been waiting {} ms in distributed once listener '{}' for all sharding items to be {}, {}/{} sharding items {}, timeout is {} ms.",
                    shardingContexts.getJobName(), elapsedMilliseconds, getType(), state, registeredCountSupplier.getAsInt(), shardingContexts.getShardingTotalCount(), state, timeoutMilliseconds);
            nextWarningMilliseconds = (elapsedMilliseconds / LONG_WAIT_WARNING_INTERVAL_MILLISECONDS + 1L) * LONG_WAIT_WARNING_INTERVAL_MILLISECONDS;
        }
    }
}
