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

import com.google.common.base.Throwables;
import com.google.common.collect.Lists;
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
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent.ExecutionSource;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * ElasticJob executor.
 */
@Slf4j
public final class ElasticJobExecutor {
    
    private final ElasticJob elasticJob;
    
    private final JobFacade jobFacade;
    
    @SuppressWarnings("rawtypes")
    private final JobItemExecutor jobItemExecutor;
    
    private final ExecutorServiceReloader executorServiceReloader;
    
    private final JobErrorHandlerReloader jobErrorHandlerReloader;
    
    private final Set<Thread> itemProcessingThreads = ConcurrentHashMap.newKeySet();
    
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
        executorServiceReloader = new ExecutorServiceReloader(loadedJobConfig);
        jobErrorHandlerReloader = new JobErrorHandlerReloader(loadedJobConfig);
    }
    
    /**
     * Execute job.
     */
    public void execute() {
        JobConfiguration jobConfig = jobFacade.loadJobConfiguration(true);
        executorServiceReloader.reloadIfNecessary(jobConfig);
        jobErrorHandlerReloader.reloadIfNecessary(jobConfig);
        JobErrorHandler jobErrorHandler = jobErrorHandlerReloader.getJobErrorHandler();
        try {
            jobFacade.checkJobExecutionEnvironment();
        } catch (final JobExecutionEnvironmentException cause) {
            jobErrorHandler.handleException(jobConfig.getJobName(), cause);
        }
        ShardingContexts shardingContexts = jobFacade.getShardingContexts();
        jobFacade.postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_STAGING, String.format("Job '%s' execute begin.", jobConfig.getJobName()));
        if (jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())) {
            jobFacade.postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, String.format(
                    "Previous job '%s' - shardingItems '%s' is still running, misfired job will start after previous job completed.", jobConfig.getJobName(),
                    shardingContexts.getShardingItemParameters().keySet()));
            return;
        }
        try {
            jobFacade.beforeJobExecuted(shardingContexts);
            // CHECKSTYLE:OFF
        } catch (final Throwable cause) {
            // CHECKSTYLE:ON
            jobErrorHandler.handleException(jobConfig.getJobName(), cause);
        }
        execute(jobConfig, shardingContexts, getExecutionSource(shardingContexts.getTaskId()));
        while (jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())) {
            jobFacade.clearMisfire(shardingContexts.getShardingItemParameters().keySet());
            execute(jobConfig, shardingContexts, ExecutionSource.MISFIRE);
        }
        jobFacade.failoverIfNecessary();
        try {
            jobFacade.afterJobExecuted(shardingContexts);
            // CHECKSTYLE:OFF
        } catch (final Throwable cause) {
            // CHECKSTYLE:ON
            jobErrorHandler.handleException(jobConfig.getJobName(), cause);
        }
    }
    
    private void execute(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final ExecutionSource executionSource) {
        if (shardingContexts.getShardingItemParameters().isEmpty()) {
            jobFacade.postJobStatusTraceEvent(shardingContexts.getTaskId(), State.TASK_FINISHED, String.format("Sharding item for job '%s' is empty.", jobConfig.getJobName()));
            return;
        }
        jobFacade.registerJobBegin(shardingContexts);
        String taskId = shardingContexts.getTaskId();
        jobFacade.postJobStatusTraceEvent(taskId, State.TASK_RUNNING, "");
        Map<Integer, String> itemErrorMessages = new ConcurrentHashMap<>(shardingContexts.getShardingItemParameters().size(), 1);
        try {
            process(jobConfig, shardingContexts, executionSource, itemErrorMessages);
        } finally {
            // TODO Consider increasing the status of job failure, and how to handle the overall loop of job failure
            jobFacade.registerJobCompleted(shardingContexts);
            if (itemErrorMessages.isEmpty()) {
                jobFacade.postJobStatusTraceEvent(taskId, State.TASK_FINISHED, "");
            } else {
                jobFacade.postJobStatusTraceEvent(taskId, State.TASK_ERROR, itemErrorMessages.toString());
            }
        }
    }
    
    private ExecutionSource getExecutionSource(final String taskId) {
        return ExecutionType.FAILOVER == TaskContext.from(taskId).getType() ? ExecutionSource.FAILOVER : ExecutionSource.NORMAL_TRIGGER;
    }
    
    private void process(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final ExecutionSource executionSource, final Map<Integer, String> itemErrorMessages) {
        if (jobConfig.getExecutionTimeoutMillis() > 0L) {
            processWithTimeout(jobConfig, shardingContexts, executionSource, itemErrorMessages);
            return;
        }
        Collection<Integer> items = shardingContexts.getShardingItemParameters().keySet();
        if (1 == items.size()) {
            int item = items.iterator().next();
            processItem(jobConfig, shardingContexts, createExecution(jobConfig, shardingContexts, executionSource, item), itemErrorMessages);
            return;
        }
        CountDownLatch latch = new CountDownLatch(items.size());
        for (int each : items) {
            ShardingItemExecution execution = createExecution(jobConfig, shardingContexts, executionSource, each);
            ExecutorService executorService = executorServiceReloader.getExecutorService();
            if (executorService.isShutdown()) {
                return;
            }
            executorService.submit(() -> {
                try {
                    processItem(jobConfig, shardingContexts, execution, itemErrorMessages);
                } finally {
                    latch.countDown();
                }
            });
        }
        try {
            latch.await();
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
    
    private ShardingItemExecution createExecution(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final ExecutionSource executionSource, final int item) {
        return new ShardingItemExecution(item, new JobExecutionEvent(IpUtils.getHostName(), IpUtils.getIp(), shardingContexts.getTaskId(), jobConfig.getJobName(), executionSource, item));
    }
    
    private void processWithTimeout(final JobConfiguration jobConfig, final ShardingContexts shardingContexts, final ExecutionSource executionSource, final Map<Integer, String> itemErrorMessages) {
        // Every sharding item, even the only one, is executed by the executor service, so that it can be interrupted when it times out.
        // The current thread waits for them instead of any other thread, so no extra thread has to be created, nor to be released on shutdown.
        BlockingQueue<ShardingItemExecution> startedExecutions = new LinkedBlockingQueue<>();
        List<ShardingItemExecution> submittedExecutions = new ArrayList<>(shardingContexts.getShardingItemParameters().size());
        for (int each : shardingContexts.getShardingItemParameters().keySet()) {
            ShardingItemExecution execution = createExecution(jobConfig, shardingContexts, executionSource, each);
            ExecutorService executorService = executorServiceReloader.getExecutorService();
            if (executorService.isShutdown()) {
                return;
            }
            execution.setFuture(executorService.submit(() -> {
                execution.start(startedExecutions);
                processItem(jobConfig, shardingContexts, execution, itemErrorMessages);
            }));
            submittedExecutions.add(execution);
        }
        Collection<JobExecutionTimeoutException> timeoutExceptions = new LinkedList<>();
        try {
            awaitDeadlines(jobConfig, startedExecutions, submittedExecutions.size(), itemErrorMessages, timeoutExceptions);
        } catch (final InterruptedException ex) {
            cancelUnfinished(jobConfig, submittedExecutions, itemErrorMessages);
            Thread.currentThread().interrupt();
        }
        // The error handler is called once all deadlines have been checked, so that a slow or throwing error handler cannot delay the timeouts of the other sharding items.
        Map<Integer, Throwable> thrown = handleTimeouts(jobConfig, timeoutExceptions);
        awaitReturns(submittedExecutions, thrown);
        // As without execution timeout, an exception thrown by the error handler only reaches the caller if the job has a single sharding item.
        if (1 == submittedExecutions.size()) {
            thrown.values().stream().findFirst().ifPresent(this::rethrow);
        }
        thrown.forEach((item, cause) -> log.warn("Job '{}' sharding item {} threw an exception, ignore it.", jobConfig.getJobName(), item, cause));
    }
    
    private void awaitDeadlines(final JobConfiguration jobConfig, final BlockingQueue<ShardingItemExecution> startedExecutions, final int executionCount,
                                final Map<Integer, String> itemErrorMessages, final Collection<JobExecutionTimeoutException> timeoutExceptions) throws InterruptedException {
        long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(jobConfig.getExecutionTimeoutMillis());
        // The timeout is counted from the moment a sharding item starts, so sharding items are waited for in the order they start, which is also the order of their deadlines.
        for (int i = 0; i < executionCount; i++) {
            ShardingItemExecution execution = startedExecutions.take();
            if (!isReturnedBeforeDeadline(execution, timeoutNanos)) {
                JobExecutionTimeoutException cause = new JobExecutionTimeoutException(jobConfig.getJobName(), execution.getItem(), jobConfig.getExecutionTimeoutMillis());
                // A sharding item which has completed by itself, and is only still in the error handler, has not timed out.
                if (execution.complete(() -> reportTimeout(execution, cause, itemErrorMessages))) {
                    timeoutExceptions.add(cause);
                }
            }
        }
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
        execution.getFuture().cancel(true);
        reportFailure(execution, cause, itemErrorMessages);
    }
    
    private void cancelUnfinished(final JobConfiguration jobConfig, final List<ShardingItemExecution> executions, final Map<Integer, String> itemErrorMessages) {
        // The last submitted are cancelled first, so that those still queued cannot take over the threads which the cancellation of the running ones frees.
        for (ShardingItemExecution each : Lists.reverse(executions)) {
            each.complete(() -> {
                each.getFuture().cancel(true);
                reportFailure(each, new InterruptedException(String.format("Execution of sharding item %d of job '%s' was cancelled, as the thread waiting for it was interrupted.",
                        each.getItem(), jobConfig.getJobName())), itemErrorMessages);
            });
        }
    }
    
    private Map<Integer, Throwable> handleTimeouts(final JobConfiguration jobConfig, final Collection<JobExecutionTimeoutException> timeoutExceptions) {
        Map<Integer, Throwable> result = new LinkedHashMap<>();
        JobErrorHandler jobErrorHandler = jobErrorHandlerReloader.getJobErrorHandler();
        for (JobExecutionTimeoutException each : timeoutExceptions) {
            try {
                jobErrorHandler.handleException(jobConfig.getJobName(), each);
                // CHECKSTYLE:OFF
            } catch (final Throwable cause) {
                // CHECKSTYLE:ON
                result.put(each.getShardingItem(), cause);
            }
        }
        return result;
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
        itemProcessingThreads.add(Thread.currentThread());
        try {
            doProcessItem(jobConfig, shardingContexts, execution, itemErrorMessages);
        } finally {
            itemProcessingThreads.remove(Thread.currentThread());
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
        log.trace("Job '{}' executed, item is: '{}'.", jobConfig.getJobName(), execution.getItem());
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
        jobFacade.postJobExecutionEvent(execution.getStartEvent().executionFailure(failureCause));
        itemErrorMessages.put(execution.getItem(), failureCause);
    }
    
    /**
     * Judge whether sharding items are being processed by threads other than the excluded ones.
     *
     * @param excludedThreads excluded threads
     * @return whether sharding items are being processed
     */
    public boolean isProcessingItems(final Collection<Thread> excludedThreads) {
        return itemProcessingThreads.stream().anyMatch(each -> !excludedThreads.contains(each));
    }
    
    /**
     * Shutdown executor.
     */
    public void shutdown() {
        executorServiceReloader.close();
        jobErrorHandlerReloader.close();
    }
}
