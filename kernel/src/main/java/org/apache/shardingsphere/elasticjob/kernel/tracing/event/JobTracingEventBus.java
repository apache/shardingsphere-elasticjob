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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Job tracing event bus.
 */
@Slf4j
public final class JobTracingEventBus {
    
    private static final long EXIT_TIMEOUT_SECONDS = 120L;
    
    private static final AtomicInteger PENDING_EVENTS = new AtomicInteger();
    
    private static final Executor EXECUTOR;
    
    private static volatile boolean hasListener;
    
    private final EventBus eventBus;
    
    private final Collection<TracingListener> listeners = new CopyOnWriteArrayList<>();
    
    private final AtomicInteger pendingEventsOfBus = new AtomicInteger();
    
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
    
    private void deliver(final Runnable delivery) {
        pendingEventsOfBus.incrementAndGet();
        EXECUTOR.execute(() -> {
            try {
                delivery.run();
            } finally {
                pendingEventsOfBus.decrementAndGet();
            }
        });
    }
    
    private static Executor createExecutor(final int threadSize) {
        ThreadPoolExecutor result = new ThreadPoolExecutor(threadSize, threadSize, 5L, TimeUnit.MINUTES,
                new LinkedBlockingQueue<>(), new BasicThreadFactory.Builder().namingPattern(String.join("-", "job-event", "%s")).daemon(true).build()) {
            
            @Override
            public void execute(final Runnable command) {
                PENDING_EVENTS.incrementAndGet();
                super.execute(command);
            }
            
            @Override
            protected void afterExecute(final Runnable command, final Throwable cause) {
                PENDING_EVENTS.decrementAndGet();
            }
        };
        result.allowCoreThreadTimeOut(true);
        return result;
    }
    
    /*
     * The JVM runs its shutdown hooks at the same time, and the running jobs post events until they end, so the thread pool is never shut down. Instead, this hook keeps the JVM alive until the job
     * schedulers are shut down by their hooks, the executions are over and the posted events are delivered. The wait for the schedulers adds nothing to the time of the exit, as the JVM waits for
     * their hooks anyway.
     */
    private static void awaitEventsOnExit() {
        if (!hasListener) {
            return;
        }
        try {
            JobShutdownHookPlugin.awaitShutdownHooks();
            long startNanos = System.nanoTime();
            // A scheduler which another hook shuts down, such as the closing of an application context, interrupts its executions without waiting for them.
            while ((ElasticJobExecutor.hasActiveExecutions() || 0 != PENDING_EVENTS.get()) && System.nanoTime() - startNanos < TimeUnit.SECONDS.toNanos(EXIT_TIMEOUT_SECONDS)) {
                TimeUnit.MILLISECONDS.sleep(10L);
            }
        } catch (final InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
    
    @SuppressWarnings("unchecked")
    private void register(final TracingConfiguration<?> tracingConfig) {
        try {
            if (null == tracingConfig.getTracingStorageConfiguration()) {
                throw new TracingConfigurationException(String.format("Can not find executor service handler type '%s'.", tracingConfig.getType()));
            }
            TracingListener listener = TypedSPILoader.getService(TracingListenerFactory.class, tracingConfig.getType()).create(tracingConfig.getTracingStorageConfiguration().getStorage());
            eventBus.register(listener);
            listeners.add(listener);
            isRegistered = true;
            hasListener = true;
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
     * Judge whether some of the posted events are not delivered to the listeners yet.
     *
     * @return true if an event is still to be delivered
     */
    public boolean hasPendingEvents() {
        return 0 != pendingEventsOfBus.get();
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
    public void post(final JobEvent event) {
        if (isEnabled()) {
            eventBus.post(event);
        }
    }
}
