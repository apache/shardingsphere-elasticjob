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
    void assertRepeatedCompletedExecutionIsCountedOnce() {
        JobExecutionEvent event = new JobExecutionEvent("host", "127.0.0.1", "same-task", "test_job", JobExecutionEvent.ExecutionSource.NORMAL_TRIGGER, 0);
        event.setCompleteTime(new Date(event.getStartTime().getTime() + 250L));
        event.setSuccess(true);
        listener.listen(event);
        listener.listen(event);
        assertThat(meterRegistry.find("elasticjob.job.executions").counter().count(), is(1.0));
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
    void assertEarlierTerminalReplacesLaterTerminal() {
        listener.listen(status("terminal-task", JobStatusTraceEvent.State.TASK_FINISHED, 300L));
        listener.listen(status("terminal-task", JobStatusTraceEvent.State.TASK_RUNNING, 250L));
        listener.listen(status("terminal-task", JobStatusTraceEvent.State.TASK_KILLED, 200L));
        assertThat(counter(JobStatusTraceEvent.State.TASK_FINISHED).count(), is(0.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_KILLED).count(), is(1.0));
        assertThat(counter(JobStatusTraceEvent.State.TASK_RUNNING).count(), is(0.0));
    }
    
    @Test
    void assertTerminalCorrectionDoesNotAffectOtherTasks() {
        listener.listen(status("task-a", JobStatusTraceEvent.State.TASK_RUNNING, 250L));
        listener.listen(status("task-b", JobStatusTraceEvent.State.TASK_RUNNING, 250L));
        listener.listen(status("task-a", JobStatusTraceEvent.State.TASK_FINISHED, 300L));
        listener.listen(status("task-a", JobStatusTraceEvent.State.TASK_KILLED, 200L));
        assertThat(counter(JobStatusTraceEvent.State.TASK_RUNNING).count(), is(1.0));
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
}
