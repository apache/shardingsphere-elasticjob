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

package org.apache.shardingsphere.elasticjob.kernel.executor.facade;

import com.google.common.base.Strings;
import com.google.common.base.Throwables;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionEnvironmentException;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.BlockUtils;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.context.TaskContext;
import org.apache.shardingsphere.elasticjob.kernel.internal.context.TaskContext.MetaInfo;
import org.apache.shardingsphere.elasticjob.kernel.internal.dependency.DependencyService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerStatus;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ItemFence;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionContextService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.FireTimeTolerance;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.event.JobTracingEventBus;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutorEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobFailoverEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobMisfireEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobShardingEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStateEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;

import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;

/**
 * Abstract Job facade.
 */
@Slf4j
abstract class AbstractJobFacade implements JobFacade {
    
    private static final int WAITS_OF_REMOVED_JOB = 30;
    
    private final ConfigurationService configService;
    
    private final ShardingService shardingService;
    
    private final ExecutionContextService executionContextService;
    
    private final ExecutionService executionService;
    
    private final FailoverService failoverService;
    
    private final JobNodeStorage jobNodeStorage;
    
    private final DependencyService dependencyService;
    
    private final String jobName;
    
    private final Collection<ElasticJobListener> elasticJobListeners;
    
    // The listeners whose beforeJobExecuted has returned on the thread of an execution and whose afterJobExecuted is still to be called.
    private final ThreadLocal<Collection<ElasticJobListener>> listenersToCallAfter = new ThreadLocal<>();
    
    private final JobTracingEventBus jobTracingEventBus;
    
    AbstractJobFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners,
                      final TracingConfiguration<?> tracingConfig) {
        this(regCenter, jobName, elasticJobListeners, null == tracingConfig ? Collections.emptyList() : Collections.singletonList(tracingConfig));
    }
    
    AbstractJobFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners,
                      final Collection<TracingConfiguration<?>> tracingConfigs) {
        configService = new ConfigurationService(regCenter, jobName);
        shardingService = new ShardingService(regCenter, jobName);
        executionContextService = new ExecutionContextService(regCenter, jobName);
        executionService = new ExecutionService(regCenter, jobName);
        failoverService = new FailoverService(regCenter, jobName);
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        dependencyService = new DependencyService(regCenter, jobName);
        this.jobName = jobName;
        this.elasticJobListeners = elasticJobListeners.stream().sorted(Comparator.comparingInt(ElasticJobListener::order)).collect(Collectors.toList());
        this.jobTracingEventBus = new JobTracingEventBus(tracingConfigs);
    }
    
    /**
     * Load job configuration.
     *
     * @param fromCache load from cache or not
     * @return job configuration
     */
    @Override
    public JobConfiguration loadJobConfiguration(final boolean fromCache) {
        return configService.load(fromCache);
    }
    
    /**
     * Check job execution environment.
     *
     * @throws org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionEnvironmentException job execution environment exception
     */
    @Override
    public void checkJobExecutionEnvironment() throws JobExecutionEnvironmentException {
        configService.checkMaxTimeDiffSecondsTolerable();
    }
    
    /**
     * Failover If necessary.
     */
    @Override
    public void failoverIfNecessary() {
        if (configService.load(true).isFailover()) {
            failoverService.failoverIfNecessary();
        }
    }
    
    @Override
    public void failoverIfNoneClaimed() {
        if (!configService.load(true).isFailover()) {
            return;
        }
        if (JobRegistry.getInstance().isJobRunning(jobName)) {
            failoverService.offerFailoverItems();
        } else {
            runUnlessShutDownWhileUnavailable(failoverService::failoverIfNoneClaimed);
        }
    }
    
    @Override
    public boolean removeLeftRunningNode(final int item, final String jobInstanceId) {
        if (!executionService.isRunningOwnedBy(item, jobInstanceId)) {
            return false;
        }
        executionService.releaseRunningNodeIfOwned(item, jobInstanceId);
        return true;
    }
    
    /**
     * Register job begin.
     *
     * @param shardingContexts sharding contexts
     */
    @Override
    public void registerJobBegin(final ShardingContexts shardingContexts) {
        executionService.registerJobBegin(shardingContexts);
    }
    
    /**
     * Register job completed.
     *
     * @param shardingContexts sharding contexts
     * @param jobInstanceId job instance which ran the sharding items, or null if it was not registered when they began
     */
    @Override
    public void registerJobCompleted(final ShardingContexts shardingContexts, final String jobInstanceId) {
        writeAgainAfterInterruption(() -> runThenCompleteFailover(shardingContexts, jobInstanceId, () -> executionService.registerJobCompleted(shardingContexts, jobInstanceId)));
    }
    
    /**
     * Register sharding items completed, while the job is still running on other sharding items.
     *
     * @param shardingContexts sharding contexts of the sharding items which have completed
     * @param jobInstanceId job instance which ran the sharding items, or null if it was not registered when they began
     */
    @Override
    public void registerShardingItemsCompleted(final ShardingContexts shardingContexts, final String jobInstanceId) {
        writeAgainAfterInterruption(
                () -> runThenCompleteFailover(shardingContexts, jobInstanceId, () -> executionService.registerShardingItemsCompleted(shardingContexts, jobInstanceId)));
    }
    
    /**
     * Register the running node of a sharding item, as the sharding item starts.
     *
     * @param item sharding item
     * @param jobInstanceId job instance which starts the sharding item
     * @return whether the running node is registered
     */
    @Override
    public boolean registerRunningNode(final int item, final String jobInstanceId) {
        return executionService.registerRunningNode(item, jobInstanceId);
    }
    
    @Override
    public boolean isItemAssignedTo(final int item, final String jobInstanceId) {
        JobInstance localJobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        String serverIp = null == localJobInstance ? null : localJobInstance.getServerIp();
        return isHeldBy(item, shardingService.getItemFence(item), jobInstanceId, serverIp);
    }
    
    // The fence names the job instance which has the sharding item, unless a version without fences has assigned the item since it was written. The token is read again then,
    // as a sharding may have replaced the fence while the other nodes were read.
    private boolean isHeldBy(final int item, final ItemFence fence, final String jobInstanceId, final String serverIp) {
        return jobInstanceId.equals(fence.getJobInstanceId())
                || shardingService.isAssignedWithoutFence(item, jobInstanceId, serverIp) && fence.getFencingToken() == shardingService.getItemFence(item).getFencingToken();
    }
    
    /**
     * Get the fencing tokens of sharding items, which the executions of the sharding items carry from now on.
     *
     * <p>
     * The token of a sharding item is the one of its latest assignment, which is read from the fence of the sharding item.
     * </p>
     *
     * @param shardingItems sharding items
     * @return fencing tokens of the sharding items, by sharding item
     */
    @Override
    public Map<Integer, Long> getFencingTokens(final Collection<Integer> shardingItems) {
        Map<Integer, Long> result = new LinkedHashMap<>(shardingItems.size(), 1);
        for (int each : shardingItems) {
            result.put(each, shardingService.getItemFence(each).getFencingToken());
        }
        return result;
    }
    
    // The items have run, so their failover is completed even if the registry center fails the removal of their running nodes. A failure of the completion
    // does not hide the failure of the removal, which is the one reported.
    private void runThenCompleteFailover(final ShardingContexts shardingContexts, final String jobInstanceId, final Runnable runningNodesRemoval) {
        try {
            runningNodesRemoval.run();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException | Error ex) {
            // CHECKSTYLE:ON
            completeFailoverAfterFailure(shardingContexts, jobInstanceId, ex);
            throw ex;
        }
        completeFailover(shardingContexts, jobInstanceId);
    }
    
    private void completeFailoverAfterFailure(final ShardingContexts shardingContexts, final String jobInstanceId, final Throwable failure) {
        try {
            completeFailover(shardingContexts, jobInstanceId);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException | Error ex) {
            // CHECKSTYLE:ON
            failure.addSuppressed(ex);
        }
    }
    
    private void completeFailover(final ShardingContexts shardingContexts, final String jobInstanceId) {
        if (configService.load(true).isFailover()) {
            failoverService.updateFailoverComplete(shardingContexts.getShardingItemParameters().keySet(), jobInstanceId);
        }
    }
    
    /**
     * Release the running node of a sharding item, if it still belongs to the job instance.
     *
     * @param item sharding item
     * @param jobInstanceId job instance which had the sharding item running
     */
    @Override
    public void releaseRunningNodeIfOwned(final int item, final String jobInstanceId) {
        writeAgainAfterInterruption(() -> executionService.releaseRunningNodeIfOwned(item, jobInstanceId));
    }
    
    /**
     * Complete the failover of a sharding item, if its failover nodes still belong to the job instance.
     *
     * @param item sharding item
     * @param jobInstanceId job instance which had the sharding item running
     */
    @Override
    public void updateFailoverCompleteIfOwned(final int item, final String jobInstanceId) {
        writeAgainAfterInterruption(() -> failoverService.updateFailoverCompleteIfOwned(item, jobInstanceId));
    }
    
    @Override
    public void rearmFailoverItemIfOwned(final int item, final String jobInstanceId) {
        // The hand back waits for the leader latch, which cannot be acquired while the connection is lost. When the job shuts down meanwhile, the sharding item is left
        // to the instances which see this one leave.
        if (!awaitRegistryCenterAvailable()
                || !runUnlessShutDownWhileUnavailable(() -> writeAgainAfterInterruption(() -> failoverService.rearmFailoverItemIfOwned(item, jobInstanceId)))) {
            log.warn("The failover of sharding item {} of job '{}' is not handed back, as the job is shutting down or has been interrupted while waiting for the registry center.", item, jobName);
        }
    }
    
    // A graceful shutdown waits for the running execution, and the leader latch is waited for without a limit, also while the connection is lost. So such a wait is made
    // on a thread of its own, which is interrupted, and not waited for any longer, once the job is shutting down while the registry center is unavailable, or once the
    // current thread is interrupted. A shutdown which has removed the job from the job registry has removed the state of its connection too, so whether the registry
    // center is available cannot be told any more, and the wait is then bounded. Returns whether the action has run to its end.
    private boolean runUnlessShutDownWhileUnavailable(final Runnable action) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(action, "elasticjob-leader-latch-" + jobName);
        thread.setDaemon(true);
        thread.setUncaughtExceptionHandler((ignored, cause) -> failure.set(cause));
        thread.start();
        int remainingWaitsOfRemovedJob = WAITS_OF_REMOVED_JOB;
        while (0 < remainingWaitsOfRemovedJob && !Thread.currentThread().isInterrupted() && (!isShutdownStarted() || isRegistryCenterAvailable())) {
            if (JobRegistry.getInstance().isShutdown(jobName)) {
                remainingWaitsOfRemovedJob--;
            }
            try {
                thread.join(100L);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            if (!thread.isAlive()) {
                Optional.ofNullable(failure.get()).ifPresent(Throwables::throwIfUnchecked);
                return true;
            }
        }
        thread.interrupt();
        return false;
    }
    
    // A registry center ignores a write which fails while the connection to it is lost. So writes which release what this job instance holds, such as its running
    // nodes, are made again once the connection is re-established, if it has been interrupted meanwhile. They change nothing which another instance holds.
    private void writeAgainAfterInterruption(final Runnable writes) {
        OptionalLong connectionVersion = JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName);
        writes.run();
        boolean interrupted = !connectionVersion.isPresent() || !connectionVersion.equals(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName));
        if (interrupted && awaitRegistryCenterAvailable()) {
            writes.run();
        }
    }
    
    // A graceful shutdown, such as the one when the JVM exits, waits for the running execution, so a shutdown ends the wait.
    private boolean awaitRegistryCenterAvailable() {
        while (!Thread.currentThread().isInterrupted() && !isShutdownStarted() && !isRegistryCenterAvailable()) {
            BlockUtils.waitingShortTime();
        }
        return isRegistryCenterAvailable();
    }
    
    private boolean isRegistryCenterAvailable() {
        return JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent();
    }
    
    /**
     * Get sharding contexts of the sharding items which are ready to run.
     *
     * <p>
     * A job which does not depend on other jobs runs all of its sharding items, so its sharding contexts are returned as they are.
     * </p>
     *
     * @return sharding contexts of the sharding items which are ready to run
     */
    @Override
    public final ShardingContexts getShardingContexts() {
        if (configService.load(true).isDependent()) {
            releaseFailoverItemsNotReady();
        }
        return retainReadyShardingContexts(createShardingContexts());
    }
    
    @Override
    public final ShardingContexts getShardingContexts(final long scheduledFireTime) {
        return getShardingContexts(scheduledFireTime, FireTimeTolerance.UNRESOLVED);
    }
    
    @Override
    public final ShardingContexts getShardingContexts(final long scheduledFireTime, final long sameFireTimeToleranceMilliseconds) {
        if (configService.load(true).isDependent()) {
            releaseFailoverItemsNotReady();
        }
        if (FireTimeTolerance.UNRESOLVED == sameFireTimeToleranceMilliseconds) {
            return retainReadyShardingContexts(createShardingContexts(scheduledFireTime));
        }
        return retainReadyShardingContexts(createShardingContexts(scheduledFireTime, sameFireTimeToleranceMilliseconds));
    }
    
    // A failover item which is not ready has completed its round before its instance crashed, so its failover is complete. Releasing it here keeps it from
    // taking the job over the other sharding items, which are then created as usual. The failover nodes are removed only if they still belong to this job
    // instance, as they are when a sharding item completes.
    private void releaseFailoverItemsNotReady() {
        if (!configService.load(true).isFailover()) {
            return;
        }
        List<Integer> failoverItems = failoverService.getLocalFailoverItems();
        if (failoverItems.isEmpty()) {
            return;
        }
        Collection<Integer> readyItems = dependencyService.retainReadyShardingItems(failoverItems);
        // The failover items are the ones of the local job instance, so their failover nodes belong to it, and they are completed as far as they still do.
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        failoverService.updateFailoverComplete(failoverItems.stream().filter(each -> !readyItems.contains(each)).collect(Collectors.toList()),
                null == jobInstance ? null : jobInstance.getJobInstanceId());
    }
    
    /**
     * Retain the sharding items of the sharding contexts which are ready to run.
     *
     * @param shardingContexts sharding contexts to be checked
     * @return sharding contexts of the sharding items which are ready to run, the sharding contexts as they are if the job does not depend on other jobs
     */
    @Override
    public ShardingContexts retainReadyShardingContexts(final ShardingContexts shardingContexts) {
        if (!configService.load(true).isDependent()) {
            return shardingContexts;
        }
        Map<Integer, String> shardingItemParameters = shardingContexts.getShardingItemParameters();
        Map<Integer, String> readyItemParameters = new LinkedHashMap<>(shardingItemParameters.size(), 1);
        Map<Integer, Long> readyFencingTokens = new LinkedHashMap<>(shardingItemParameters.size(), 1);
        for (int each : dependencyService.retainReadyShardingItems(shardingItemParameters.keySet())) {
            readyItemParameters.put(each, shardingItemParameters.get(each));
            readyFencingTokens.put(each, shardingContexts.getFencingToken(each));
        }
        ShardingContexts result = new ShardingContexts(shardingContexts.getTaskId(), shardingContexts.getJobName(), shardingContexts.getShardingTotalCount(),
                shardingContexts.getJobParameter(), readyItemParameters, shardingContexts.getJobEventSamplingCount());
        // The sharding items which are left carry the fencing tokens they had.
        result.setFencingTokens(readyFencingTokens);
        return result;
    }
    
    @Override
    public void registerShardingItemSucceeded(final int item) {
        dependencyService.registerItemSucceeded(item);
    }
    
    protected abstract ShardingContexts createShardingContexts();
    
    /**
     * Create sharding contexts for the scheduled fire time.
     *
     * @param scheduledFireTime scheduled fire time in milliseconds
     * @return sharding contexts
     */
    protected ShardingContexts createShardingContexts(final long scheduledFireTime) {
        return createShardingContexts();
    }
    
    /**
     * Create sharding contexts for the scheduled fire time, with the tolerance which the trigger of the run gives.
     *
     * @param scheduledFireTime scheduled fire time in milliseconds
     * @param sameFireTimeToleranceMilliseconds tolerance of the fire times of the job instances in milliseconds
     * @return sharding contexts
     */
    protected ShardingContexts createShardingContexts(final long scheduledFireTime, final long sameFireTimeToleranceMilliseconds) {
        return createShardingContexts(scheduledFireTime);
    }
    
    /**
     * Set task misfire flag.
     *
     * @param shardingItems sharding items to be set misfire flag
     * @return whether satisfy misfire condition
     */
    @Override
    public boolean misfireIfRunning(final Collection<Integer> shardingItems) {
        return executionService.misfireIfHasRunningItems(shardingItems);
    }
    
    /**
     * Set misfire flag, whether or not the running nodes of the sharding items are written.
     *
     * @param shardingItems sharding items to be set misfire flag
     */
    @Override
    public void setMisfire(final Collection<Integer> shardingItems) {
        executionService.setMisfire(shardingItems);
    }
    
    /**
     * Clear misfire flag.
     *
     * @param shardingItems sharding items to be cleared misfire flag
     */
    @Override
    public void clearMisfire(final Collection<Integer> shardingItems) {
        executionService.clearMisfire(shardingItems);
    }
    
    /**
     * Judge job whether to need to execute misfire tasks.
     *
     * @param shardingItems sharding items
     * @return need to execute misfire tasks or not
     */
    @Override
    public boolean isExecuteMisfired(final Collection<Integer> shardingItems) {
        JobConfiguration jobConfig = configService.load(true);
        // The rounds a dependent job is ready for run only when it is triggered, so its misfired trigger runs even when misfire is disabled.
        return (jobConfig.isMisfire() || jobConfig.isDependent()) && !isNeedSharding() && !executionService.getMisfiredJobItems(shardingItems).isEmpty();
    }
    
    /**
     * Judge job whether to need resharding.
     *
     * @return need resharding or not
     */
    @Override
    public boolean isNeedSharding() {
        return shardingService.isNeedSharding();
    }
    
    /**
     * Call before job executed.
     *
     * <p>Every listener is called even if one fails, and then the first failure is thrown with the later ones suppressed.</p>
     *
     * @param shardingContexts sharding contexts
     */
    @Override
    public void beforeJobExecuted(final ShardingContexts shardingContexts) {
        Collection<ElasticJobListener> called = new ArrayList<>(elasticJobListeners.size());
        listenersToCallAfter.set(called);
        callJobListeners(elasticJobListeners, each -> {
            each.beforeJobExecuted(shardingContexts);
            called.add(each);
        });
    }
    
    /**
     * Call after job executed.
     *
     * <p>Every listener is called even if one fails, and then the first failure is thrown with the later ones suppressed.</p>
     *
     * @param shardingContexts sharding contexts
     */
    @Override
    public void afterJobExecuted(final ShardingContexts shardingContexts) {
        listenersToCallAfter.remove();
        callJobListeners(elasticJobListeners, each -> each.afterJobExecuted(shardingContexts));
    }
    
    @Override
    public void completeJobListeners(final ShardingContexts shardingContexts) {
        Collection<ElasticJobListener> called = listenersToCallAfter.get();
        if (null != called) {
            listenersToCallAfter.remove();
            callJobListeners(called, each -> each.afterJobExecuted(shardingContexts));
        }
    }
    
    // A failing listener does not keep the others from being called. The first failure is thrown as it is, also if it is a checked exception which a listener does not declare.
    @SneakyThrows
    private void callJobListeners(final Collection<ElasticJobListener> listeners, final Consumer<ElasticJobListener> action) {
        Throwable firstFailure = null;
        for (ElasticJobListener each : listeners) {
            try {
                action.accept(each);
                // CHECKSTYLE:OFF
            } catch (final Throwable ex) {
                // CHECKSTYLE:ON
                if (null == firstFailure) {
                    firstFailure = ex;
                } else if (firstFailure != ex) {
                    firstFailure.addSuppressed(ex);
                }
            }
        }
        if (null != firstFailure) {
            throw firstFailure;
        }
    }
    
    /**
     * Get the version of the registry center connection of the job.
     *
     * @return version of the available registry center connection, or -1 if the registry center connection is unavailable
     */
    @Override
    public long getRegistryCenterConnectionVersion() {
        OptionalLong result = JobRegistry.getInstance().findAvailableRegistryCenterSessionVersion(jobName);
        return result.isPresent() ? result.getAsLong() : UNAVAILABLE_CONNECTION_VERSION;
    }
    
    /**
     * Judge whether an execution of a sharding item is fenced, so that the sharding item must not run.
     *
     * <p>
     * The sharding item is fenced if the registry center connection has changed since the execution began, if its latest assignment, by sharding, by failover
     * or by the rotation of a job with a single sharding item and the {@code SINGLE_SHARDING_BALANCE} sharding strategy, is not to the local job instance, or
     * if it has been assigned again since the execution's fencing token was read.
     * </p>
     *
     * @param connectionVersion version of the registry center connection when the execution began
     * @param shardingItem sharding item
     * @param fencingToken fencing token which the execution carries
     * @return whether the execution of the sharding item is fenced
     */
    @Override
    public boolean isExecutionFenced(final long connectionVersion, final int shardingItem, final long fencingToken) {
        if (UNAVAILABLE_CONNECTION_VERSION == connectionVersion) {
            return true;
        }
        // A sharding item whose turn comes while the connection is interrupted waits for it, as nothing can take the item over before the session is lost.
        awaitRegistryCenterReconnection(connectionVersion);
        // A shutdown or an interruption ends the wait early. The job may not be restored then, and the restoration would remove the running node of the sharding item.
        if (connectionVersion != getRegistryCenterConnectionVersion() || isAwaitingRegistryCenterReconnection(connectionVersion)) {
            return true;
        }
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        if (null == jobInstance) {
            return true;
        }
        // The owner and the token are read in one step, so they belong to the same assignment.
        ItemFence fence = shardingService.getItemFence(shardingItem);
        boolean fenced = fence.getFencingToken() > fencingToken || !isHeldBy(shardingItem, fence, jobInstance.getJobInstanceId(), jobInstance.getServerIp());
        // The connection may change while the fence is read, so the version is checked again after it, and a change in between fences the execution as well.
        return fenced || connectionVersion != getRegistryCenterConnectionVersion();
    }
    
    @Override
    public boolean awaitRegistryCenterReconnection(final long connectionVersion) {
        boolean result = false;
        while (!Thread.currentThread().isInterrupted() && isAwaitingRegistryCenterReconnection(connectionVersion) && !isShutdownStarted()) {
            result = true;
            BlockUtils.waitingShortTime();
        }
        return result;
    }
    
    @Override
    public boolean isAwaitingRegistryCenterReconnection(final long connectionVersion) {
        return JobRegistry.getInstance().isAwaitingRegistryCenterReconnection(jobName, connectionVersion);
    }
    
    // A graceful shutdown, such as the one when the JVM exits, waits for the running execution, so the execution must not wait for a reconnection which may never come.
    private boolean isShutdownStarted() {
        JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
        return null != jobScheduleController && jobScheduleController.isShutdownStarted();
    }
    
    /**
     * Get job tracing event bus.
     *
     * @return job tracing event bus
     */
    protected final JobTracingEventBus getJobTracingEventBus() {
        return jobTracingEventBus;
    }
    
    @Override
    public void closeTracing() {
        jobTracingEventBus.close();
    }
    
    @Override
    public void postJobExecutionEvent(final JobExecutionEvent jobExecutionEvent) {
        jobTracingEventBus.post(jobExecutionEvent);
    }
    
    @Override
    public void postJobExecutorEvent(final JobExecutorEvent jobExecutorEvent) {
        jobTracingEventBus.post(jobExecutorEvent);
    }
    
    @Override
    public void postJobMisfireEvent(final JobMisfireEvent jobMisfireEvent) {
        postQuietly(jobMisfireEvent);
    }
    
    @Override
    public void postJobFailoverEvent(final JobFailoverEvent jobFailoverEvent) {
        postQuietly(jobFailoverEvent);
    }
    
    @Override
    public void postJobShardingEvent(final JobShardingEvent jobShardingEvent) {
        postQuietly(jobShardingEvent);
    }
    
    /**
     * Post job state event.
     * 
     * <p>
     * The registry center is only read if a tracing listener receives the event, and a failure of reading it is ignored, as metrics must not fail the job.
     * </p>
     */
    @Override
    public void postJobStateEvent() {
        if (!jobTracingEventBus.isRuntimeEventsEnabled()) {
            return;
        }
        try {
            JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
            int onlineInstanceCount = jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT).size();
            boolean paused = null != jobInstance
                    && ServerStatus.DISABLED.name().equals(jobNodeStorage.getJobNodeData(new ServerNode(jobName).getServerNode(jobInstance.getServerIp())));
            jobTracingEventBus.post(new JobStateEvent(jobName, onlineInstanceCount, paused));
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            log.debug("Elastic job: read the state of job '{}' for tracing failure, ignore it.", jobName, ex);
        }
    }
    
    /**
     * Judge whether resharding is needed for the sharding event, without failing the job.
     *
     * @param shardingService sharding service
     * @return whether resharding is needed
     */
    protected final boolean isNeedShardingForTracing(final ShardingService shardingService) {
        if (!jobTracingEventBus.isRuntimeEventsEnabled()) {
            return false;
        }
        try {
            return shardingService.isNeedSharding();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            log.debug("Elastic job: read the sharding flag of job '{}' for tracing failure, ignore it.", jobName, ex);
            return false;
        }
    }
    
    /**
     * Post the sharding event of the sharding contexts which are built for an execution.
     *
     * @param shardingContexts sharding contexts
     * @param resharded whether the job has been resharded for the sharding contexts
     */
    protected final void postShardingEvent(final ShardingContexts shardingContexts, final boolean resharded) {
        postQuietly(new JobShardingEvent(jobName, shardingContexts.getShardingItemParameters().size(), resharded));
    }
    
    private void postQuietly(final JobEvent jobEvent) {
        try {
            jobTracingEventBus.post(jobEvent);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            log.debug("Elastic job: post tracing event of job '{}' failure, ignore it.", jobName, ex);
        }
    }
    
    /**
     * Post job status trace event.
     *
     * @param taskId task Id
     * @param state job state
     * @param message job message
     */
    @Override
    public void postJobStatusTraceEvent(final String taskId, final State state, final String message) {
        TaskContext taskContext = TaskContext.from(taskId);
        jobTracingEventBus.post(new JobStatusTraceEvent(taskContext.getMetaInfo().getJobName(), taskContext.getId(),
                taskContext.getSlaveId(), taskContext.getType(), MetaInfo.formatShardingItems(taskContext.getMetaInfo().getShardingItems()), state, message));
        if (!Strings.isNullOrEmpty(message)) {
            log.trace(message);
        }
    }
    
    /**
     * Get job runtime service.
     *
     * @return job runtime service
     */
    @Override
    public JobRuntimeService getJobRuntimeService() {
        return new JobJobRuntimeServiceImpl(this);
    }
}
