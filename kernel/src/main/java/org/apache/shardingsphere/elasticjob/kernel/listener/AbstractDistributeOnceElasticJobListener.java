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
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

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
    
    // The guarantee service of the execution on this thread. The listener can be bound to another job while an execution of a job that is shut down still runs.
    private final ThreadLocal<GuaranteeService> executionGuaranteeService = new ThreadLocal<>();
    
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
        GuaranteeService service = guaranteeService;
        executionGuaranteeService.set(service);
        GuaranteeWait guaranteeWait = new GuaranteeWait(service, startedWait, startedTimeoutMilliseconds, shardingContexts, "started", service::getStartedCount);
        BooleanSupplier registered = () -> service.isRegisterStartSuccess(shardingItems);
        if (guaranteeWait.register(() -> service.registerStart(shardingItems), registered, service::isStartedRegistrationCleared)) {
            if (service.isAllStarted()) {
                service.executeInLeaderForLastStarted(this, shardingContexts);
                return;
            }
            if (guaranteeWait.waitUntilCleared(registered)) {
                return;
            }
        }
        if (guaranteeWait.isTimeout()) {
            service.clearAllStartedInfo();
            handleTimeout(startedTimeoutMilliseconds);
        }
    }
    
    @Override
    public final void afterJobExecuted(final ShardingContexts shardingContexts) {
        Set<Integer> shardingItems = shardingContexts.getShardingItemParameters().keySet();
        if (shardingItems.isEmpty()) {
            return;
        }
        GuaranteeService service = Optional.ofNullable(executionGuaranteeService.get()).orElse(guaranteeService);
        executionGuaranteeService.remove();
        GuaranteeWait guaranteeWait = new GuaranteeWait(service, completedWait, completedTimeoutMilliseconds, shardingContexts, "completed", service::getCompletedCount);
        BooleanSupplier registered = () -> service.isRegisterCompleteSuccess(shardingItems);
        if (guaranteeWait.register(() -> service.registerComplete(shardingItems), registered, service::isCompletedRegistrationCleared)) {
            if (service.isAllCompleted()) {
                service.executeInLeaderForLastCompleted(this, shardingContexts);
                return;
            }
            if (guaranteeWait.waitUntilCleared(registered)) {
                return;
            }
        }
        if (guaranteeWait.isTimeout()) {
            service.clearAllCompletedInfo();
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
        
        private final GuaranteeService service;
        
        private final Object monitor;
        
        private final long timeoutMilliseconds;
        
        private final ShardingContexts shardingContexts;
        
        private final String state;
        
        private final IntSupplier registeredCountSupplier;
        
        private final long beginMilliseconds;
        
        private long nextWarningMilliseconds = LONG_WAIT_WARNING_INTERVAL_MILLISECONDS;
        
        GuaranteeWait(final GuaranteeService service, final Object monitor, final long timeoutMilliseconds, final ShardingContexts shardingContexts,
                      final String state, final IntSupplier registeredCountSupplier) {
            this.service = service;
            this.monitor = monitor;
            this.timeoutMilliseconds = timeoutMilliseconds;
            this.shardingContexts = shardingContexts;
            this.state = state;
            this.registeredCountSupplier = registeredCountSupplier;
            beginMilliseconds = timeService.getCurrentMillis();
        }
        
        // Run the registration, and read it back if the write is in doubt. It is not read back otherwise, as the last instance may have cleared it already.
        // If the last instance has cleared it before it is read back, it is found among the registrations which the last instance recorded.
        boolean register(final Supplier<String> registration, final BooleanSupplier registered, final Predicate<String> cleared) {
            OptionalLong connectionVersion = findConnectionVersion();
            String registrationId = registration.get();
            // ZooKeeper ignores a failed write only if the connection is lost. etcd and Nacos can ignore one without a connection state change,
            // but they have no guarantee root node, so their registrations are always read back.
            if (!Thread.currentThread().isInterrupted() && isMet(() -> service.isGuaranteeRootNodeExisted() && isConnectionUnchanged(connectionVersion))) {
                return true;
            }
            return waitUntil(() -> registered.getAsBoolean() || cleared.test(registrationId), REGISTRATION_CHECK_INTERVAL_MILLISECONDS);
        }
        
        boolean waitUntilCleared(final BooleanSupplier registered) {
            return waitUntil(() -> isCleared(registered), MAX_WAIT_SLICE_MILLISECONDS);
        }
        
        // A failed read reports a node as missing too, so a missing node only counts if the connection stayed available and the job can still be read.
        // The node is read again in case its first read failed just before the registry center became readable.
        private boolean isCleared(final BooleanSupplier registered) {
            OptionalLong connectionVersion = findConnectionVersion();
            return !registered.getAsBoolean() && service.isJobRootNodeExisted() && !registered.getAsBoolean() && isConnectionUnchanged(connectionVersion);
        }
        
        private OptionalLong findConnectionVersion() {
            return JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(shardingContexts.getJobName());
        }
        
        private boolean isConnectionUnchanged(final OptionalLong connectionVersion) {
            return connectionVersion.isPresent() && connectionVersion.equals(findConnectionVersion());
        }
        
        private boolean waitUntil(final BooleanSupplier condition, final long maxWaitSliceMilliseconds) {
            // Check the condition while holding the monitor so that a notification sent after the check is not lost, and wait in slices in case a notification never arrives.
            synchronized (monitor) {
                while (!Thread.currentThread().isInterrupted()) {
                    if (isMet(condition)) {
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
        
        // The registry center throws if it cannot be read, for example after its session expired, which does not tell that the condition is met.
        private boolean isMet(final BooleanSupplier condition) {
            try {
                return condition.getAsBoolean();
            } catch (final RegException ex) {
                log.debug("Elastic job: failed to read the registry center for job '{}', keep waiting.", shardingContexts.getJobName(), ex);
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
                    shardingContexts.getJobName(), elapsedMilliseconds, getType(), state, findRegisteredCount(), shardingContexts.getShardingTotalCount(), state, timeoutMilliseconds);
            nextWarningMilliseconds = (elapsedMilliseconds / LONG_WAIT_WARNING_INTERVAL_MILLISECONDS + 1L) * LONG_WAIT_WARNING_INTERVAL_MILLISECONDS;
        }
        
        private String findRegisteredCount() {
            try {
                return String.valueOf(registeredCountSupplier.getAsInt());
            } catch (final RegException ex) {
                return "unknown";
            }
        }
    }
}
