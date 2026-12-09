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
import org.apache.shardingsphere.elasticjob.kernel.internal.context.TaskContext;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent.ExecutionSource;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent.State;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;

import java.util.Collection;
import java.util.LinkedList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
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
        int submittedCount = 0;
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
            submittedCount++;
        }
        Collection<JobExecutionTimeoutException> timeoutExceptions = awaitExecutions(jobConfig, startedExecutions, submittedCount, itemErrorMessages);
        // The error handler is called after all sharding items have been waited for, so that a slow or throwing error handler cannot delay the others.
        JobErrorHandler jobErrorHandler = jobErrorHandlerReloader.getJobErrorHandler();
        for (JobExecutionTimeoutException each : timeoutExceptions) {
            jobErrorHandler.handleException(jobConfig.getJobName(), each);
        }
    }
    
    private Collection<JobExecutionTimeoutException> awaitExecutions(final JobConfiguration jobConfig, final BlockingQueue<ShardingItemExecution> startedExecutions,
                                                                     final int executionCount, final Map<Integer, String> itemErrorMessages) {
        Collection<JobExecutionTimeoutException> result = new LinkedList<>();
        long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(jobConfig.getExecutionTimeoutMillis());
        try {
            // The timeout is counted from the moment a sharding item starts, so sharding items are waited for in the order they start, which is also the order of their deadlines.
            for (int i = 0; i < executionCount; i++) {
                ShardingItemExecution execution = startedExecutions.take();
                if (!awaitCompletion(execution, timeoutNanos)) {
                    result.add(reportTimeout(jobConfig, execution, itemErrorMessages));
                }
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return result;
    }
    
    private boolean awaitCompletion(final ShardingItemExecution execution, final long timeoutNanos) throws InterruptedException {
        Future<?> future = execution.getFuture();
        try {
            try {
                future.get(timeoutNanos - (System.nanoTime() - execution.getStartNanos()), TimeUnit.NANOSECONDS);
            } catch (final TimeoutException ex) {
                if (execution.tryComplete()) {
                    return false;
                }
                // The sharding item has just completed by itself, wait until it has reported its result.
                future.get();
            }
        } catch (final ExecutionException ex) {
            log.warn("Job '{}' sharding item {} threw an exception out of its executor thread, ignore it.", execution.getStartEvent().getJobName(), execution.getItem(), ex.getCause());
        }
        return true;
    }
    
    private JobExecutionTimeoutException reportTimeout(final JobConfiguration jobConfig, final ShardingItemExecution execution, final Map<Integer, String> itemErrorMessages) {
        JobExecutionTimeoutException result = new JobExecutionTimeoutException(jobConfig.getJobName(), execution.getItem(), jobConfig.getExecutionTimeoutMillis());
        result.setStackTrace(execution.getThread().getStackTrace());
        execution.getFuture().cancel(true);
        String failureCause = ExceptionUtils.transform(result);
        jobFacade.postJobExecutionEvent(execution.getStartEvent().executionFailure(failureCause));
        itemErrorMessages.put(execution.getItem(), failureCause);
        return result;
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
        if (!execution.tryComplete()) {
            log.warn("Job '{}' sharding item {} returned after {} ms, but it had already timed out, ignore the result.", jobConfig.getJobName(), execution.getItem(), execution.getElapsedMillis());
            return;
        }
        jobFacade.postJobExecutionEvent(execution.getStartEvent().executionSuccess());
        log.trace("Job '{}' executed, item is: '{}'.", jobConfig.getJobName(), execution.getItem());
    }
    
    private void processFailure(final JobConfiguration jobConfig, final ShardingItemExecution execution, final Throwable cause, final Map<Integer, String> itemErrorMessages) {
        if (!execution.tryComplete()) {
            log.debug("Job '{}' sharding item {} failed after {} ms, but it had already timed out, ignore the failure.", jobConfig.getJobName(), execution.getItem(), execution.getElapsedMillis(),
                    cause);
            return;
        }
        String failureCause = ExceptionUtils.transform(cause);
        jobFacade.postJobExecutionEvent(execution.getStartEvent().executionFailure(failureCause));
        itemErrorMessages.put(execution.getItem(), failureCause);
        JobErrorHandler jobErrorHandler = jobErrorHandlerReloader.getJobErrorHandler();
        jobErrorHandler.handleException(jobConfig.getJobName(), cause);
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
