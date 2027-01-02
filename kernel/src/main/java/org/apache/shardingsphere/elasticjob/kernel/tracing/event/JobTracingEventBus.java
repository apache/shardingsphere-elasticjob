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
import com.google.common.util.concurrent.MoreExecutors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.concurrent.BasicThreadFactory;
import org.apache.shardingsphere.elasticjob.infra.annotation.HighFrequencyInvocation;
import org.apache.shardingsphere.elasticjob.infra.exception.ElasticJobPreconditions;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Job tracing event bus.
 */
@Slf4j
public final class JobTracingEventBus {
    
    private static final ExecutorService EXECUTOR_SERVICE;
    
    private final EventBus eventBus;
    
    private final Collection<TracingListener> listeners = new CopyOnWriteArrayList<>();
    
    private volatile boolean isRegistered;
    
    private volatile boolean isRuntimeEventRegistered;
    
    static {
        EXECUTOR_SERVICE = createExecutorService(Runtime.getRuntime().availableProcessors() * 2);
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
        eventBus = tracingConfigsByType.isEmpty() ? null : new AsyncEventBus(EXECUTOR_SERVICE);
        if (null != eventBus) {
            tracingConfigsByType.values().forEach(this::register);
        }
    }
    
    private static ExecutorService createExecutorService(final int threadSize) {
        ThreadPoolExecutor threadPoolExecutor = new ThreadPoolExecutor(threadSize, threadSize, 5L, TimeUnit.MINUTES,
                new LinkedBlockingQueue<>(), new BasicThreadFactory.Builder().namingPattern(String.join("-", "job-event", "%s")).build());
        threadPoolExecutor.allowCoreThreadTimeOut(true);
        return MoreExecutors.listeningDecorator(MoreExecutors.getExitingExecutorService(threadPoolExecutor));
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
        return isRegistered && !EXECUTOR_SERVICE.isShutdown();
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
            eventBus.post(event);
        }
    }
}
