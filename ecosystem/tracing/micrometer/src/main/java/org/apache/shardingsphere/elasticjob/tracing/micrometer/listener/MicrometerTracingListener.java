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

package org.apache.shardingsphere.elasticjob.tracing.micrometer.listener;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Meter.Id;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutorEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobFailoverEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobMisfireEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobShardingEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStateEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.listener.TracingListener;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Micrometer tracing listener.
 */
@RequiredArgsConstructor
public final class MicrometerTracingListener implements TracingListener {
    
    private static final String EXECUTIONS = "elasticjob.job.executions";
    
    private static final String EXECUTION_DURATION = "elasticjob.job.execution.duration";
    
    private static final String STATUS = "elasticjob.job.status";
    
    private static final String TRIGGER_DELAY = "elasticjob.job.trigger.delay";
    
    private static final String EXECUTOR_ACTIVE = "elasticjob.job.executor.active";
    
    private static final String EXECUTOR_POOL = "elasticjob.job.executor.pool";
    
    private static final String EXECUTOR_QUEUE = "elasticjob.job.executor.queue";
    
    private static final String EXECUTOR_REJECTED = "elasticjob.job.executor.rejected";
    
    private static final String UNEXECUTED = "elasticjob.job.unexecuted";
    
    private static final String RUNNING_EXECUTIONS = "elasticjob.job.executions.running";
    
    private static final String LAST_EXECUTION_TIMESTAMP = "elasticjob.job.last.execution.timestamp";
    
    private static final String EXECUTION_FAILURES = "elasticjob.job.execution.failures";
    
    private static final String MISFIRE = "elasticjob.job.misfire";
    
    private static final String FAILOVER = "elasticjob.job.failover";
    
    private static final String SHARDING = "elasticjob.job.sharding";
    
    private static final String SHARDING_ITEMS = "elasticjob.job.sharding.items";
    
    private static final String INSTANCES = "elasticjob.job.instances";
    
    private static final String PAUSED = "elasticjob.job.paused";
    
    private static final String JOB_NAME = "job.name";
    
    private static final String OTHER_EXCEPTION = "other";
    
    private static final String UNKNOWN_EXCEPTION = "unknown";
    
    private static final int MAX_EXCEPTION_NAMES_PER_JOB = 20;
    
    private static final Pattern CLASS_NAME_PATTERN = Pattern.compile("[\\p{L}_$][\\p{L}\\p{N}_$]*(\\.[\\p{L}_$][\\p{L}\\p{N}_$]*)*");
    
    private static final int MAX_TRACKED_IDS = 10000;
    
    private static final long TRACKED_STATE_TTL_MILLISECONDS = 24L * 60L * 60L * 1000L;
    
    private final MeterRegistry meterRegistry;
    
    private final Map<String, TaskState> taskStates = new LinkedHashMap<>(MAX_TRACKED_IDS, 0.75f, true);
    
    private final Map<String, Long> completedExecutionIds = new LinkedHashMap<>(MAX_TRACKED_IDS, 0.75f, true);
    
    private final Map<String, StartedExecution> startedExecutions = new LinkedHashMap<>(MAX_TRACKED_IDS, 0.75f, true);
    
    private final Map<String, JobStats> jobStats = new LinkedHashMap<>(MAX_TRACKED_IDS, 0.75f, true);
    
    private final Map<String, Long> completedStatusIds = new LinkedHashMap<>(MAX_TRACKED_IDS, 0.75f, true);
    
    private final Map<StatusKey, Double> statusCounts = new LinkedHashMap<>(MAX_TRACKED_IDS, 0.75f, true);
    
    private final Map<StatusKey, Double> unexecutedCounts = new LinkedHashMap<>(MAX_TRACKED_IDS, 0.75f, true);
    
    private final Map<String, ExecutorStats> executorStats = new LinkedHashMap<>(MAX_TRACKED_IDS, 0.75f, true);
    
    @Override
    public void listen(final JobExecutionEvent jobExecutionEvent) {
        // The events are delivered concurrently, so a completion may be handled before its start, which is then ignored. Both lock the same monitor.
        synchronized (completedExecutionIds) {
            evictByIdleTime(completedExecutionIds);
            if (null == jobExecutionEvent.getCompleteTime()) {
                listenStarted(jobExecutionEvent);
                return;
            }
            ensureCapacity(completedExecutionIds, jobExecutionEvent.getId());
            if (null != completedExecutionIds.putIfAbsent(jobExecutionEvent.getId(), System.currentTimeMillis())) {
                return;
            }
            listenCompleted(jobExecutionEvent);
        }
        String result = jobExecutionEvent.isSuccess() ? "success" : "failure";
        Tags tags = Tags.of("job.name", jobExecutionEvent.getJobName(), "source", jobExecutionEvent.getSource().name(),
                "result", result, "sharding.item", Integer.toString(jobExecutionEvent.getShardingItem()));
        Counter.builder(EXECUTIONS).tags(tags).register(meterRegistry).increment();
        long durationMillis = jobExecutionEvent.getCompleteTime().getTime() - jobExecutionEvent.getStartTime().getTime();
        Timer.builder(EXECUTION_DURATION).tags(tags).register(meterRegistry).record(Math.max(0L, durationMillis), TimeUnit.MILLISECONDS);
    }
    
    @Override
    public void listen(final JobMisfireEvent jobMisfireEvent) {
        Counter.builder(MISFIRE).tag(JOB_NAME, jobMisfireEvent.getJobName()).register(meterRegistry).increment();
    }
    
    @Override
    public void listen(final JobFailoverEvent jobFailoverEvent) {
        Counter.builder(FAILOVER).tag(JOB_NAME, jobFailoverEvent.getJobName()).register(meterRegistry).increment(Math.max(1, jobFailoverEvent.getFailoverItemCount()));
    }
    
    @Override
    public void listen(final JobShardingEvent jobShardingEvent) {
        Counter resharding = Counter.builder(SHARDING).tag(JOB_NAME, jobShardingEvent.getJobName()).register(meterRegistry);
        if (jobShardingEvent.isResharded()) {
            resharding.increment();
        }
        synchronized (jobStats) {
            getJobStats(jobShardingEvent.getJobName()).gauge(SHARDING_ITEMS, Tags.empty()).set(jobShardingEvent.getShardingItemCount());
        }
    }
    
    @Override
    public void listen(final JobStateEvent jobStateEvent) {
        synchronized (jobStats) {
            JobStats stats = getJobStats(jobStateEvent.getJobName());
            stats.gauge(INSTANCES, Tags.empty()).set(jobStateEvent.getOnlineInstanceCount());
            stats.gauge(PAUSED, Tags.empty()).set(jobStateEvent.isPaused() ? 1L : 0L);
        }
    }
    
    @Override
    public void listen(final JobStatusTraceEvent jobStatusTraceEvent) {
        synchronized (completedStatusIds) {
            evictByIdleTime(completedStatusIds);
            ensureCapacity(completedStatusIds, jobStatusTraceEvent.getId());
            if (null != completedStatusIds.putIfAbsent(jobStatusTraceEvent.getId(), System.currentTimeMillis())) {
                return;
            }
        }
        long eventTime = jobStatusTraceEvent.getCreationTime().getTime();
        String taskKey = jobStatusTraceEvent.getJobName() + "|" + jobStatusTraceEvent.getTaskId();
        synchronized (taskStates) {
            evictTaskStates();
            ensureCapacity(taskStates, taskKey);
            TaskState taskState = taskStates.get(taskKey);
            if (null == taskState) {
                taskState = new TaskState(System.currentTimeMillis());
                taskStates.put(taskKey, taskState);
            }
            taskState.jobName = jobStatusTraceEvent.getJobName();
            taskState.updatedTime = System.currentTimeMillis();
            if (isTerminalState(jobStatusTraceEvent.getState())) {
                listenTerminal(taskState, jobStatusTraceEvent, eventTime);
            } else if (JobStatusTraceEvent.State.TASK_STAGING == jobStatusTraceEvent.getState()) {
                listenStaging(taskState, jobStatusTraceEvent, eventTime);
            } else if (JobStatusTraceEvent.State.TASK_RUNNING == jobStatusTraceEvent.getState()) {
                listenRunning(taskState, jobStatusTraceEvent, eventTime);
            }
            rebuildStatusCounters();
        }
    }
    
    @Override
    public void listen(final JobExecutorEvent jobExecutorEvent) {
        synchronized (executorStats) {
            long now = System.currentTimeMillis();
            Iterator<Map.Entry<String, ExecutorStats>> iterator = executorStats.entrySet().iterator();
            while (iterator.hasNext()) {
                ExecutorStats each = iterator.next().getValue();
                if (now - each.updatedTime > TRACKED_STATE_TTL_MILLISECONDS) {
                    each.remove(meterRegistry);
                    iterator.remove();
                }
            }
            evictEldestExecutorStatsIfFull(jobExecutorEvent.getJobName());
            ExecutorStats stats = executorStats.get(jobExecutorEvent.getJobName());
            if (null == stats) {
                stats = createExecutorStats(jobExecutorEvent.getJobName(), now);
                executorStats.put(jobExecutorEvent.getJobName(), stats);
            } else {
                stats.updatedTime = now;
            }
            stats.active.set(jobExecutorEvent.getActiveThreadCount());
            stats.pool.set(jobExecutorEvent.getPoolSize());
            stats.queue.set(jobExecutorEvent.getWorkQueueSize());
            if (jobExecutorEvent.getRejectedTaskCount() > 0) {
                Counter.builder(EXECUTOR_REJECTED).tag("job.name", jobExecutorEvent.getJobName()).register(meterRegistry)
                        .increment(jobExecutorEvent.getRejectedTaskCount());
            }
        }
    }
    
    @Override
    public boolean isRuntimeEventListener() {
        return true;
    }
    
    private void listenStarted(final JobExecutionEvent event) {
        if (completedExecutionIds.containsKey(event.getId()) || startedExecutions.containsKey(event.getId())) {
            return;
        }
        evictStartedExecutions();
        ensureStartedCapacity();
        startedExecutions.put(event.getId(), new StartedExecution(event.getJobName(), System.currentTimeMillis()));
        synchronized (jobStats) {
            getJobStats(event.getJobName()).gauge(RUNNING_EXECUTIONS, Tags.empty()).incrementAndGet();
        }
    }
    
    private void listenCompleted(final JobExecutionEvent event) {
        StartedExecution started = startedExecutions.remove(event.getId());
        long completedSeconds = event.getCompleteTime().getTime() / 1000L;
        synchronized (jobStats) {
            JobStats stats = getJobStats(event.getJobName());
            if (null != started) {
                decrementRunning(started.jobName);
            }
            stats.gauge(RUNNING_EXECUTIONS, Tags.empty());
            AtomicLong lastExecution = stats.gauge(LAST_EXECUTION_TIMESTAMP, Tags.of("result", event.isSuccess() ? "success" : "failure"));
            lastExecution.accumulateAndGet(completedSeconds, Math::max);
            if (!event.isSuccess()) {
                Counter.builder(EXECUTION_FAILURES).tag(JOB_NAME, event.getJobName()).tag("exception", stats.getExceptionTag(getExceptionName(event.getFailureCause())))
                        .register(meterRegistry).increment();
            }
        }
    }
    
    private void evictStartedExecutions() {
        long now = System.currentTimeMillis();
        Iterator<StartedExecution> iterator = startedExecutions.values().iterator();
        while (iterator.hasNext()) {
            StartedExecution each = iterator.next();
            if (now - each.startedTime <= TRACKED_STATE_TTL_MILLISECONDS) {
                return;
            }
            iterator.remove();
            decrementRunning(each.jobName);
        }
    }
    
    private void ensureStartedCapacity() {
        if (startedExecutions.size() >= MAX_TRACKED_IDS) {
            Iterator<StartedExecution> iterator = startedExecutions.values().iterator();
            decrementRunning(iterator.next().jobName);
            iterator.remove();
        }
    }
    
    // The statistics of an evicted job are not created again here.
    private void decrementRunning(final String jobName) {
        synchronized (jobStats) {
            JobStats stats = jobStats.get(jobName);
            if (null != stats) {
                stats.gauge(RUNNING_EXECUTIONS, Tags.empty()).updateAndGet(value -> Math.max(0L, value - 1L));
            }
        }
    }
    
    // The caller holds the monitor of the job statistics.
    private JobStats getJobStats(final String jobName) {
        long now = System.currentTimeMillis();
        Iterator<JobStats> iterator = jobStats.values().iterator();
        while (iterator.hasNext()) {
            JobStats each = iterator.next();
            // The eldest is the least recently used, so the others are not expired once one is not.
            if (now - each.updatedTime <= TRACKED_STATE_TTL_MILLISECONDS) {
                break;
            }
            each.remove();
            iterator.remove();
        }
        JobStats result = jobStats.get(jobName);
        if (null == result) {
            if (jobStats.size() >= MAX_TRACKED_IDS) {
                Iterator<JobStats> eldest = jobStats.values().iterator();
                eldest.next().remove();
                eldest.remove();
            }
            result = new JobStats(jobName);
            jobStats.put(jobName, result);
        }
        result.updatedTime = now;
        return result;
    }
    
    // The simple class name of the failure cause is read from the first line of its stack trace. The message is never used.
    private static String getExceptionName(final String failureCause) {
        if (null == failureCause) {
            return UNKNOWN_EXCEPTION;
        }
        String firstLine = failureCause.trim();
        int end = 0;
        while (end < firstLine.length() && ':' != firstLine.charAt(end) && !Character.isWhitespace(firstLine.charAt(end))) {
            end++;
        }
        String className = firstLine.substring(0, end);
        if (className.isEmpty() || className.length() > 200 || !CLASS_NAME_PATTERN.matcher(className).matches()) {
            return UNKNOWN_EXCEPTION;
        }
        String result = className.substring(className.lastIndexOf('.') + 1);
        return result.isEmpty() || !Character.isUpperCase(result.charAt(0)) ? UNKNOWN_EXCEPTION : result;
    }
    
    private void listenTerminal(final TaskState taskState, final JobStatusTraceEvent event, final long eventTime) {
        StatusKey newKey = statusKey(event);
        if (null == taskState.terminalState) {
            taskState.terminalState = event.getState();
            taskState.terminalExecutionType = event.getExecutionType();
            taskState.terminalTime = eventTime;
            adjustStatus(taskState, eventTime);
            incrementStatus(newKey);
            return;
        }
        if (eventTime >= taskState.terminalTime) {
            return;
        }
        StatusKey oldKey = new StatusKey(taskState.jobName, taskState.terminalState, taskState.terminalExecutionType);
        decrementStatus(oldKey);
        if (isUnexecuted(taskState.terminalState)) {
            decrementUnexecuted(oldKey);
        }
        taskState.terminalState = event.getState();
        taskState.terminalExecutionType = event.getExecutionType();
        taskState.terminalTime = eventTime;
        adjustStatus(taskState, eventTime);
        incrementStatus(newKey);
    }
    
    private void listenStaging(final TaskState taskState, final JobStatusTraceEvent event, final long eventTime) {
        if (!acceptStateTime(taskState, eventTime)) {
            return;
        }
        if (null != taskState.stagingTime) {
            taskState.stagingTime = Math.min(taskState.stagingTime, eventTime);
            return;
        }
        taskState.stagingTime = eventTime;
        taskState.stagingExecutionType = event.getExecutionType();
        incrementStatus(statusKey(event));
        recordTriggerDelayOnce(taskState, event.getJobName());
    }
    
    private void listenRunning(final TaskState taskState, final JobStatusTraceEvent event, final long eventTime) {
        if (!acceptStateTime(taskState, eventTime)) {
            return;
        }
        if (null != taskState.runningTime) {
            taskState.runningTime = Math.min(taskState.runningTime, eventTime);
            return;
        }
        taskState.runningTime = eventTime;
        taskState.runningExecutionType = event.getExecutionType();
        incrementStatus(statusKey(event));
        recordTriggerDelayOnce(taskState, event.getJobName());
    }
    
    private boolean acceptStateTime(final TaskState taskState, final long eventTime) {
        if (null == taskState.terminalState) {
            return true;
        }
        if (eventTime > taskState.terminalTime) {
            resetForNextGeneration(taskState);
            return true;
        }
        return eventTime < taskState.terminalTime;
    }
    
    private void adjustStatus(final TaskState taskState, final long terminalTime) {
        if (null != taskState.runningTime && taskState.runningTime >= terminalTime) {
            decrementStatus(new StatusKey(taskState.jobName, JobStatusTraceEvent.State.TASK_RUNNING, taskState.runningExecutionType));
            taskState.runningTime = null;
            taskState.runningExecutionType = null;
        }
        if (null != taskState.stagingTime && taskState.stagingTime >= terminalTime) {
            decrementStatus(new StatusKey(taskState.jobName, JobStatusTraceEvent.State.TASK_STAGING, taskState.stagingExecutionType));
            taskState.stagingTime = null;
            taskState.stagingExecutionType = null;
        }
    }
    
    private void recordTriggerDelayOnce(final TaskState taskState, final String jobName) {
        // Both times must come from events accepted into the current generation. A running event which arrives only after an
        // earlier terminal has cleared the running time starts a new generation instead, so no delay is recorded for it.
        if (taskState.triggerDelayRecorded || null == taskState.stagingTime || null == taskState.runningTime) {
            return;
        }
        taskState.triggerDelayRecorded = true;
        long delayMillis = Math.max(0L, taskState.runningTime - taskState.stagingTime);
        Timer.builder(TRIGGER_DELAY).tag("job.name", jobName).register(meterRegistry).record(delayMillis, TimeUnit.MILLISECONDS);
    }
    
    private void resetForNextGeneration(final TaskState taskState) {
        taskState.terminalState = null;
        taskState.terminalExecutionType = null;
        taskState.terminalTime = null;
        taskState.stagingTime = null;
        taskState.stagingExecutionType = null;
        taskState.runningTime = null;
        taskState.runningExecutionType = null;
        taskState.triggerDelayRecorded = false;
    }
    
    private ExecutorStats createExecutorStats(final String jobName, final long updatedTime) {
        ExecutorStats result = new ExecutorStats(updatedTime);
        // Micrometer only holds the state object of a gauge weakly by default, so the gauges keep it, and an evicted job removes its meters.
        result.gaugeIds.add(Gauge.builder(EXECUTOR_ACTIVE, result, stats -> stats.active.doubleValue()).tag("job.name", jobName).strongReference(true).register(meterRegistry).getId());
        result.gaugeIds.add(Gauge.builder(EXECUTOR_POOL, result, stats -> stats.pool.doubleValue()).tag("job.name", jobName).strongReference(true).register(meterRegistry).getId());
        result.gaugeIds.add(Gauge.builder(EXECUTOR_QUEUE, result, stats -> stats.queue.doubleValue()).tag("job.name", jobName).strongReference(true).register(meterRegistry).getId());
        return result;
    }
    
    private void evictEldestExecutorStatsIfFull(final String jobName) {
        if (!executorStats.containsKey(jobName) && executorStats.size() >= MAX_TRACKED_IDS) {
            Iterator<ExecutorStats> iterator = executorStats.values().iterator();
            if (iterator.hasNext()) {
                iterator.next().remove(meterRegistry);
                iterator.remove();
            }
        }
    }
    
    private void incrementStatus(final StatusKey statusKey) {
        ensureCapacity(statusCounts, statusKey);
        statusCounts.put(statusKey, statusCounts.getOrDefault(statusKey, 0.0D) + 1.0D);
        if (isUnexecuted(statusKey.state)) {
            ensureCapacity(unexecutedCounts, statusKey);
            unexecutedCounts.put(statusKey, unexecutedCounts.getOrDefault(statusKey, 0.0D) + 1.0D);
        }
    }
    
    private void decrementStatus(final StatusKey statusKey) {
        ensureCapacity(statusCounts, statusKey);
        statusCounts.put(statusKey, Math.max(0.0D, statusCounts.getOrDefault(statusKey, 0.0D) - 1.0D));
    }
    
    private void decrementUnexecuted(final StatusKey statusKey) {
        ensureCapacity(unexecutedCounts, statusKey);
        unexecutedCounts.put(statusKey, Math.max(0.0D, unexecutedCounts.getOrDefault(statusKey, 0.0D) - 1.0D));
    }
    
    private void rebuildStatusCounters() {
        for (Meter meter : meterRegistry.getMeters()) {
            if (STATUS.equals(meter.getId().getName()) || UNEXECUTED.equals(meter.getId().getName())) {
                meterRegistry.remove(meter);
            }
        }
        for (Map.Entry<StatusKey, Double> entry : statusCounts.entrySet()) {
            registerCounter(STATUS, entry.getKey(), entry.getValue());
        }
        for (Map.Entry<StatusKey, Double> entry : unexecutedCounts.entrySet()) {
            registerCounter(UNEXECUTED, entry.getKey(), entry.getValue());
        }
    }
    
    private void registerCounter(final String name, final StatusKey statusKey, final double count) {
        Counter counter = Counter.builder(name).tag("job.name", statusKey.jobName).tag("state", statusKey.state.name())
                .tag("execution.type", statusKey.executionType.name()).register(meterRegistry);
        if (count > 0.0D) {
            counter.increment(count);
        }
    }
    
    private StatusKey statusKey(final JobStatusTraceEvent event) {
        return new StatusKey(event.getJobName(), event.getState(), event.getExecutionType());
    }
    
    private void evictByIdleTime(final Map<String, Long> cache) {
        long now = System.currentTimeMillis();
        cache.entrySet().removeIf(entry -> now - entry.getValue() > TRACKED_STATE_TTL_MILLISECONDS);
    }
    
    private void evictTaskStates() {
        long now = System.currentTimeMillis();
        taskStates.entrySet().removeIf(entry -> now - entry.getValue().updatedTime > TRACKED_STATE_TTL_MILLISECONDS);
    }
    
    private static void ensureCapacity(final Map<?, ?> map, final Object key) {
        if (!map.containsKey(key) && map.size() >= MAX_TRACKED_IDS) {
            Iterator<? extends Map.Entry<?, ?>> iterator = map.entrySet().iterator();
            if (iterator.hasNext()) {
                iterator.next();
                iterator.remove();
            }
        }
    }
    
    private static boolean isUnexecuted(final JobStatusTraceEvent.State state) {
        return JobStatusTraceEvent.State.TASK_ERROR == state || JobStatusTraceEvent.State.TASK_DROPPED == state
                || JobStatusTraceEvent.State.TASK_FAILED == state || JobStatusTraceEvent.State.TASK_LOST == state
                || JobStatusTraceEvent.State.TASK_KILLED == state || JobStatusTraceEvent.State.TASK_GONE == state
                || JobStatusTraceEvent.State.TASK_GONE_BY_OPERATOR == state || JobStatusTraceEvent.State.TASK_UNREACHABLE == state
                || JobStatusTraceEvent.State.TASK_UNKNOWN == state;
    }
    
    private static boolean isTerminalState(final JobStatusTraceEvent.State state) {
        return JobStatusTraceEvent.State.TASK_STAGING != state && JobStatusTraceEvent.State.TASK_RUNNING != state;
    }
    
    private static final class StartedExecution {
        
        private final String jobName;
        
        private final long startedTime;
        
        private StartedExecution(final String jobName, final long startedTime) {
            this.jobName = jobName;
            this.startedTime = startedTime;
        }
    }
    
    private final class JobStats {
        
        private final String jobName;
        
        private final Map<String, AtomicLong> gauges = new HashMap<>();
        
        private final List<Id> gaugeIds = new ArrayList<>();
        
        private final Set<String> exceptionNames = new HashSet<>();
        
        private long updatedTime;
        
        private JobStats(final String jobName) {
            this.jobName = jobName;
        }
        
        private AtomicLong gauge(final String name, final Tags tags) {
            String key = name + tags.stream().map(each -> each.getKey() + '=' + each.getValue()).collect(Collectors.joining(","));
            AtomicLong result = gauges.get(key);
            if (null == result) {
                result = new AtomicLong();
                gauges.put(key, result);
                // The gauge holds the value strongly, as the statistics are replaced after they are evicted, and the gauge has to be registered again then.
                gaugeIds.add(Gauge.builder(name, result, AtomicLong::doubleValue).tag(JOB_NAME, jobName).tags(tags).strongReference(true).register(meterRegistry).getId());
            }
            return result;
        }
        
        private String getExceptionTag(final String exceptionName) {
            if (exceptionNames.contains(exceptionName)) {
                return exceptionName;
            }
            if (exceptionNames.size() >= MAX_EXCEPTION_NAMES_PER_JOB) {
                return OTHER_EXCEPTION;
            }
            exceptionNames.add(exceptionName);
            return exceptionName;
        }
        
        private void remove() {
            gaugeIds.forEach(meterRegistry::remove);
            for (String each : exceptionNames) {
                Meter meter = meterRegistry.find(EXECUTION_FAILURES).tag(JOB_NAME, jobName).tag("exception", each).meter();
                if (null != meter) {
                    meterRegistry.remove(meter);
                }
            }
            Meter other = meterRegistry.find(EXECUTION_FAILURES).tag(JOB_NAME, jobName).tag("exception", OTHER_EXCEPTION).meter();
            if (null != other) {
                meterRegistry.remove(other);
            }
        }
    }
    
    private static final class StatusKey {
        
        private final String jobName;
        
        private final JobStatusTraceEvent.State state;
        
        private final ExecutionType executionType;
        
        private StatusKey(final String jobName, final JobStatusTraceEvent.State state, final ExecutionType executionType) {
            this.jobName = jobName;
            this.state = state;
            this.executionType = executionType;
        }
        
        @Override
        public boolean equals(final Object object) {
            if (this == object) {
                return true;
            }
            if (null == object || getClass() != object.getClass()) {
                return false;
            }
            StatusKey statusKey = (StatusKey) object;
            return Objects.equals(jobName, statusKey.jobName) && state == statusKey.state && executionType == statusKey.executionType;
        }
        
        @Override
        public int hashCode() {
            return Objects.hash(jobName, state, executionType);
        }
    }
    
    private static final class TaskState {
        
        private String jobName;
        
        private JobStatusTraceEvent.State terminalState;
        
        private ExecutionType terminalExecutionType;
        
        private Long terminalTime;
        
        private Long stagingTime;
        
        private ExecutionType stagingExecutionType;
        
        private Long runningTime;
        
        private ExecutionType runningExecutionType;
        
        private boolean triggerDelayRecorded;
        
        private long updatedTime;
        
        private TaskState(final long updatedTime) {
            this.updatedTime = updatedTime;
        }
    }
    
    private static final class ExecutorStats {
        
        private final AtomicInteger active = new AtomicInteger();
        
        private final AtomicInteger pool = new AtomicInteger();
        
        private final AtomicInteger queue = new AtomicInteger();
        
        private final List<Meter.Id> gaugeIds = new ArrayList<>(3);
        
        private long updatedTime;
        
        private ExecutorStats(final long updatedTime) {
            this.updatedTime = updatedTime;
        }
        
        private void remove(final MeterRegistry meterRegistry) {
            gaugeIds.forEach(meterRegistry::remove);
        }
    }
}
