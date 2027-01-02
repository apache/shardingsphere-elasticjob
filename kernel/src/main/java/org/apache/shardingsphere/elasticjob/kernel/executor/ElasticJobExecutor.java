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

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.base.Throwables;
import com.google.common.collect.Lists;
import com.google.common.util.concurrent.Uninterruptibles;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.JobErrorHandlerReloader;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.spi.executor.item.JobItemExecutor;
import org.apache.shardingsphere.elasticjob.kernel.executor.item.JobItemExecutorFactory;
import org.apache.shardingsphere.elasticjob.spi.executor.item.type.TypedJobItemExecutor;
import org.apache.shardingsphere.elasticjob.kernel.executor.threadpool.ExecutorServiceReloader;
import org.apache.shardingsphere.elasticjob.kernel.infra.env.IpUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.ExceptionUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionEnvironmentException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionTimeoutException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.context.TaskContext;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutorEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobFailoverEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobMisfireEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent.ExecutionSource;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * ElasticJob executor.
 */
@Slf4j
public final class ElasticJobExecutor {
    
    // The executions of the sharding items whose threads still run them after a timeout or a shutdown, by job name. A scheduler of the same job which is created again
    // in this JVM gets a new executor, so the executions are kept by job name, and the new executor does not run these sharding items again while their threads run them.
    private static final Map<String, Set<ShardingItemExecution>> KEPT_EXECUTIONS = new ConcurrentHashMap<>();
    
    // The number of executions in progress by job name, guarded by RUNNING_LOCK. The running state of a job is judged from them for all of its executors in this
    // JVM, so that an executor does not reset the running state while an execution of the same job runs on another executor.
    private static final Object RUNNING_LOCK = new Object();
    
    private static final Map<String, Integer> EXECUTIONS_IN_PROGRESS = new HashMap<>();
    
    // The executors which have an execution in progress or are processing sharding items, by job name. A scheduler which another one of the same job has replaced is
    // shut down while its execution may still go on, so what concerns the running sharding items of the job concerns the ones of its executor too.
    private static final Map<String, Set<ElasticJobExecutor>> ACTIVE_EXECUTORS = new ConcurrentHashMap<>();
    
    // How many times each job has been shut down or has listed its processing items for a graceful shutdown. A retired executor does not start an execution once the
    // number has changed since it was retired. The executors of a job hold its counter, so it is kept as long as one of them is.
    private static final LoadingCache<String, AtomicLong> JOB_STOPS = CacheBuilder.newBuilder().weakValues().build(CacheLoader.from(key -> new AtomicLong()));
    
    // The sharding items which executors in this JVM have written running nodes for, by job name, so that only their nodes are looked at to find the ones which are
    // left behind.
    private static final Map<String, Set<Integer>> ITEMS_WITH_WRITTEN_RUNNING_NODES = new ConcurrentHashMap<>();
    
    // Held while the running nodes which are left behind are removed, so that no other execution of the job begins meanwhile and writes a node which is then removed.
    private static final LoadingCache<String, Object> LEFT_RUNNING_NODE_LOCKS = CacheBuilder.newBuilder().weakValues().build(CacheLoader.from(key -> new Object()));
    
    private final ElasticJob elasticJob;
    
    private final JobFacade jobFacade;
    
    @SuppressWarnings("rawtypes")
    private final JobItemExecutor jobItemExecutor;
    
    private final ExecutorServiceReloader executorServiceReloader;
    
    private final JobErrorHandlerReloader jobErrorHandlerReloader;
    
    private final Map<Thread, ShardingItemExecution> itemProcessingThreads = new ConcurrentHashMap<>();
    
    private volatile boolean shutDownByOwnExecution;
    
    // The threads which are releasing what their executions hold, which a loss of the registry center connection does not interrupt. Added to under startLock.
    private final Set<Thread> releasingThreads = ConcurrentHashMap.newKeySet();
    
    // The number of interruptions which the registry center connection loss has made, so that an interruption from it is told apart from one from a shutdown.
    private final AtomicLong connectionLossInterruptions = new AtomicLong();
    
    private final String executorJobName;
    
    private final AtomicInteger rejectedTaskCount = new AtomicInteger();
    
    private volatile Thread shuttingDownThread;
    
    // The number of executions in progress on this executor, guarded by RUNNING_LOCK.
    private int ownExecutions;
    
    // The threads which run the executions in progress on this executor.
    private final Set<Thread> executionThreads = ConcurrentHashMap.newKeySet();
    
    // Makes a change of the state below atomic with closing or creating the thread pool and the error handler. It is taken before RUNNING_LOCK.
    private final Object resourceLock = new Object();
    
    // Set once the scheduler of this executor has been replaced, so the executor is closed once it is idle. Guarded by resourceLock.
    private volatile boolean retired;
    
    // Whether the thread pool and the error handler are closed, guarded by resourceLock. An idle retired executor which is closed opens them again for an execution.
    private boolean closed;
    
    // Set once the executor is shut down, so that it never opens its resources again. Guarded by resourceLock.
    private boolean terminated;
    
    // The number of JOB_STOPS when the executor was retired, guarded by resourceLock.
    private long jobStopsWhenRetired;
    
    private final AtomicLong jobStops;
    
    private final Object leftRunningNodeLock;
    
    private volatile Object registryCenter;
    
    private volatile Runnable retiredIdleHandler = () -> {
    };
    
    // Starting a sharding item and taking the shutdown into account are atomic, so that the graceful shutdown node lists every item which starts.
    private final Object startLock = new Object();
    
    // Set once the processing items are snapshotted for a graceful shutdown, under startLock. No item starts afterwards, so the snapshot is complete.
    private volatile boolean processingItemsSnapshotTaken;
    
    public ElasticJobExecutor(final ElasticJob elasticJob, final JobConfiguration jobConfig, final JobFacade jobFacade) {
        this(elasticJob, jobFacade, JobItemExecutorFactory.getExecutor(elasticJob.getClass()));
    }
    
    public ElasticJobExecutor(final String type, final JobConfiguration jobConfig, final JobFacade jobFacade) {
        this(null, jobFacade, TypedSPILoader.getService(TypedJobItemExecutor.class, type));
    }
    
    private ElasticJobExecutor(final ElasticJob elasticJob, final JobFacade jobFacade, final JobItemExecutor jobItemExecutor) {
        this.elasticJob = elasticJob;
        this.jobFacade = jobFacade;
        this.jobItemExecutor = jobItemExecutor;
        JobConfiguration loadedJobConfig = jobFacade.loadJobConfiguration(true);
        executorJobName = loadedJobConfig.getJobName();
        jobStops = JOB_STOPS.getUnchecked(executorJobName);
        leftRunningNodeLock = LEFT_RUNNING_NODE_LOCKS.getUnchecked(executorJobName);
        executorServiceReloader = new ExecutorServiceReloader(loadedJobConfig);
        try {
            jobErrorHandlerReloader = new JobErrorHandlerReloader(loadedJobConfig);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException | Error ex) {
            // CHECKSTYLE:ON
            executorServiceReloader.close();
            throw ex;
        }
    }
    
    /**
     * Judge whether a traced execution of any job in this JVM is in progress and can still post events, see {@link #hasTracedExecutions(String)}.
     *
     * @return whether there is such an execution
     */
    public static boolean hasTracedExecutions() {
        return ACTIVE_EXECUTORS.keySet().stream().anyMatch(ElasticJobExecutor::hasTracedExecutions);
    }
    
    /**
     * Judge whether a traced execution of the job, of any scheduler of it in this JVM, is in progress and can still post events before the caller goes on.
     * A sharding item whose result has been reported, an execution which waits for the current thread or is exiting the JVM, and, while the JVM is shutting down, an execution which
     * has shut down its own job do not count.
     *
     * @param jobName job name
     * @return whether there is such an execution
     */
    public static boolean hasTracedExecutions(final String jobName) {
        return ACTIVE_EXECUTORS.getOrDefault(jobName, Collections.emptySet()).stream().anyMatch(each -> each.jobFacade.isTracingEnabled() && each.hasUnreportedThreads() && !each.isWaitingForCaller());
    }
    
    private boolean hasUnreportedThreads() {
        return !executionThreads.isEmpty() || itemProcessingThreads.values().stream().anyMatch(each -> !each.isReported());
    }
    
    // An execution which has shut down its own job, and then calls System.exit or waits for a thread which does, does not end while the JVM is shutting down.
    private boolean isWaitingForCaller() {
        return Stream.concat(executionThreads.stream(), itemProcessingThreads.keySet().stream()).anyMatch(each -> each == Thread.currentThread() || isExitingJvm(each))
                || shutDownByOwnExecution && isJvmShuttingDown();
    }
    
    // A thread which calls System.exit does not return until the shutdown hooks have ended, and one of them can be the one which waits.
    private static boolean isExitingJvm(final Thread thread) {
        return Arrays.stream(thread.getStackTrace()).anyMatch(each -> "java.lang.Shutdown".equals(each.getClassName()));
    }
    
    // No shutdown hook can be added any more once the JVM is shutting down.
    private static boolean isJvmShuttingDown() {
        try {
            Thread probe = new Thread();
            Runtime.getRuntime().addShutdownHook(probe);
            Runtime.getRuntime().removeShutdownHook(probe);
            return false;
        } catch (final IllegalStateException ignored) {
            return true;
        }
    }
    
    /**
     * Execute job.
     */
    public void execute() {
        JobConfiguration jobConfig = jobFacade.loadJobConfiguration(true);
        if (!beginExecution()) {
            return;
        }
        boolean completed = false;
        try {
            prepareResources(jobConfig);
            executeJob(jobConfig);
            completed = true;
        } finally {
            // An execution which has thrown has not checked the failover, and neither has one whose check ran while a kept sharding item was still executing.
            if (endExecution(jobConfig.getJobName()) || !completed) {
                failoverSkippedItems(jobConfig.getJobName());
            }
        }
    }
    
    private void executeJob(final JobConfiguration jobConfig) {
        JobErrorHandler jobErrorHandler = jobErrorHandlerReloader.getJobErrorHandler();
        try {
            jobFacade.checkJobExecutionEnvironment();
        } catch (final JobExecutionEnvironmentException cause) {
            jobErrorHandler.handleException(jobConfig.getJobName(), cause);
        }
        // The version is taken before the sharding contexts are read, so that a change of the connection in between fences the executions.
        final long connectionVersion = jobFacade.getRegistryCenterConnectionVersion();
        // The local job instance is read when the run begins, as it may have left the registry by the time the run is registered as completed.
        JobInstance localJobInstance = JobRegistry.getInstance().getJobInstance(jobConfig.getJobName());
        String localJobInstanceId = null == localJobInstance ? null : localJobInstance.getJobInstanceId();
        // Before the sharding contexts are read, as the sharding waits for the sharding items which seem to be running.
        removeLeftRunningNodes(jobConfig, localJobInstanceId);
        ShardingContexts shardingContexts = jobFacade.getShardingContexts();
        if (jobConfig.isDependent() && shardingContexts.getShardingItemParameters().isEmpty()) {
            // A dependent job without a ready sharding item has nothing to run, so it is not started, and its listeners are not called. Its failover is still
            // checked, as it is for a job which runs nothing.
            jobFacade.failoverIfNecessary();
            return;
        }
        jobFacade.postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_STAGING, String.format("Job '%s' execute begin.", jobConfig.getJobName()));
        Collection<Integer> shardingItems = shardingContexts.getShardingItemParameters().keySet();
        // A sharding item which an earlier execution kept is still executing on its thread, so the trigger is missed on this job instance, and the misfire is set for
        // the kept sharding items. The sharding context leaves out the sharding items with running nodes when monitorExecution is enabled, so they are not taken
        // from it.
        Set<Integer> keptItems = findKeptItems();
        boolean keptItemExecuting = !keptItems.isEmpty();
        if (keptItemExecuting) {
            // The sharding items of the trigger are set misfire too, as a kept sharding item may be sharded away from this instance before the misfired execution.
            Set<Integer> misfiredItems = new HashSet<>(shardingItems);
            misfiredItems.addAll(keptItems);
            jobFacade.setMisfire(misfiredItems);
        }
        if (keptItemExecuting || jobFacade.misfireIfRunning(shardingItems)) {
            jobFacade.postJobMisfireEvent(new JobMisfireEvent(jobConfig.getJobName()));
            jobFacade.postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, String.format(
                    "Previous job '%s' - shardingItems '%s' is still running, misfired job will start after previous job completed.", jobConfig.getJobName(),
                    shardingContexts.getShardingItemParameters().keySet()));
            jobFacade.postJobStateEvent();
            return;
        }
        if (ExecutionType.FAILOVER == TaskContext.from(shardingContexts.getTaskId()).getType() && !shardingContexts.getShardingItemParameters().isEmpty()) {
            jobFacade.postJobFailoverEvent(new JobFailoverEvent(jobConfig.getJobName(), shardingContexts.getShardingItemParameters().size()));
        }
        // A listener which has been called before the job is called after it too, also if the execution is aborted, for example by a job error handler which throws.
        try {
            executeWithListeners(jobConfig, shardingContexts, jobErrorHandler, connectionVersion, localJobInstanceId);
        } finally {
            completeJobListeners(jobConfig.getJobName(), shardingContexts);
        }
    }
    
    // The exception which has aborted the execution is kept, so the one of a listener is only logged.
    private void completeJobListeners(final String jobName, final ShardingContexts shardingContexts) {
        try {
            jobFacade.completeJobListeners(shardingContexts);
            // CHECKSTYLE:OFF
        } catch (final Throwable cause) {
            // CHECKSTYLE:ON
            log.error("Failed to call the listeners of job '{}' after its execution was aborted.", jobName, cause);
        }
    }
    
    private void executeWithListeners(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final JobErrorHandler jobErrorHandler,
                                      final long connectionVersion, final String localJobInstanceId) {
        try {
            jobFacade.beforeJobExecuted(shardingContexts);
            // CHECKSTYLE:OFF
        } catch (final Throwable cause) {
            // CHECKSTYLE:ON
            jobErrorHandler.handleException(jobConfig.getJobName(), cause);
        }
        // Whether a sharding item has completed is recorded as the run goes, so that the run is registered even if one of its executions throws.
        AtomicBoolean runCompleted = new AtomicBoolean();
        Throwable runFailure = null;
        try {
            executeItems(jobConfig, shardingContexts, getExecutionSource(shardingContexts.getTaskId()), connectionVersion, localJobInstanceId, runCompleted);
            // Misfired executions are not started once the job is shut down or the scheduler is replaced, or while a kept sharding item is still executing on its thread, as they are left to
            // the next run of the job, which starts them after the thread has returned.
            ShardingContexts misfiredContexts = shardingContexts;
            while (!isShuttingDown() && !retired && findKeptItems().isEmpty() && jobFacade.isExecuteMisfired(misfiredContexts.getShardingItemParameters().keySet())) {
                // A misfired execution is fenced by the connection of the time it starts, as the connection may have been lost and re-established since the run began.
                // The misfire flag is left while the connection is unavailable.
                long misfireConnectionVersion = jobFacade.getRegistryCenterConnectionVersion();
                if (JobFacade.UNAVAILABLE_CONNECTION_VERSION == misfireConnectionVersion) {
                    break;
                }
                // The wait for a restoration is made before the flag is cleared, so that the flag is left when a shutdown, an interruption or the loss of the session ends
                // the wait, or the job is shut down meanwhile.
                jobFacade.awaitRegistryCenterReconnection(misfireConnectionVersion);
                if (isShuttingDown() || !isConnectionUnchangedSince(misfireConnectionVersion) || jobFacade.isAwaitingRegistryCenterReconnection(misfireConnectionVersion)) {
                    break;
                }
                jobFacade.clearMisfire(misfiredContexts.getShardingItemParameters().keySet());
                // The sharding items of a dependent job are checked again, as another instance may have consumed their rounds meanwhile, so that a round is not
                // completed twice.
                if (jobConfig.isDependent()) {
                    misfiredContexts = jobFacade.retainReadyShardingContexts(misfiredContexts);
                }
                // A misfired execution carries the fencing tokens of the time it starts, as the sharding items may have been assigned again since the trigger.
                misfiredContexts.setFencingTokens(jobFacade.getFencingTokens(misfiredContexts.getShardingItemParameters().keySet()));
                executeItems(jobConfig, misfiredContexts, ExecutionSource.MISFIRE, misfireConnectionVersion, localJobInstanceId, runCompleted);
            }
            // CHECKSTYLE:OFF
        } catch (final RuntimeException | Error cause) {
            // CHECKSTYLE:ON
            runFailure = cause;
            throw cause;
        } finally {
            // The run is registered only after its misfired executions, so that they run on the instance which the run was started on.
            if (runCompleted.get()) {
                registerRunCompleted(localJobInstanceId, runFailure);
            }
        }
        // The failover check does not run while the job is marked as running, so the running state is reset before it, as it is once the run has completed.
        resetJobRunningIfLastExecution(jobConfig.getJobName());
        jobFacade.failoverIfNecessary();
        jobFacade.postJobStateEvent();
        try {
            jobFacade.afterJobExecuted(shardingContexts);
            // CHECKSTYLE:OFF
        } catch (final Throwable cause) {
            // CHECKSTYLE:ON
            jobErrorHandler.handleException(jobConfig.getJobName(), cause);
        }
    }
    
    // While no other execution of the job is in progress in this JVM, and no thread of it still runs a sharding item, a running node which names this job instance is
    // left behind.
    private void removeLeftRunningNodes(final JobConfiguration jobConfig, final String jobInstanceId) {
        Set<Integer> items = ITEMS_WITH_WRITTEN_RUNNING_NODES.get(executorJobName);
        if (null == items || null == jobInstanceId || !jobConfig.isMonitorExecution()) {
            return;
        }
        synchronized (leftRunningNodeLock) {
            synchronized (RUNNING_LOCK) {
                if (1 != EXECUTIONS_IN_PROGRESS.getOrDefault(executorJobName, 0) || isProcessingItems(Collections.emptySet()) || hasKeptExecution(executorJobName)) {
                    return;
                }
            }
            try {
                // An item stays until no node of this job instance is found, as a removal may not take effect.
                items.removeIf(each -> !jobFacade.removeLeftRunningNode(each, jobInstanceId));
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                log.warn("Failed to remove the running nodes which are left behind of job '{}', they are removed before a later execution.", jobConfig.getJobName(), ex);
            }
        }
    }
    
    // The job is running while an execution is in progress, and while a sharding item which an execution kept is still executing. The executions in
    // progress and the running flag are changed under RUNNING_LOCK, so that a sharding item which returns does not reset the flag of an execution which has begun
    // meanwhile.
    // Returns whether the execution has begun. The one of a retired executor does not begin once the job has been shut down, or has listed its processing items.
    private boolean beginExecution() {
        synchronized (leftRunningNodeLock) {
            synchronized (resourceLock) {
                synchronized (RUNNING_LOCK) {
                    if (retired && (terminated || jobStopsWhenRetired != jobStops.get())) {
                        return false;
                    }
                    EXECUTIONS_IN_PROGRESS.merge(executorJobName, 1, Integer::sum);
                    ownExecutions++;
                    executionThreads.add(Thread.currentThread());
                    register();
                }
                return true;
            }
        }
    }
    
    // Called once the execution is counted, so the resources are not closed as idle afterwards. An execution which was fired before the scheduler was replaced may
    // begin after the executor has been closed as idle.
    private void prepareResources(final JobConfiguration jobConfig) {
        synchronized (resourceLock) {
            if (terminated) {
                return;
            }
            if (!closed) {
                executorServiceReloader.reloadIfNecessary(jobConfig);
                jobErrorHandlerReloader.reloadIfNecessary(jobConfig);
                return;
            }
            executorServiceReloader.reopen(jobConfig);
            boolean reopened = false;
            try {
                jobErrorHandlerReloader.reopen(jobConfig);
                reopened = true;
            } finally {
                if (!reopened) {
                    executorServiceReloader.close();
                }
            }
            closed = false;
        }
    }
    
    private boolean endExecution(final String jobName) {
        boolean result;
        synchronized (RUNNING_LOCK) {
            EXECUTIONS_IN_PROGRESS.computeIfPresent(jobName, (key, count) -> 1 == count ? null : count - 1);
            ownExecutions--;
            executionThreads.remove(Thread.currentThread());
            deregisterIfIdle();
            result = resetJobRunningIfIdle(jobName);
        }
        closeIfRetiredAndIdle();
        return result;
    }
    
    private void register() {
        ACTIVE_EXECUTORS.compute(executorJobName, (key, executors) -> {
            Set<ElasticJobExecutor> result = null == executors ? ConcurrentHashMap.newKeySet() : executors;
            result.add(this);
            return result;
        });
    }
    
    // The sharding items which have timed out may still run after their execution has ended, so the executor is idle only once they have returned too.
    // The caller holds RUNNING_LOCK.
    private void deregisterIfIdle() {
        ACTIVE_EXECUTORS.computeIfPresent(executorJobName, (key, executors) -> {
            if (0 == ownExecutions && itemProcessingThreads.isEmpty()) {
                executors.remove(this);
            }
            return executors.isEmpty() ? null : executors;
        });
    }
    
    private void closeIfRetiredAndIdle() {
        synchronized (resourceLock) {
            synchronized (RUNNING_LOCK) {
                if (!retired || 0 != ownExecutions || !itemProcessingThreads.isEmpty()) {
                    return;
                }
            }
            closeResources();
        }
        JobRegistry.getInstance().deliverWhenJobLockReleased(executorJobName, retiredIdleHandler);
    }
    
    // The job is not running any more once no execution of it is in progress in this JVM, and no sharding item of this executor is executing. A sharding item kept by
    // any executor of the job in this JVM is still executing too. Returns whether the job has stopped running by this call. The caller holds RUNNING_LOCK.
    private boolean resetJobRunningIfIdle(final String jobName) {
        if (EXECUTIONS_IN_PROGRESS.containsKey(jobName) || isProcessingOwnItems(Collections.emptySet()) || hasKeptExecution(jobName) || !JobRegistry.getInstance().isJobRunning(jobName)) {
            return false;
        }
        JobRegistry.getInstance().setJobRunning(jobName, false);
        return true;
    }
    
    // A failover claim skips the flagged sharding items which are running. This instance checks them again where the check at the end of a run cannot: once a kept
    // sharding item has returned, and after a run which has thrown. While the job is still running here, the items are offered to the other job instances.
    private void failoverSkippedItems(final String jobName) {
        boolean interrupted = Thread.interrupted();
        try {
            jobFacade.failoverIfNoneClaimed();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to check the failover of job '{}', its crashed sharding items are taken over after a later execution.", jobName, ex);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
    
    // Called by the execution which has completed its run, while it is still counted as in progress, so the job is reset only if no other execution of it runs.
    // The check of the failover runs after this, and it must not see the job as running once the run has completed, as on master.
    private void resetJobRunningIfLastExecution(final String jobName) {
        synchronized (RUNNING_LOCK) {
            if (EXECUTIONS_IN_PROGRESS.getOrDefault(jobName, 0) <= 1 && !isProcessingOwnItems(Collections.emptySet()) && !hasKeptExecution(jobName)) {
                JobRegistry.getInstance().setJobRunning(jobName, false);
            }
        }
    }
    
    private void executeItems(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final ExecutionSource executionSource,
                              final long connectionVersion, final String jobInstanceId, final AtomicBoolean runCompleted) {
        if (shardingContexts.getShardingItemParameters().isEmpty()) {
            jobFacade.postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, String.format("Sharding item for job '%s' is empty.", jobConfig.getJobName()));
            return;
        }
        rejectedTaskCount.set(0);
        // The interruptions of the connection loss are counted from here, so that an interruption of the run from a shutdown is restored, but not one from the loss.
        long interruptionsBeforeRun = connectionLossInterruptions.get();
        // The run is registered as begun only while the connection is the one the execution began with. The running nodes are written as each sharding item starts,
        // and the sharding item is fenced once the connection has changed.
        // A run which begins while the connection is interrupted waits for it, so that the job is marked as running and its running nodes are not cleared on reconnection.
        boolean shutDownWhileWaiting = jobFacade.awaitRegistryCenterReconnection(connectionVersion) && isShuttingDown();
        // The wait also ends when the job is shut down or the thread is interrupted, which must not register the run as begun. The job may not be restored then, and
        // the restoration would remove the running nodes which are written for the run.
        if (!shutDownWhileWaiting && isConnectionUnchangedSince(connectionVersion) && !jobFacade.isAwaitingRegistryCenterReconnection(connectionVersion)) {
            jobFacade.registerJobBegin(shardingContexts);
            registerRunningNodesAtBegin(jobConfig, shardingContexts, jobInstanceId);
        }
        String taskId = shardingContexts.getTaskId();
        jobFacade.postJobStatusTraceEvent(taskId, State.TASK_RUNNING, "");
        Map<Integer, String> itemErrorMessages = new ConcurrentHashMap<>(shardingContexts.getShardingItemParameters().size(), 1);
        // Sharding items are created in the try block, so that the completion is still reported if creating them fails.
        List<ShardingItemExecution> executions = new ArrayList<>(shardingContexts.getShardingItemParameters().size());
        // Not awaited unless the execution returns normally, so that the job is not completed when its execution fails part way.
        boolean itemsAwaited = false;
        try {
            for (int each : shardingContexts.getShardingItemParameters().keySet()) {
                executions.add(createExecution(jobConfig, shardingContexts, executionSource, jobInstanceId, each, connectionVersion));
            }
            itemsAwaited = process(jobConfig, shardingContexts, executions, itemErrorMessages);
        } finally {
            // TODO Consider increasing the status of job failure, and how to handle the overall loop of job failure
            // The registry center is called without the interrupted flag, so that the outcome does not depend on whether it ignores an interrupted thread.
            // The flag is restored afterwards, as it is for the job.
            boolean interrupted = Thread.interrupted();
            try {
                reportCompletion(jobConfig, shardingContexts, executions, itemsAwaited, itemErrorMessages, jobInstanceId, runCompleted);
                if (itemErrorMessages.isEmpty()) {
                    jobFacade.postJobStatusTraceEvent(taskId, State.TASK_FINISHED, "");
                } else {
                    jobFacade.postJobStatusTraceEvent(taskId, State.TASK_ERROR, itemErrorMessages.toString());
                }
                jobFacade.postJobExecutorEvent(new JobExecutorEvent(jobConfig.getJobName(), executorServiceReloader.getActiveThreadCount(),
                        executorServiceReloader.getPoolSize(), executorServiceReloader.getWorkQueueSize(), rejectedTaskCount.get()));
            } finally {
                // An interruption caused by the loss of the registry center connection is not restored, as it was meant for the sharding items, and the registry
                // center calls which follow the job, such as the failover, need a thread which is not interrupted. Such an interruption is counted when it is made.
                // The one of a shutdown of the job cannot be told apart from it by the flag, so the flag is restored once the job is shutting down, as well as when
                // no interruption has been counted.
                if (interrupted && (isShuttingDown() || interruptionsBeforeRun == connectionLossInterruptions.get())) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
    
    // The sharding items which have returned report their completion. The ones still executing keep their running nodes, which are released when they
    // return. The ones which have not started are abandoned, so they never run on this job instance. Their running nodes are released without failover, and kept with
    // it, see releaseRunningNodeOfNotStartedItem.
    // Records in runCompleted that the completion of sharding items has been registered.
    private void reportCompletion(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final List<ShardingItemExecution> executions,
                                  final boolean itemsAwaited, final Map<Integer, String> itemErrorMessages, final String jobInstanceId, final AtomicBoolean runCompleted) {
        // The job is completed only if every sharding item has returned. A sharding item which has not run, as it is fenced, abandoned on its timeout before it
        // started, or never submitted, must not be completed as the job is, as the job would then complete its failover. A sharding item which timed out while its
        // thread is still running is kept, so that its running node and its failover stay until the thread returns.
        if (itemsAwaited && executions.stream().allMatch(each -> each.isReturned() && !isInterruptedFailover(each, shardingContexts))) {
            jobFacade.registerJobCompleted(shardingContexts, jobInstanceId);
            runCompleted.set(true);
            return;
        }
        Map<Integer, String> finishedItemParameters = new LinkedHashMap<>(executions.size(), 1);
        for (ShardingItemExecution each : executions) {
            ShardingItemExecution.Outcome outcome = each.decideOutcomeAtCompletion();
            // An interrupted failover is not completed, or nobody would run the sharding item again while the session of this instance is kept.
            boolean interruptedFailover = ShardingItemExecution.Outcome.FINISHED == outcome && isInterruptedFailover(each, shardingContexts);
            if (ShardingItemExecution.Outcome.FINISHED == outcome && !interruptedFailover) {
                finishedItemParameters.put(each.getItem(), shardingContexts.getShardingItemParameters().get(each.getItem()));
            } else {
                if (ShardingItemExecution.Outcome.KEPT == outcome) {
                    // The thread of the sharding item still runs it, so the sharding item is kept as one which timed out, see findKeptItems().
                    keepExecution(each);
                }
                final boolean fenced = each.isFenced();
                if (fenced || interruptedFailover) {
                    // A fenced or interrupted sharding item may have been taken over by another instance, so its running node is released only if this instance still owns it.
                    releaseRunningNode(each);
                    handBackFencedFailover(each, shardingContexts, jobInstanceId);
                } else if (ShardingItemExecution.Outcome.NOT_RUN == outcome) {
                    releaseRunningNodeOfNotStartedItem(jobConfig, each, shardingContexts);
                }
                itemErrorMessages.putIfAbsent(each.getItem(), getUnfinishedMessage(shardingContexts, each, fenced));
            }
        }
        try {
            if (finishedItemParameters.size() == executions.size()) {
                jobFacade.registerJobCompleted(shardingContexts, jobInstanceId);
                runCompleted.set(true);
            } else if (!finishedItemParameters.isEmpty()) {
                jobFacade.registerShardingItemsCompleted(new ShardingContexts(shardingContexts.getTaskId(), shardingContexts.getJobName(),
                        shardingContexts.getShardingTotalCount(), shardingContexts.getJobParameter(), finishedItemParameters, shardingContexts.getJobEventSamplingCount()), jobInstanceId);
                runCompleted.set(true);
            }
        } finally {
            // The job is reset to not running once this execution is the only one of the job in progress in this JVM, and no sharding item kept by an execution of
            // the job is still executing, as the running node of the item is kept for it. The completion of the job does not reset it while another execution of the
            // job runs. The flag is reset even if the registry center fails the calls above, as a job which is left running can neither fail over nor be triggered
            // manually.
            synchronized (RUNNING_LOCK) {
                // This execution is still counted, so the job is reset only if no other execution of it is in progress in this JVM.
                if (EXECUTIONS_IN_PROGRESS.getOrDefault(shardingContexts.getJobName(), 0) <= 1 && !hasKeptExecution(shardingContexts.getJobName())) {
                    JobRegistry.getInstance().setJobRunning(shardingContexts.getJobName(), false);
                }
            }
        }
    }
    
    // The run is registered as completed with the registry center called without the interrupted flag, as the completion of the sharding items is, and the flag
    // is restored afterwards. A failure of the registry center reaches the caller, unless the run has failed already: the failure of the run is then kept, and
    // the failure of the registry center is added to it as a suppressed exception.
    private void registerRunCompleted(final String localJobInstanceId, final Throwable runFailure) {
        boolean interrupted = Thread.interrupted();
        try {
            jobFacade.registerRunCompleted(localJobInstanceId);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException | Error ex) {
            // CHECKSTYLE:ON
            if (null == runFailure) {
                throw ex;
            }
            runFailure.addSuppressed(ex);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
    
    // Under failover, the running node of each sharding item is written as the run begins, as on master, while the item is still assigned to this job instance. A
    // sharding item which is queued, and then dropped by a shutdown before it starts, has its node by then, so the failover of another instance can take it over
    // once this job instance has left. The node is written again as the sharding item starts, see startItem.
    private void registerRunningNodesAtBegin(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final String jobInstanceId) {
        if (!jobConfig.isFailover() || !jobConfig.isMonitorExecution() || null == jobInstanceId) {
            return;
        }
        for (int each : shardingContexts.getShardingItemParameters().keySet()) {
            try {
                if (jobFacade.isItemAssignedTo(each, jobInstanceId)) {
                    rememberRunningNode(each);
                    jobFacade.registerRunningNode(each, jobInstanceId);
                }
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                // The node is written again as the sharding item starts, which fences the sharding item if that write fails too.
                log.warn("Failed to register the running node of sharding item {} as the run begins.", each, ex);
            }
        }
    }
    
    private String getUnfinishedMessage(final ShardingContexts shardingContexts, final ShardingItemExecution execution, final boolean fenced) {
        if (fenced) {
            return ExceptionUtils.transform(new JobSystemException(
                    "Sharding item %d of job '%s' is not run, as it is not confirmed to be assigned to this instance under the current registry center connection.",
                    execution.getItem(), shardingContexts.getJobName()));
        }
        return ExceptionUtils.transform(new InterruptedException(String.format(Locale.ROOT,
                "Sharding item %d of job '%s' has not finished when the job was shut down or its thread was interrupted.", execution.getItem(), shardingContexts.getJobName())));
    }
    
    // A sharding item which has not started when its run completes never runs on this job instance. Without failover its running node is released, together with
    // the failover nodes which are left from before failover was disabled. With failover the node is kept, so that the failover of another instance takes the item
    // over once this job instance has left, and nothing is removed for it, not even its failover nodes: the failover node of an item which this job instance took
    // over by failover is what lets another instance take the item over once this job instance has left. When the job is shut down, the node is kept only while the
    // item is still assigned to the job instance which had it, see isKeptOnShutdown. A sharding item which this job instance has claimed for failover is handed back
    // to the failover items when the job is shut down, as no other job instance may be online to see this one leave.
    private void releaseRunningNodeOfNotStartedItem(final JobConfiguration jobConfig, final ShardingItemExecution execution, final ShardingContexts shardingContexts) {
        if (!jobConfig.isFailover()) {
            releaseRunningNode(execution);
            completeFailoverOfItem(execution);
        } else if (isShuttingDown() && ExecutionType.FAILOVER == TaskContext.from(shardingContexts.getTaskId()).getType()) {
            // The item is flagged before its running node is released, as the other job instances claim the flagged items when a running node is removed.
            handBackFencedFailover(execution, shardingContexts, execution.getJobInstanceId());
            releaseRunningNode(execution);
        } else if (jobConfig.isMonitorExecution() && isShuttingDown() && !isKeptOnShutdown(execution)) {
            releaseRunningNode(execution);
        }
    }
    
    // Called while the job is being shut down. The running node of a sharding item which has not started is kept only while the item is still assigned to the job
    // instance which had it, as a sharding since then may have assigned it to another instance. A check which fails does not keep the node, as a fenced sharding
    // item is not kept either.
    private boolean isKeptOnShutdown(final ShardingItemExecution execution) {
        if (null == execution.getJobInstanceId()) {
            return false;
        }
        try {
            return jobFacade.isItemAssignedTo(execution.getItem(), execution.getJobInstanceId());
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to check the assignment of sharding item {}, so its running node is released.", execution.getItem(), ex);
            return false;
        }
    }
    
    private ExecutionSource getExecutionSource(final String taskId) {
        return ExecutionType.FAILOVER == TaskContext.from(taskId).getType() ? ExecutionSource.FAILOVER : ExecutionSource.NORMAL_TRIGGER;
    }
    
    private boolean process(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final List<ShardingItemExecution> executions,
                            final Map<Integer, String> itemErrorMessages) {
        if (jobConfig.getExecutionTimeoutMillis() > 0L) {
            return processWithTimeout(jobConfig, shardingContexts, executions, itemErrorMessages);
        }
        if (1 == executions.size()) {
            processItem(jobConfig, shardingContexts, executions.get(0), itemErrorMessages);
            return true;
        }
        CountDownLatch latch = new CountDownLatch(executions.size());
        for (ShardingItemExecution each : executions) {
            ExecutorService executorService = executorServiceReloader.getExecutorService();
            Future<?> future = executorService.isShutdown() ? null : trySubmit(executorService, () -> {
                try {
                    processItem(jobConfig, shardingContexts, each, itemErrorMessages);
                    // CHECKSTYLE:OFF
                } catch (final RuntimeException | Error ex) {
                    // CHECKSTYLE:ON
                    // The future of the task is not read, so the failure would be lost. As with an execution timeout, only the failure of the only sharding item of the job reaches the caller.
                    log.warn("Job '{}' sharding item {} threw an exception, ignore it.", jobConfig.getJobName(), each.getItem(), ex);
                } finally {
                    latch.countDown();
                }
            });
            if (null == future) {
                itemErrorMessages.putIfAbsent(each.getItem(), getNotSubmittedMessage(executorService));
                return false;
            }
        }
        try {
            latch.await();
            return true;
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
    
    // The pool may be shut down after it has been checked, in which case the task is not submitted, and null is returned.
    private String getNotSubmittedMessage(final ExecutorService executorService) {
        return executorService.isShutdown() ? "Job executor thread pool is shut down." : "Job executor task submission was rejected.";
    }
    
    private Future<?> trySubmit(final ExecutorService executorService, final Runnable task) {
        try {
            return executorService.submit(task);
        } catch (final RejectedExecutionException ignored) {
            rejectedTaskCount.incrementAndGet();
            return null;
        }
    }
    
    private ShardingItemExecution createExecution(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final ExecutionSource executionSource,
                                                  final String jobInstanceId, final int item, final long connectionVersion) {
        JobExecutionEvent startEvent = new JobExecutionEvent(IpUtils.getHostName(), IpUtils.getIp(), shardingContexts.getTaskId(), jobConfig.getJobName(), executionSource, item);
        ShardingItemExecution result = new ShardingItemExecution(item, startEvent);
        // The job instance which runs the sharding item, as it is written to the running node, so that the node is released only if it is still this one. It is the
        // one which the run began with, also if the job is shut down meanwhile.
        result.setJobInstanceId(jobInstanceId);
        result.setConnectionVersion(connectionVersion);
        result.setFencingToken(shardingContexts.getFencingToken(item));
        return result;
    }
    
    private boolean processWithTimeout(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final List<ShardingItemExecution> executions,
                                       final Map<Integer, String> itemErrorMessages) {
        // Every sharding item, even the only one, is executed by the executor service, so that it can be interrupted when it times out.
        // The current thread waits for them instead of any other thread, so no extra thread has to be created, nor to be released on shutdown.
        BlockingQueue<ShardingItemExecution> startedExecutions = new LinkedBlockingQueue<>();
        List<ShardingItemExecution> submittedExecutions = new ArrayList<>(executions.size());
        for (ShardingItemExecution each : executions) {
            ExecutorService executorService = executorServiceReloader.getExecutorService();
            Future<?> future = executorService.isShutdown() ? null : trySubmit(executorService, () -> {
                each.start(startedExecutions);
                processItem(jobConfig, shardingContexts, each, itemErrorMessages);
            });
            if (null == future) {
                // The pool is also shut down by its JVM shutdown hook, while the job may still run. As without timeout, an only sharding item is executed all the same.
                if (1 == executions.size()) {
                    processItem(jobConfig, shardingContexts, each, itemErrorMessages);
                    return true;
                }
                itemErrorMessages.putIfAbsent(each.getItem(), getNotSubmittedMessage(executorService));
                return false;
            }
            each.setFuture(future);
            submittedExecutions.add(each);
        }
        Collection<JobExecutionTimeoutException> timeoutExceptions = new LinkedList<>();
        Map<Integer, Throwable> thrown = Collections.synchronizedMap(new LinkedHashMap<>());
        Collection<Thread> earlyHandlers = new LinkedList<>();
        boolean result = true;
        try {
            awaitDeadlines(jobConfig, startedExecutions, submittedExecutions.size(), itemErrorMessages, timeoutExceptions, thrown, earlyHandlers);
        } catch (final InterruptedException ex) {
            cancelUnfinished(jobConfig, submittedExecutions, itemErrorMessages);
            Thread.currentThread().interrupt();
            result = false;
        }
        // The error handler is called once all deadlines have been checked, so that a slow or throwing error handler cannot delay the timeouts of the other sharding items.
        handleTimeouts(jobConfig, timeoutExceptions, thrown);
        earlyHandlers.forEach(Uninterruptibles::joinUninterruptibly);
        awaitReturns(submittedExecutions, thrown);
        // As without execution timeout, an exception thrown by the error handler only reaches the caller if the job has a single sharding item.
        if (1 == submittedExecutions.size()) {
            thrown.values().stream().findFirst().ifPresent(this::rethrow);
        }
        thrown.forEach((item, cause) -> log.warn("Job '{}' sharding item {} threw an exception, ignore it.", jobConfig.getJobName(), item, cause));
        return result;
    }
    
    private void awaitDeadlines(final JobConfiguration jobConfig, final BlockingQueue<ShardingItemExecution> startedExecutions, final int executionCount,
                                final Map<Integer, String> itemErrorMessages, final Collection<JobExecutionTimeoutException> timeoutExceptions,
                                final Map<Integer, Throwable> thrown, final Collection<Thread> earlyHandlers) throws InterruptedException {
        long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(jobConfig.getExecutionTimeoutMillis());
        // The timeout is counted from the moment a sharding item starts, so sharding items are waited for in the order they start, which is also the order of their deadlines.
        for (int i = 0; i < executionCount; i++) {
            ShardingItemExecution execution = takeStartedExecution(jobConfig, startedExecutions, timeoutNanos, timeoutExceptions, thrown, earlyHandlers);
            if (!isReturnedBeforeDeadline(execution, timeoutNanos)) {
                JobExecutionTimeoutException cause = new JobExecutionTimeoutException(jobConfig.getJobName(), execution.getItem(), jobConfig.getExecutionTimeoutMillis());
                // A sharding item which has completed by itself, and is only still in the error handler, has not timed out.
                if (execution.complete(() -> reportTimeout(execution, cause, itemErrorMessages))) {
                    timeoutExceptions.add(cause);
                }
            }
        }
    }
    
    private ShardingItemExecution takeStartedExecution(final JobConfiguration jobConfig, final BlockingQueue<ShardingItemExecution> startedExecutions, final long timeoutNanos,
                                                       final Collection<JobExecutionTimeoutException> timeoutExceptions, final Map<Integer, Throwable> thrown,
                                                       final Collection<Thread> earlyHandlers) throws InterruptedException {
        ShardingItemExecution result = startedExecutions.poll(timeoutNanos, TimeUnit.NANOSECONDS);
        if (null != result) {
            return result;
        }
        // No sharding item has started for a whole timeout, which may stay so if the threads are kept by items ignoring their interruption.
        log.warn("Job '{}' has sharding items which have not started for {} ms, the threads may be kept by sharding items which ignore their interruption.",
                jobConfig.getJobName(), jobConfig.getExecutionTimeoutMillis());
        // The error handler is called on another thread, as a slow one must not delay the deadlines of the sharding items which may still start.
        if (!timeoutExceptions.isEmpty()) {
            Collection<JobExecutionTimeoutException> causes = new LinkedList<>(timeoutExceptions);
            timeoutExceptions.clear();
            Thread earlyHandler = new Thread(() -> handleTimeouts(jobConfig, causes, thrown), "elasticjob-" + jobConfig.getJobName() + "-error-handler");
            earlyHandlers.add(earlyHandler);
            earlyHandler.start();
        }
        return startedExecutions.take();
    }
    
    private boolean isReturnedBeforeDeadline(final ShardingItemExecution execution, final long timeoutNanos) throws InterruptedException {
        try {
            execution.getFuture().get(timeoutNanos - (System.nanoTime() - execution.getStartNanos()), TimeUnit.NANOSECONDS);
        } catch (final TimeoutException ex) {
            return false;
        } catch (final ExecutionException ignored) {
            // The exception is dealt with after all deadlines have been checked.
        }
        return true;
    }
    
    private void reportTimeout(final ShardingItemExecution execution, final JobExecutionTimeoutException cause, final Map<Integer, String> itemErrorMessages) {
        cause.setStackTrace(execution.getThread().getStackTrace());
        // A sharding item which has not started yet, for example as its fencing check is still running, is abandoned, so that its thread never runs it.
        // The execution is locked here, so it either starts before this, and is kept as it is executing, or does not start at all.
        execution.abandonIfNotStarted();
        // An execution which is still executing on its thread is kept until the thread returns, see findKeptItems(). An execution which was abandoned as fenced
        // before its timeout never starts, and its thread does not return it, so it is not kept.
        if (execution.isExecuting()) {
            keepExecution(execution);
        }
        execution.getFuture().cancel(true);
        reportFailure(execution, cause, itemErrorMessages);
    }
    
    // The sharding items whose threads still execute them after their timeouts. An execution is removed once it is no longer executing, as its thread has returned,
    // or it was abandoned before it started.
    private Set<Integer> findKeptItems() {
        return findKeptExecutions(executorJobName).stream().map(ShardingItemExecution::getItem).collect(Collectors.toSet());
    }
    
    // A job has an entry only while it has kept sharding items, so that the job names which have run take no memory.
    private void keepExecution(final ShardingItemExecution execution) {
        KEPT_EXECUTIONS.compute(executorJobName, (key, keptExecutions) -> {
            Set<ShardingItemExecution> result = null == keptExecutions ? ConcurrentHashMap.newKeySet() : keptExecutions;
            result.add(execution);
            return result;
        });
    }
    
    // The sharding items of the job which executors of the job in this JVM kept and which are still executing.
    private static Set<ShardingItemExecution> findKeptExecutions(final String jobName) {
        Set<ShardingItemExecution> result = KEPT_EXECUTIONS.computeIfPresent(jobName, (key, keptExecutions) -> {
            keptExecutions.removeIf(each -> !each.isExecuting());
            return keptExecutions.isEmpty() ? null : keptExecutions;
        });
        return null == result ? Collections.emptySet() : result;
    }
    
    private static boolean hasKeptExecution(final String jobName) {
        return !findKeptExecutions(jobName).isEmpty();
    }
    
    private void cancelUnfinished(final JobConfiguration jobConfig, final List<ShardingItemExecution> executions, final Map<Integer, String> itemErrorMessages) {
        // The last submitted are cancelled first, so that those still queued cannot take over the threads which the cancellation of the running ones frees.
        for (ShardingItemExecution each : Lists.reverse(executions)) {
            each.complete(() -> {
                // A sharding item which has not started is abandoned, so that it never runs. Its running node is released once the execution is over.
                boolean abandoned = each.abandonIfNotStarted();
                // The job may be shut down by one of its own sharding items, which is only to be interrupted once it has finished doing so.
                each.getFuture().cancel(abandoned || null == shuttingDownThread || shuttingDownThread != each.getThread());
                reportFailure(each, new InterruptedException(String.format(Locale.ROOT, "Execution of sharding item %d of job '%s' was cancelled, as the thread waiting for it was interrupted.",
                        each.getItem(), jobConfig.getJobName())), itemErrorMessages);
            });
        }
    }
    
    private void handleTimeouts(final JobConfiguration jobConfig, final Collection<JobExecutionTimeoutException> timeoutExceptions, final Map<Integer, Throwable> thrown) {
        JobErrorHandler jobErrorHandler = jobErrorHandlerReloader.getJobErrorHandler();
        for (JobExecutionTimeoutException each : timeoutExceptions) {
            try {
                jobErrorHandler.handleException(jobConfig.getJobName(), each);
                // CHECKSTYLE:OFF
            } catch (final Throwable cause) {
                // CHECKSTYLE:ON
                thrown.put(each.getShardingItem(), cause);
            }
        }
        timeoutExceptions.clear();
    }
    
    private void awaitReturns(final Collection<ShardingItemExecution> executions, final Map<Integer, Throwable> thrown) {
        // The sharding items which have completed by themselves may still be in the error handler.
        for (ShardingItemExecution each : executions) {
            if (!each.getFuture().isCancelled()) {
                try {
                    each.getFuture().get();
                } catch (final ExecutionException ex) {
                    thrown.put(each.getItem(), ex.getCause());
                } catch (final InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
    
    private void rethrow(final Throwable cause) {
        Throwables.throwIfUnchecked(cause);
        throw new JobSystemException(cause);
    }
    
    private void processItem(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final ShardingItemExecution execution, final Map<Integer, String> itemErrorMessages) {
        synchronized (startLock) {
            // Once the graceful shutdown snapshot is taken, no sharding item starts, as the snapshot does not list it. The sharding item stays as not started then, and
            // the completion of the run deals with it. The thread is registered before the fencing is checked, so that an interruption on a connection loss either finds
            // the thread, or is seen by the check.
            if (processingItemsSnapshotTaken) {
                return;
            }
            itemProcessingThreads.put(Thread.currentThread(), execution);
            register();
        }
        boolean keptItemReturned = false;
        long interruptionsBeforeItem = connectionLossInterruptions.get();
        try {
            if (!startItem(jobConfig, shardingContexts, execution, itemErrorMessages)) {
                return;
            }
            try {
                doProcessItem(jobConfig, shardingContexts, execution, itemErrorMessages);
            } finally {
                // Marked before the sharding item is marked as returned, so that whoever sees it returned sees the mark too.
                if (interruptionsBeforeItem != connectionLossInterruptions.get()) {
                    execution.markInterruptedByConnectionLoss();
                }
                if (execution.markReturned()) {
                    releaseRunningNode(execution);
                    if (isInterruptedFailover(execution, shardingContexts)) {
                        handBackFencedFailover(execution, shardingContexts, execution.getJobInstanceId());
                    } else {
                        completeFailoverOfItem(execution);
                    }
                    keptItemReturned = true;
                }
                // The thread has returned, so the execution is no longer kept, see findKeptItems().
                KEPT_EXECUTIONS.computeIfPresent(executorJobName, (key, keptExecutions) -> {
                    keptExecutions.remove(execution);
                    return keptExecutions.isEmpty() ? null : keptExecutions;
                });
            }
        } finally {
            leaveProcessingItems(jobConfig.getJobName(), keptItemReturned);
        }
    }
    
    // The thread leaves the sharding items being processed, and the job is reset to not running if that was the last one. The removal and the check are under
    // RUNNING_LOCK together, so that two sharding items which return at the same time cannot both see the other one, and neither reset the job.
    private void leaveProcessingItems(final String jobName, final boolean keptItemReturned) {
        boolean stoppedRunning;
        synchronized (RUNNING_LOCK) {
            itemProcessingThreads.remove(Thread.currentThread());
            deregisterIfIdle();
            stoppedRunning = resetJobRunningIfIdle(jobName);
        }
        closeIfRetiredAndIdle();
        // A kept sharding item which has returned may leave the job running, as another one is still executing, and the flagged items have to be looked at then too.
        if (stoppedRunning || keptItemReturned) {
            failoverSkippedItems(jobName);
        }
    }
    
    // A fenced sharding item is abandoned, so that it never runs. A sharding item which has been abandoned before it started never runs either.
    // The fence is checked before the running node is written, and again after it, so that an assignment which another instance has made in between is seen.
    // A running node is written only over the value which the registry center holds, so the node of another instance is not overwritten.
    private boolean startItem(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final ShardingItemExecution execution,
                              final Map<Integer, String> itemErrorMessages) {
        // A sharding item which the completion of its run has abandoned never runs, and no running node is written for it, as the completion has dealt with it.
        if (execution.isAbandoned()) {
            return false;
        }
        // A run is not registered as begun if the connection is interrupted again right after its wait, so the job is marked as running here too, or a restoration
        // would remove the running nodes of its sharding items. It is marked before the fence check, which waits for a restoration which is already in progress.
        JobRegistry.getInstance().setJobRunning(jobConfig.getJobName(), true);
        if (isFenced(execution)) {
            return abandonAsFenced(shardingContexts, execution, itemErrorMessages);
        }
        // Without a job instance there is no running node to write, as the job was not registered when the sharding item began.
        boolean monitored = jobConfig.isMonitorExecution() && null != execution.getJobInstanceId();
        if (monitored) {
            if (!registerRunningNode(execution, itemErrorMessages)) {
                return abandonAsFenced(shardingContexts, execution, itemErrorMessages);
            }
            if (isFenced(execution)) {
                // The sharding item has been assigned away while its running node was written, so the node is released as far as it still belongs to this instance.
                releaseRunningNode(execution);
                return abandonAsFenced(shardingContexts, execution, itemErrorMessages);
            }
        }
        if (execution.markStarted()) {
            return true;
        }
        // The execution was abandoned on its timeout before it started, so the running node which may have been written for it is released.
        if (monitored) {
            releaseRunningNode(execution);
        }
        return false;
    }
    
    private boolean abandonAsFenced(final ShardingContexts shardingContexts, final ShardingItemExecution execution, final Map<Integer, String> itemErrorMessages) {
        if (execution.abandonAsFenced()) {
            log.warn("Job '{}' sharding item {} is not run, as the registry center connection has changed since the execution began, or the sharding item has "
                    + "been assigned to another job instance.", shardingContexts.getJobName(), execution.getItem());
            itemErrorMessages.putIfAbsent(execution.getItem(), String.format(Locale.ROOT, "Sharding item %d of job '%s' is not run, as the registry center connection "
                    + "has changed, or the sharding item has been assigned to another job instance.", execution.getItem(), shardingContexts.getJobName()));
        }
        return false;
    }
    
    // The running node of the sharding item is written by the job instance which the execution belongs to. When the write fails, the node may have been written, so it is
    // released, and the failure is recorded as the error of the sharding item, so that it is reported instead of the sharding item being reported as not finished.
    private boolean registerRunningNode(final ShardingItemExecution execution, final Map<Integer, String> itemErrorMessages) {
        rememberRunningNode(execution.getItem());
        try {
            return jobFacade.registerRunningNode(execution.getItem(), execution.getJobInstanceId());
            // CHECKSTYLE:OFF
        } catch (final RuntimeException | Error ex) {
            // CHECKSTYLE:ON
            releaseRunningNode(execution);
            itemErrorMessages.putIfAbsent(execution.getItem(), ExceptionUtils.transform(ex));
            throw ex;
        }
    }
    
    // Called before the node is written, as a write which fails may have written it.
    private void rememberRunningNode(final int item) {
        ITEMS_WITH_WRITTEN_RUNNING_NODES.computeIfAbsent(executorJobName, key -> ConcurrentHashMap.newKeySet()).add(item);
    }
    
    // Whether the registry center connection was available when the execution began, and has not changed since.
    private boolean isConnectionUnchangedSince(final long connectionVersion) {
        return JobFacade.UNAVAILABLE_CONNECTION_VERSION != connectionVersion && connectionVersion == jobFacade.getRegistryCenterConnectionVersion();
    }
    
    // A sharding item whose fencing cannot be checked, for example as the registry center fails, is fenced too, as it must not run without the check.
    private boolean isFenced(final ShardingItemExecution execution) {
        try {
            return jobFacade.isExecutionFenced(execution.getConnectionVersion(), execution.getItem(), execution.getFencingToken());
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to check the fencing of sharding item {}, which is not run.", execution.getItem(), ex);
            return true;
        }
    }
    
    private boolean isInterruptedFailover(final ShardingItemExecution execution, final ShardingContexts shardingContexts) {
        return execution.isInterruptedByConnectionLoss() && ExecutionType.FAILOVER == TaskContext.from(shardingContexts.getTaskId()).getType();
    }
    
    // The failover of a fenced or interrupted item is handed back to the failover items, so that its next failover takes it over, and does not depend on the failover
    // node of this instance, which expires with the session of the instance.
    private void handBackFencedFailover(final ShardingItemExecution execution, final ShardingContexts shardingContexts, final String jobInstanceId) {
        if (ExecutionType.FAILOVER != TaskContext.from(shardingContexts.getTaskId()).getType()) {
            return;
        }
        releaseUninterrupted(() -> {
            try {
                jobFacade.rearmFailoverItemIfOwned(execution.getItem(), jobInstanceId);
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                log.warn("Failed to hand back the failover of sharding item {}, which may stay claimed by this job instance.", execution.getItem(), ex);
            }
        });
    }
    
    // The running node of a sharding item which was kept while it was executing is released once it returns, as nobody runs the sharding item while the
    // node exists. The node is released only if it still belongs to this job instance, as another instance may have taken the item over in the meantime.
    // The check and the removal are one operation of the registry center, so a node which another instance has written meanwhile is not removed. The job
    // instance ID is the same for a job which is shut down and created again in the same JVM, so the check cannot tell such a job apart, and it may release a
    // node which that job has just written.
    private void releaseRunningNode(final ShardingItemExecution execution) {
        if (null == execution.getJobInstanceId()) {
            return;
        }
        releaseUninterrupted(() -> {
            try {
                jobFacade.releaseRunningNodeIfOwned(execution.getItem(), execution.getJobInstanceId());
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                log.warn("Failed to release the running node of sharding item {}, which may be left behind.", execution.getItem(), ex);
            }
        });
    }
    
    // A sharding item which was kept while it was executing has returned, so it is finished as far as its failover is concerned, or the next run of the job would
    // take it over again. Its failover nodes are removed also without failover, as they are then left from before failover was disabled, and would mislead the
    // failover once it is enabled again. They are removed only if they still belong to this job instance, as another instance may have taken the item over in the
    // meantime.
    private void completeFailoverOfItem(final ShardingItemExecution execution) {
        if (null == execution.getJobInstanceId()) {
            return;
        }
        releaseUninterrupted(() -> {
            try {
                jobFacade.updateFailoverCompleteIfOwned(execution.getItem(), execution.getJobInstanceId());
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                log.warn("Failed to complete the failover of sharding item {}, which may be run again.", execution.getItem(), ex);
            }
        });
    }
    
    // The registry center is called without the interrupted flag, so that a call which waits for the reconnection does wait, and the flag is set again afterwards. A loss of
    // the registry center connection does not interrupt the thread meanwhile, see interruptRunningItems(), or the release of what the execution holds would be given up.
    private void releaseUninterrupted(final Runnable release) {
        Thread currentThread = Thread.currentThread();
        synchronized (startLock) {
            releasingThreads.add(currentThread);
        }
        boolean interrupted = Thread.interrupted();
        try {
            release.run();
        } finally {
            releasingThreads.remove(currentThread);
            if (interrupted) {
                currentThread.interrupt();
            }
        }
    }
    
    @SuppressWarnings("unchecked")
    private void doProcessItem(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final ShardingItemExecution execution, final Map<Integer, String> itemErrorMessages) {
        int item = execution.getItem();
        jobFacade.postJobExecutionEvent(execution.getStartEvent());
        log.trace("Job '{}' executing, item is: '{}'.", jobConfig.getJobName(), item);
        try {
            jobItemExecutor.process(elasticJob, jobConfig, jobFacade.getJobRuntimeService(), shardingContexts.createShardingContext(item));
            // CHECKSTYLE:OFF
        } catch (final Throwable cause) {
            // CHECKSTYLE:ON
            processFailure(jobConfig, execution, cause, itemErrorMessages);
            return;
        }
        processSuccess(jobConfig, execution);
    }
    
    private void processSuccess(final JobConfiguration jobConfig, final ShardingItemExecution execution) {
        if (!execution.complete(() -> jobFacade.postJobExecutionEvent(execution.getStartEvent().executionSuccess()))) {
            log.warn("Job '{}' sharding item {} returned after {} ms, but it had already timed out or been cancelled, ignore the result.",
                    jobConfig.getJobName(), execution.getItem(), execution.getElapsedMillis());
            return;
        }
        registerShardingItemSucceeded(jobConfig, execution.getItem());
        log.trace("Job '{}' executed, item is: '{}'.", jobConfig.getJobName(), execution.getItem());
    }
    
    private void registerShardingItemSucceeded(final JobConfiguration jobConfig, final int item) {
        try {
            jobFacade.registerShardingItemSucceeded(item);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.error("Failed to register the completion of sharding item {} of job '{}', the jobs which depend on it may miss the round until its next completion.",
                    item, jobConfig.getJobName(), ex);
        }
    }
    
    private void processFailure(final JobConfiguration jobConfig, final ShardingItemExecution execution, final Throwable cause, final Map<Integer, String> itemErrorMessages) {
        if (!execution.complete(() -> reportFailure(execution, cause, itemErrorMessages))) {
            log.debug("Job '{}' sharding item {} failed after {} ms, but it had already timed out or been cancelled, ignore the failure.",
                    jobConfig.getJobName(), execution.getItem(), execution.getElapsedMillis(), cause);
            return;
        }
        JobErrorHandler jobErrorHandler = jobErrorHandlerReloader.getJobErrorHandler();
        jobErrorHandler.handleException(jobConfig.getJobName(), cause);
    }
    
    private void reportFailure(final ShardingItemExecution execution, final Throwable cause, final Map<Integer, String> itemErrorMessages) {
        String failureCause = ExceptionUtils.transform(cause);
        JobExecutionEvent failureEvent = execution.getStartEvent().executionFailure(failureCause);
        failureEvent.setFailureException(cause.getClass().getName());
        jobFacade.postJobExecutionEvent(failureEvent);
        itemErrorMessages.put(execution.getItem(), failureCause);
    }
    
    /**
     * Interrupt the threads which are processing sharding items, except the current one.
     *
     * <p>
     * It is called when the registry center connection is lost. The sharding items which have not started are fenced, as the connection version changes,
     * so they do not run afterwards. A sharding item whose job ignores the interruption keeps running until it returns. A thread which is releasing what its
     * execution holds, such as the running node, is not interrupted, as it makes those writes again once the connection is re-established.
     * </p>
     */
    public void interruptRunningItems() {
        findExecutorsOfJob().forEach(ElasticJobExecutor::interruptOwnRunningItems);
    }
    
    // This executor, and the other ones of the job which have an execution in progress or are processing sharding items.
    private Set<ElasticJobExecutor> findExecutorsOfJob() {
        Set<ElasticJobExecutor> result = new HashSet<>(ACTIVE_EXECUTORS.getOrDefault(executorJobName, Collections.emptySet()));
        result.add(this);
        return result;
    }
    
    private void interruptOwnRunningItems() {
        connectionLossInterruptions.incrementAndGet();
        Thread currentThread = Thread.currentThread();
        // Under the lock, so that a thread which starts to release what its execution holds is not interrupted afterwards.
        synchronized (startLock) {
            for (Thread each : itemProcessingThreads.keySet()) {
                if (each != currentThread && !releasingThreads.contains(each)) {
                    each.interrupt();
                }
            }
        }
    }
    
    /**
     * Judge whether sharding items are being processed by threads other than the excluded ones.
     *
     * @param excludedThreads excluded threads
     * @return whether sharding items are being processed, by this executor or another one of the job
     */
    public boolean isProcessingItems(final Collection<Thread> excludedThreads) {
        return findExecutorsOfJob().stream().anyMatch(each -> each.isProcessingOwnItems(excludedThreads));
    }
    
    private boolean isProcessingOwnItems(final Collection<Thread> excludedThreads) {
        return itemProcessingThreads.keySet().stream().anyMatch(each -> !excludedThreads.contains(each));
    }
    
    /**
     * Get the sharding items which are being processed, and stop any sharding item from starting afterwards.
     *
     * <p>
     * It is atomic with starting a sharding item, so the returned items are complete. It is meant for the graceful shutdown of the job instance only.
     * </p>
     *
     * @return sharding items which are being processed
     */
    public Collection<Integer> getProcessingItems() {
        jobStops.incrementAndGet();
        return findExecutorsOfJob().stream().flatMap(each -> each.takeProcessingItemsSnapshot().stream()).collect(Collectors.toSet());
    }
    
    private Collection<Integer> takeProcessingItemsSnapshot() {
        synchronized (startLock) {
            processingItemsSnapshotTaken = true;
            return itemProcessingThreads.values().stream().map(ShardingItemExecution::getItem).collect(Collectors.toSet());
        }
    }
    
    /**
     * Tell the executor that the current thread is shutting down the job.
     *
     * <p>
     * If the current thread is executing a sharding item, it is not interrupted until it shuts the executor down.
     * </p>
     */
    public void prepareShutdown() {
        synchronized (startLock) {
            shuttingDownThread = Thread.currentThread();
            shutDownByOwnExecution |= executionThreads.contains(shuttingDownThread) || itemProcessingThreads.containsKey(shuttingDownThread);
        }
    }
    
    private boolean isShuttingDown() {
        // An executor of a replaced scheduler is shutting down once the graceful shutdown of the job has taken its snapshot.
        return null != shuttingDownThread || processingItemsSnapshotTaken;
    }
    
    /**
     * Shutdown executor, and the ones of the replaced schedulers of the job which are still executing, as the job is shut down.
     */
    public void shutdown() {
        jobStops.incrementAndGet();
        for (ElasticJobExecutor each : findExecutorsOfJob()) {
            if (each != this && each.retired) {
                each.prepareShutdown();
                each.terminate();
                // After the thread pool is closed, so that an execution cannot submit a sharding item which is dropped once its interruption has been consumed.
                each.interruptExecutions();
            }
        }
        terminate();
    }
    
    // The scheduler which ran the executions is shut down already, so nothing else interrupts them as a shutdown of their scheduler does.
    private void interruptExecutions() {
        synchronized (startLock) {
            executionThreads.stream().filter(each -> each != Thread.currentThread() && !releasingThreads.contains(each)).forEach(Thread::interrupt);
        }
    }
    
    /**
     * Shutdown the executor of a scheduler which another one of the job has replaced, once its executions are over.
     *
     * <p>The executions in progress go on, so the sharding items which have not started yet run as well. The newer scheduler has the same job instance ID, so nothing
     * would take over the items which were dropped. It must be called only once the replacement cannot be rolled back.</p>
     */
    public void retire() {
        synchronized (resourceLock) {
            if (terminated || retired) {
                return;
            }
            retired = true;
            jobStopsWhenRetired = jobStops.get();
        }
        closeIfRetiredAndIdle();
    }
    
    /**
     * Bind the executor to the registry center of its scheduler.
     *
     * @param registryCenter registry center
     */
    public void bindRegistryCenter(final Object registryCenter) {
        this.registryCenter = registryCenter;
    }
    
    /**
     * Set what to do each time the retired executor has no execution left. It is run outside the job lock.
     *
     * @param retiredIdleHandler handler, which does not throw
     */
    public void setRetiredIdleHandler(final Runnable retiredIdleHandler) {
        this.retiredIdleHandler = retiredIdleHandler;
    }
    
    /**
     * List the sharding items which this executor, and the ones of the other schedulers of the job for a registry center which the job has left, are processing.
     * None of them starts an item afterwards. It is called before they are interrupted.
     *
     * @param isLeft whether the job has left the registry center which an executor is bound to
     * @return sharding items which they are processing
     */
    public Collection<Integer> takeProcessingItemsOfLeftRegistryCenters(final Predicate<Object> isLeft) {
        return findExecutorsOfLeftRegistryCenters(isLeft).stream().flatMap(each -> each.takeProcessingItemsSnapshot().stream()).collect(Collectors.toSet());
    }
    
    /**
     * Shutdown this executor, and the ones of the other schedulers of the job which are executing for a registry center which the job has left.
     *
     * @param isLeft whether the job has left the registry center which an executor is bound to
     */
    public void shutdownExecutionsOfLeftRegistryCenters(final Predicate<Object> isLeft) {
        for (ElasticJobExecutor each : findExecutorsOfLeftRegistryCenters(isLeft)) {
            each.prepareShutdown();
            each.terminate();
            each.interruptExecutions();
        }
    }
    
    /**
     * List the registry centers which this executor, and the ones of the other schedulers of the job which are executing, are bound to.
     *
     * @return registry centers
     */
    public Collection<Object> findRegistryCentersOfExecutions() {
        return findExecutorsOfJob().stream().map(each -> each.registryCenter).filter(Objects::nonNull).collect(Collectors.toList());
    }
    
    private Collection<ElasticJobExecutor> findExecutorsOfLeftRegistryCenters(final Predicate<Object> isLeft) {
        return findExecutorsOfJob().stream().filter(each -> each == this || isLeft.test(each.registryCenter)).collect(Collectors.toList());
    }
    
    /**
     * Judge whether the scheduler of this executor has been replaced.
     *
     * @return whether the executor is retired
     */
    public boolean isRetired() {
        return retired;
    }
    
    /**
     * Judge whether a replaced scheduler of the job is still executing.
     *
     * @return whether the executor of a replaced scheduler is active
     */
    public boolean hasRetiredExecutions() {
        return findExecutorsOfJob().stream().anyMatch(each -> each != this && each.retired);
    }
    
    private void terminate() {
        synchronized (resourceLock) {
            terminated = true;
            closeResources();
        }
    }
    
    // The caller holds resourceLock.
    private void closeResources() {
        if (closed) {
            return;
        }
        closed = true;
        executorServiceReloader.close();
        jobErrorHandlerReloader.close();
    }
}
