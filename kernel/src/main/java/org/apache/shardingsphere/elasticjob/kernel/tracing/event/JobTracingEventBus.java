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

package org.apache.shardingsphere.elasticjob.kernel.tracing.event;

import com.google.common.eventbus.AsyncEventBus;
import com.google.common.eventbus.EventBus;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.concurrent.BasicThreadFactory;
import org.apache.shardingsphere.elasticjob.infra.annotation.HighFrequencyInvocation;
import org.apache.shardingsphere.elasticjob.infra.exception.ElasticJobPreconditions;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobShutdownHookPlugin;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.spi.tracing.exception.TracingConfigurationException;
import org.apache.shardingsphere.elasticjob.spi.tracing.listener.TracingListener;
import org.apache.shardingsphere.elasticjob.spi.tracing.listener.TracingListenerFactory;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobEvent;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Job tracing event bus.
 */
@Slf4j
public final class JobTracingEventBus {
    
    private static final long EXIT_TIMEOUT_SECONDS = 120L;
    
    // The numbers of the deliveries which are still to be done, by job name.
    private static final Map<String, Integer> PENDING_EVENTS = new ConcurrentHashMap<>();
    
    private static final Executor EXECUTOR;
    
    private final EventBus eventBus;
    
    private final Collection<TracingListener> listeners = new CopyOnWriteArrayList<>();
    
    // The events of a bus are of one job.
    private volatile String jobName;
    
    private volatile boolean isRegistered;
    
    private volatile boolean isRuntimeEventRegistered;
    
    static {
        EXECUTOR = createExecutor(Runtime.getRuntime().availableProcessors() * 2);
        Runtime.getRuntime().addShutdownHook(new Thread(JobTracingEventBus::awaitEventsOnExit, "job-event-shutdown"));
    }
    
    public JobTracingEventBus() {
        eventBus = null;
    }
    
    public JobTracingEventBus(final TracingConfiguration<?> tracingConfig) {
        this(null == tracingConfig ? Collections.emptyList() : Collections.singletonList(tracingConfig));
    }
    
    public JobTracingEventBus(final Collection<TracingConfiguration<?>> tracingConfigs) {
        Map<String, TracingConfiguration<?>> tracingConfigsByType = new LinkedHashMap<>(tracingConfigs.size(), 1);
        tracingConfigs.forEach(each -> tracingConfigsByType.putIfAbsent(each.getType(), each));
        eventBus = tracingConfigsByType.isEmpty() ? null : new AsyncEventBus(this::deliver);
        if (null != eventBus) {
            tracingConfigsByType.values().forEach(this::register);
        }
    }
    
    private static Executor createExecutor(final int threadSize) {
        ThreadPoolExecutor result = new ThreadPoolExecutor(threadSize, threadSize, 5L, TimeUnit.MINUTES,
                new LinkedBlockingQueue<>(), new BasicThreadFactory.Builder().namingPattern(String.join("-", "job-event", "%s")).daemon(true).build());
        result.allowCoreThreadTimeOut(true);
        return result;
    }
    
    private void deliver(final Runnable delivery) {
        String pendingJobName = jobName;
        PENDING_EVENTS.merge(pendingJobName, 1, Integer::sum);
        EXECUTOR.execute(() -> {
            try {
                delivery.run();
            } finally {
                PENDING_EVENTS.computeIfPresent(pendingJobName, (key, count) -> 1 == count ? null : count - 1);
            }
        });
    }
    
    /*
     * The JVM runs its shutdown hooks at the same time, and the running jobs post events until they end, so the thread pool is never shut down. Instead, this hook keeps the JVM alive until the
     * shutdown hooks of the job schedulers have ended, the traced executions are over and the posted events are delivered. An execution which is exiting the JVM is not waited for.
     */
    private static void awaitEventsOnExit() {
        try {
            JobShutdownHookPlugin.awaitShutdownHooks();
            long startNanos = System.nanoTime();
            // A scheduler which has been shut down by other means, such as a hook of the application, interrupts its executions without waiting for them.
            while ((ElasticJobExecutor.hasTracedExecutions() || hasPendingEvents()) && System.nanoTime() - startNanos < TimeUnit.SECONDS.toNanos(EXIT_TIMEOUT_SECONDS)) {
                TimeUnit.MILLISECONDS.sleep(10L);
            }
        } catch (final InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
    
    @SuppressWarnings("unchecked")
    private void register(final TracingConfiguration<?> tracingConfig) {
        try {
            ElasticJobPreconditions.checkNotNull(tracingConfig.getTracingStorageConfiguration(),
                    () -> new TracingConfigurationException(String.format("Can not find executor service handler type '%s'.", tracingConfig.getType())));
            TracingListener listener = TypedSPILoader.getService(TracingListenerFactory.class, tracingConfig.getType()).create(tracingConfig.getTracingStorageConfiguration().getStorage());
            eventBus.register(listener);
            listeners.add(listener);
            isRegistered = true;
            if (listener.isRuntimeEventListener()) {
                isRuntimeEventRegistered = true;
            }
        } catch (final TracingConfigurationException ex) {
            log.error("Elastic job: create tracing listener failure, error is: ", ex);
        }
    }
    
    /**
     * Judge whether posted events reach any listener.
     *
     * @return true if an event posted now is delivered to a listener
     */
    public boolean isEnabled() {
        return isRegistered;
    }
    
    /**
     * Judge whether a listener consumes the runtime events, so that the registry center is only read for them if it does.
     *
     * @return true if a runtime event posted now is consumed by a listener
     */
    public boolean isRuntimeEventsEnabled() {
        return isRuntimeEventRegistered && isEnabled();
    }
    
    /**
     * Judge whether some of the events, which any job of this JVM has posted, are not delivered to the listeners yet.
     *
     * @return true if an event is still to be delivered
     */
    public static boolean hasPendingEvents() {
        return !PENDING_EVENTS.isEmpty();
    }
    
    /**
     * Judge whether some of the events of a job are not delivered to the listeners yet.
     *
     * @param jobName job name
     * @return true if an event is still to be delivered
     */
    public static boolean hasPendingEvents(final String jobName) {
        return PENDING_EVENTS.containsKey(jobName);
    }
    
    /**
     * Close the listeners, once the scheduler of the job is shut down. A failure of a listener is only logged, so that it does not stop the shutdown.
     */
    public void close() {
        for (TracingListener each : listeners) {
            try {
                each.close();
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                log.warn("Elastic job: failed to close tracing listener '{}'.", each.getClass().getName(), ex);
            }
        }
    }
    
    /**
     * Post event.
     *
     * @param event job event
     */
    @HighFrequencyInvocation
    public void post(final JobEvent event) {
        if (isEnabled()) {
            jobName = event.getJobName();
            eventBus.post(event);
        }
    }
}
