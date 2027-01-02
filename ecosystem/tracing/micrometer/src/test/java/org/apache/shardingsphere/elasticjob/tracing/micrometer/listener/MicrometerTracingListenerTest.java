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
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutorEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobFailoverEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobMisfireEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobShardingEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStateEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MicrometerTracingListenerTest {
    
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    
    private final MicrometerTracingListener listener = new MicrometerTracingListener(meterRegistry);
    
    @Test
    void assertTerminalStatusCountsUnknown() {
        listener.listen(status("unknown-task", JobStatusTraceEvent.State.TASK_STAGING, 100L));
        listener.listen(status("unknown-task", JobStatusTraceEvent.State.TASK_UNKNOWN, 200L));
        assertThat(counter(JobStatusTraceEvent.State.TASK_UNKNOWN).count(), is(1.0));
        assertThat(meterRegistry.find("elasticjob.job.unexecuted").counter().count(), is(1.0));
    }
    
    @Test
    void assertDoNotCountStartedExecutionAsCompleted() {
        listener.listen(new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0));
        assertThat(meterRegistry.find("elasticjob.job.executions").counter(), nullValue());
    }
    
    @Test
    void assertListenExecutionEvent() {
        JobExecutionEvent event = new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        event.setCompleteTime(new Date(event.getStartTime().getTime() + 250L));
        event.setSuccess(true);
        listener.listen(event);
        assertThat(meterRegistry.find("elasticjob.job.executions").counter().count(), is(1.0));
        assertThat(meterRegistry.find("elasticjob.job.execution.duration").timer().count(), is(1L));
    }
    
    @Test
    void assertListenManuallyTriggeredExecutionEvent() {
        JobExecutionEvent event = new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.MANUAL_TRIGGER, 0);
        event.setCompleteTime(new Date(event.getStartTime().getTime() + 250L));
        event.setSuccess(true);
        listener.listen(event);
        assertThat(meterRegistry.find("elasticjob.job.executions").tag("source", "MANUAL_TRIGGER").counter().count(), is(1.0));
        assertThat(meterRegistry.find("elasticjob.job.execution.duration").tag("source", "MANUAL_TRIGGER").timer().count(), is(1L));
    }
    
    @Test
    void assertRepeatedCompletedExecutionIsCountedOnce() {
        JobExecutionEvent event = new JobExecutionEvent("host", "127.0.0.1", "same-task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        event.setCompleteTime(new Date(event.getStartTime().getTime() + 250L));
        event.setSuccess(true);
        listener.listen(event);
        listener.listen(event);
        assertThat(meterRegistry.find("elasticjob.job.executions").counter().count(), is(1.0));
    }
    
    @Test
    void assertRunningExecutionsFromStartToCompletion() {
        JobExecutionEvent first = new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        JobExecutionEvent second = new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 1);
        listener.listen(first);
        listener.listen(first);
        listener.listen(second);
        assertThat(runningGauge().value(), is(2.0));
        listener.listen(first.executionSuccess());
        assertThat(runningGauge().value(), is(1.0));
        listener.listen(first.executionSuccess());
        assertThat(runningGauge().value(), is(1.0));
        listener.listen(second.executionFailure("java.lang.IllegalStateException: failed"));
        assertThat(runningGauge().value(), is(0.0));
    }
    
    @Test
    void assertRunningExecutionsIsNeverNegativeAndIgnoresLateStart() {
        JobExecutionEvent withoutStart = new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        listener.listen(withoutStart.executionSuccess());
        assertThat(runningGauge().value(), is(0.0));
        listener.listen(withoutStart);
        assertThat(runningGauge().value(), is(0.0));
        JobExecutionEvent other = new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 1);
        listener.listen(other.executionSuccess());
        listener.listen(other.executionSuccess());
        assertThat(runningGauge().value(), is(0.0));
    }
    
    @Test
    void assertRunningExecutionsAreBounded() {
        for (int i = 0; i < 10005; i++) {
            listener.listen(new JobExecutionEvent("host", "127.0.0.1", "task" + i, "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0));
        }
        assertThat(runningGauge().value(), is(10000.0));
    }
    
    @Test
    void assertLastExecutionTimestamp() {
        JobExecutionEvent success = new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0).executionSuccess();
        JobExecutionEvent failure = new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 1).executionFailure("x");
        listener.listen(success);
        assertThat(meterRegistry.find("elasticjob.job.last.execution.timestamp").tag("job.name", "test_job").tag("result", "failure").gauge(), nullValue());
        listener.listen(failure);
        assertThat(meterRegistry.get("elasticjob.job.last.execution.timestamp").tag("job.name", "test_job").tag("result", "success").gauge().value(),
                is((double) (success.getCompleteTime().getTime() / 1000L)));
        assertThat(meterRegistry.get("elasticjob.job.last.execution.timestamp").tag("job.name", "test_job").tag("result", "failure").gauge().value(),
                is((double) (failure.getCompleteTime().getTime() / 1000L)));
        JobExecutionEvent older = new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 2).executionSuccess();
        older.setCompleteTime(new Date(1000L));
        listener.listen(older);
        assertThat(meterRegistry.get("elasticjob.job.last.execution.timestamp").tag("result", "success").gauge().value(), is((double) (success.getCompleteTime().getTime() / 1000L)));
    }
    
    @Test
    void assertExecutionFailuresUseExceptionClassNameOnly() {
        listener.listen(failure("a", "java.lang.IllegalStateException"));
        listener.listen(failure("b", "java.lang.IllegalStateException"));
        listener.listen(failure("c", "org.example.MyException$Inner"));
        listener.listen(failure("d", ""));
        listener.listen(failure("e", null));
        // The class name is never read from the failure cause: its first line comes from Throwable#toString and can be a message.
        JobExecutionEvent messageOnly = failure("f", null);
        messageOnly.setFailureCause("Password reset failed for user 42");
        listener.listen(messageOnly);
        assertThat(meterRegistry.get("elasticjob.job.execution.failures").tag("exception", "IllegalStateException").counter().count(), is(2.0));
        assertThat(meterRegistry.get("elasticjob.job.execution.failures").tag("exception", "MyException$Inner").counter().count(), is(1.0));
        assertThat(meterRegistry.get("elasticjob.job.execution.failures").tag("exception", "unknown").counter().count(), is(3.0));
        listener.listen(new JobExecutionEvent("host", "127.0.0.1", "ok", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0).executionSuccess());
        assertThat(meterRegistry.find("elasticjob.job.execution.failures").counters().size(), is(3));
    }
    
    @Test
    void assertExecutionFailureExceptionNamesAreBoundedPerJob() {
        for (int i = 0; i < 30; i++) {
            listener.listen(failure("task" + i, "org.example.Exception" + i));
        }
        listener.listen(failure("again", "org.example.Exception0"));
        assertThat(meterRegistry.find("elasticjob.job.execution.failures").tag("job.name", "test_job").counters().size(), is(21));
        assertThat(meterRegistry.get("elasticjob.job.execution.failures").tag("exception", "other").counter().count(), is(10.0));
        assertThat(meterRegistry.get("elasticjob.job.execution.failures").tag("exception", "Exception0").counter().count(), is(2.0));
        JobExecutionEvent otherJob = new JobExecutionEvent("host", "127.0.0.1", "task", "other_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0).executionFailure("failure cause");
        otherJob.setFailureException("org.example.NewException");
        listener.listen(otherJob);
        assertThat(meterRegistry.get("elasticjob.job.execution.failures").tag("job.name", "other_job").tag("exception", "NewException").counter().count(), is(1.0));
    }
    
    @Test
    void assertMisfireAndFailoverCounters() {
        listener.listen(new JobMisfireEvent("test_job"));
        listener.listen(new JobMisfireEvent("test_job"));
        listener.listen(new JobFailoverEvent("test_job", 3));
        assertThat(meterRegistry.get("elasticjob.job.misfire").tag("job.name", "test_job").counter().count(), is(2.0));
        assertThat(meterRegistry.get("elasticjob.job.failover").tag("job.name", "test_job").counter().count(), is(3.0));
    }
    
    @Test
    void assertShardingCounterAndItemsGauge() {
        listener.listen(new JobShardingEvent("test_job", 2, false));
        assertThat(meterRegistry.get("elasticjob.job.sharding").tag("job.name", "test_job").counter().count(), is(0.0));
        assertThat(meterRegistry.get("elasticjob.job.sharding.items").tag("job.name", "test_job").gauge().value(), is(2.0));
        listener.listen(new JobShardingEvent("test_job", 5, true));
        assertThat(meterRegistry.get("elasticjob.job.sharding").tag("job.name", "test_job").counter().count(), is(1.0));
        assertThat(meterRegistry.get("elasticjob.job.sharding.items").tag("job.name", "test_job").gauge().value(), is(5.0));
    }
    
    @Test
    void assertInstancesAndPausedGauges() {
        listener.listen(new JobStateEvent("test_job", 3, false));
        assertThat(meterRegistry.get("elasticjob.job.instances").tag("job.name", "test_job").gauge().value(), is(3.0));
        assertThat(meterRegistry.get("elasticjob.job.paused").tag("job.name", "test_job").gauge().value(), is(0.0));
        listener.listen(new JobStateEvent("test_job", 2, true));
        assertThat(meterRegistry.get("elasticjob.job.instances").tag("job.name", "test_job").gauge().value(), is(2.0));
        assertThat(meterRegistry.get("elasticjob.job.paused").tag("job.name", "test_job").gauge().value(), is(1.0));
    }
    
    @Test
    void assertJobGaugesAreRegisteredAgainAfterEviction() {
        listener.listen(new JobStateEvent("test_job", 3, false));
        for (int i = 0; i < 10000; i++) {
            listener.listen(new JobStateEvent("job_" + i, 1, false));
        }
        assertThat(meterRegistry.find("elasticjob.job.instances").tag("job.name", "test_job").gauge(), nullValue());
        listener.listen(new JobStateEvent("test_job", 4, true));
        assertThat(meterRegistry.get("elasticjob.job.instances").tag("job.name", "test_job").gauge().value(), is(4.0));
        assertThat(meterRegistry.find("elasticjob.job.instances").gauges().size(), is(10000));
    }
    
    private JobExecutionEvent failure(final String taskId, final String failureException) {
        JobExecutionEvent result = new JobExecutionEvent("host", "127.0.0.1", taskId, "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0).executionFailure("failure cause");
        result.setFailureException(failureException);
        return result;
    }
    
    private Gauge runningGauge() {
        return meterRegistry.get("elasticjob.job.executions.running").tag("job.name", "test_job").gauge();
    }
    
    @Test
    void assertRepeatedStatusEventsAreCountedOncePerGeneration() {
        listener.listen(status("generation-task", JobStatusTraceEvent.State.TASK_STAGING, 100L));
        listener.listen(status("generation-task", JobStatusTraceEvent.State.TASK_RUNNING, 200L));
        listener.listen(status("generation-task", JobStatusTraceEvent.State.TASK_STAGING, 110L));
        listener.listen(status("generation-task", JobStatusTraceEvent.State.TASK_RUNNING, 210L));
        assertThat(counter(JobStatusTraceEvent.State.TASK_STAGING).count(), is(1.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_RUNNING).count(), is(1.0));
        assertThat(meterRegistry.find("elasticjob.job.trigger.delay").timer().count(), is(1L));
    }
    
    @Test
    void assertSameTaskIdCanStartNextGeneration() {
        listener.listen(status("reused-task", JobStatusTraceEvent.State.TASK_STAGING, 100L));
        listener.listen(status("reused-task", JobStatusTraceEvent.State.TASK_FINISHED, 300L));
        listener.listen(status("reused-task", JobStatusTraceEvent.State.TASK_STAGING, 400L));
        listener.listen(status("reused-task", JobStatusTraceEvent.State.TASK_RUNNING, 500L));
        assertThat(counter(JobStatusTraceEvent.State.TASK_STAGING).count(), is(2.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_FINISHED).count(), is(1.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_RUNNING).count(), is(1.0));
    }
    
    @Test
    void assertNextGenerationTerminalArrivingFirstIsCounted() {
        listener.listen(status("reused-task", JobStatusTraceEvent.State.TASK_FINISHED, 300L));
        // The terminal state of the next generation arrives before its staging and running states.
        listener.listen(status("reused-task", JobStatusTraceEvent.State.TASK_FINISHED, 600L));
        listener.listen(status("reused-task", JobStatusTraceEvent.State.TASK_STAGING, 400L));
        listener.listen(status("reused-task", JobStatusTraceEvent.State.TASK_RUNNING, 500L));
        assertThat(counter(JobStatusTraceEvent.State.TASK_FINISHED).count(), is(2.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_STAGING).count(), is(1.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_RUNNING).count(), is(1.0));
    }
    
    @Test
    void assertHistoricalStatusBeforeTerminalIsCounted() {
        listener.listen(status("history-task", JobStatusTraceEvent.State.TASK_FINISHED, 300L));
        listener.listen(status("history-task", JobStatusTraceEvent.State.TASK_RUNNING, 200L));
        listener.listen(status("history-task", JobStatusTraceEvent.State.TASK_STAGING, 100L));
        assertThat(counter(JobStatusTraceEvent.State.TASK_FINISHED).count(), is(1.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_RUNNING).count(), is(1.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_STAGING).count(), is(1.0));
        assertThat(meterRegistry.find("elasticjob.job.trigger.delay").timer().count(), is(1L));
    }
    
    @Test
    void assertEarlierTerminalIsCountedWithoutLoweringAnyCounter() {
        listener.listen(status("terminal-task", JobStatusTraceEvent.State.TASK_FINISHED, 300L));
        listener.listen(status("terminal-task", JobStatusTraceEvent.State.TASK_RUNNING, 250L));
        listener.listen(status("terminal-task", JobStatusTraceEvent.State.TASK_KILLED, 200L));
        // The counters are cumulative, so the correction adds the earlier terminal state, and nothing which was counted is taken back.
        assertThat(counter(JobStatusTraceEvent.State.TASK_FINISHED).count(), is(1.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_KILLED).count(), is(1.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_RUNNING).count(), is(1.0));
        assertThat(meterRegistry.find("elasticjob.job.unexecuted").counter().count(), is(1.0));
    }
    
    @Test
    void assertStatusCountersNeverDecrease() {
        double previous = 0.0D;
        JobStatusTraceEvent.State[] states = {
                JobStatusTraceEvent.State.TASK_STAGING, JobStatusTraceEvent.State.TASK_RUNNING, JobStatusTraceEvent.State.TASK_FINISHED,
                JobStatusTraceEvent.State.TASK_KILLED, JobStatusTraceEvent.State.TASK_STAGING, JobStatusTraceEvent.State.TASK_ERROR};
        long time = 500L;
        for (JobStatusTraceEvent.State each : states) {
            listener.listen(status("monotone-task", each, time));
            time -= 50L;
            double total = meterRegistry.find("elasticjob.job.status").counters().stream().mapToDouble(Counter::count).sum()
                    + meterRegistry.find("elasticjob.job.unexecuted").counters().stream().mapToDouble(Counter::count).sum();
            assertTrue(total >= previous);
            previous = total;
        }
    }
    
    @Test
    void assertTerminalCorrectionDoesNotAffectOtherTasks() {
        listener.listen(status("task-a", JobStatusTraceEvent.State.TASK_RUNNING, 250L));
        listener.listen(status("task-b", JobStatusTraceEvent.State.TASK_RUNNING, 250L));
        listener.listen(status("task-a", JobStatusTraceEvent.State.TASK_FINISHED, 300L));
        listener.listen(status("task-a", JobStatusTraceEvent.State.TASK_KILLED, 200L));
        assertThat(counter(JobStatusTraceEvent.State.TASK_RUNNING).count(), is(2.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_KILLED).count(), is(1.0));
    }
    
    @Test
    void assertTerminalStatusIgnoresLateStagingAndRunningEvents() {
        listener.listen(status("terminal-task", JobStatusTraceEvent.State.TASK_FINISHED, 300L));
        listener.listen(status("terminal-task", JobStatusTraceEvent.State.TASK_STAGING, 300L));
        listener.listen(status("terminal-task", JobStatusTraceEvent.State.TASK_RUNNING, 300L));
        assertThat(counter(JobStatusTraceEvent.State.TASK_FINISHED).count(), is(1.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_STAGING), nullValue());
        assertThat(counter(JobStatusTraceEvent.State.TASK_RUNNING), nullValue());
    }
    
    @Test
    void assertConcurrentTerminalEventsAreCountedOnce() throws InterruptedException, ExecutionException {
        JobStatusTraceEvent finished = status("concurrent-task", JobStatusTraceEvent.State.TASK_FINISHED, 100L);
        ExecutorService executorService = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> futures = new ArrayList<>(100);
            for (int i = 0; i < 100; i++) {
                futures.add(executorService.submit(() -> listener.listen(finished)));
            }
            for (Future<?> each : futures) {
                each.get();
            }
        } finally {
            executorService.shutdownNow();
        }
        assertThat(counter(JobStatusTraceEvent.State.TASK_FINISHED).count(), is(1.0));
    }
    
    @Test
    void assertListenExecutorEvents() {
        listener.listen(new JobExecutorEvent("test_job", 2, 4, 3, 1));
        listener.listen(new JobExecutorEvent("test_job", 3, 5, 2, 2));
        Gauge active = meterRegistry.find("elasticjob.job.executor.active").gauge();
        Gauge pool = meterRegistry.find("elasticjob.job.executor.pool").gauge();
        Gauge queue = meterRegistry.find("elasticjob.job.executor.queue").gauge();
        assertThat(active.value(), is(3.0));
        assertThat(pool.value(), is(5.0));
        assertThat(queue.value(), is(2.0));
        assertThat(meterRegistry.find("elasticjob.job.executor.rejected").counter().count(), is(3.0));
    }
    
    @Test
    void assertEvictedExecutorGaugesAreRemovedAndRegisteredAgain() {
        listener.listen(new JobExecutorEvent("evicted_job", 1, 2, 3, 0));
        for (int i = 0; i < 10000; i++) {
            listener.listen(new JobExecutorEvent("other_job_" + i, 1, 1, 1, 0));
        }
        assertThat(meterRegistry.find("elasticjob.job.executor.active").tag("job.name", "evicted_job").gauge(), nullValue());
        listener.listen(new JobExecutorEvent("evicted_job", 7, 8, 9, 0));
        assertThat(meterRegistry.find("elasticjob.job.executor.active").tag("job.name", "evicted_job").gauge().value(), is(7.0));
        assertThat(meterRegistry.find("elasticjob.job.executor.queue").tag("job.name", "evicted_job").gauge().value(), is(9.0));
    }
    
    @Test
    void assertTrackedTaskStatesDoNotExceedLimit() throws ReflectiveOperationException {
        for (int i = 0; i < 10050; i++) {
            listener.listen(status("bounded-task-" + i, JobStatusTraceEvent.State.TASK_STAGING, 100L));
        }
        Field field = listener.getClass().getDeclaredField("taskStates");
        field.setAccessible(true);
        assertThat(((Map<?, ?>) field.get(listener)).size(), is(10000));
    }
    
    private JobStatusTraceEvent status(final String taskId, final JobStatusTraceEvent.State state, final long creationTime) {
        return new JobStatusTraceEvent("event-" + taskId + "-" + state + "-" + creationTime, "test_job", "", taskId, "host",
                ExecutionType.READY, "0", state, state.name(), new Date(creationTime));
    }
    
    private Counter counter(final JobStatusTraceEvent.State state) {
        return meterRegistry.find("elasticjob.job.status").tag("job.name", "test_job").tag("state", state.name())
                .tag("execution.type", ExecutionType.READY.name()).counter();
    }
    
    @Test
    void assertGaugesFollowTheListenerOfARecreatedJob() {
        listener.listen(new JobStateEvent("test_job", 3, false));
        listener.listen(new JobExecutorEvent("test_job", 1, 2, 3, 0));
        MicrometerTracingListener recreated = new MicrometerTracingListener(meterRegistry);
        recreated.listen(new JobStateEvent("test_job", 5, true));
        recreated.listen(new JobExecutorEvent("test_job", 7, 8, 9, 0));
        // The replaced listener does not take the gauges back.
        listener.listen(new JobStateEvent("test_job", 3, false));
        listener.listen(new JobExecutorEvent("test_job", 1, 2, 3, 0));
        assertThat(gaugeValue("elasticjob.job.instances"), is(5.0));
        assertThat(gaugeValue("elasticjob.job.executor.active"), is(7.0));
    }
    
    @Test
    void assertRunningGaugeOfARecreatedJob() {
        listener.listen(new JobExecutionEvent("host", "127.0.0.1", "task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0));
        MicrometerTracingListener recreated = new MicrometerTracingListener(meterRegistry);
        JobExecutionEvent start = new JobExecutionEvent("host", "127.0.0.1", "task2", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        recreated.listen(start);
        recreated.listen(start.executionSuccess());
        assertThat(gaugeValue("elasticjob.job.executions.running"), is(0.0));
    }
    
    @Test
    void assertCloseRemovesGaugesWhichAreNotRegisteredAgain() {
        listener.listen(new JobStateEvent("test_job", 3, false));
        listener.listen(new JobExecutorEvent("test_job", 1, 2, 3, 0));
        listener.close();
        listener.listen(new JobStateEvent("test_job", 3, false));
        listener.listen(new JobExecutorEvent("test_job", 1, 2, 3, 0));
        assertThat(meterRegistry.find("elasticjob.job.instances").gauge(), nullValue());
        assertThat(meterRegistry.find("elasticjob.job.executor.active").gauge(), nullValue());
    }
    
    @Test
    void assertCloseKeepsGaugesOfLaterListener() {
        listener.listen(new JobStateEvent("test_job", 3, false));
        MicrometerTracingListener recreated = new MicrometerTracingListener(meterRegistry);
        recreated.listen(new JobStateEvent("test_job", 5, false));
        listener.close();
        assertThat(gaugeValue("elasticjob.job.instances"), is(5.0));
    }
    
    @Test
    void assertGaugesAreRegisteredAgainAfterLaterListenerIsClosed() {
        listener.listen(new JobStateEvent("test_job", 3, false));
        MicrometerTracingListener failed = new MicrometerTracingListener(meterRegistry);
        failed.listen(new JobStateEvent("test_job", 5, false));
        failed.close();
        listener.listen(new JobStateEvent("test_job", 4, false));
        assertThat(gaugeValue("elasticjob.job.instances"), is(4.0));
        listener.close();
        assertThat(meterRegistry.find("elasticjob.job.instances").gauge(), nullValue());
    }
    
    private double gaugeValue(final String name) {
        return meterRegistry.get(name).tag("job.name", "test_job").gauge().value();
    }
}
