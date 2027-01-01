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

package org.apache.shardingsphere.elasticjob.spi.tracing.listener;

import com.google.common.eventbus.AllowConcurrentEvents;
import com.google.common.eventbus.Subscribe;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutorEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobFailoverEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobMisfireEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobShardingEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStateEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;

/**
 * Tracing listener.
 */
public interface TracingListener {
    
    /**
     * Listen job execution event.
     *
     * @param jobExecutionEvent job execution event
     */
    @Subscribe
    @AllowConcurrentEvents
    void listen(JobExecutionEvent jobExecutionEvent);
    
    /**
     * Listen job status trace event.
     *
     * @param jobStatusTraceEvent job status trace event
     */
    @Subscribe
    @AllowConcurrentEvents
    void listen(JobStatusTraceEvent jobStatusTraceEvent);
    
    /**
     * Listen job executor event.
     *
     * @param jobExecutorEvent job executor event
     */
    @Subscribe
    @AllowConcurrentEvents
    default void listen(final JobExecutorEvent jobExecutorEvent) {
    }
    
    /**
     * Listen job misfire event.
     *
     * @param jobMisfireEvent job misfire event
     */
    @Subscribe
    @AllowConcurrentEvents
    default void listen(final JobMisfireEvent jobMisfireEvent) {
    }
    
    /**
     * Listen job failover event.
     *
     * @param jobFailoverEvent job failover event
     */
    @Subscribe
    @AllowConcurrentEvents
    default void listen(final JobFailoverEvent jobFailoverEvent) {
    }
    
    /**
     * Listen job sharding event.
     *
     * @param jobShardingEvent job sharding event
     */
    @Subscribe
    @AllowConcurrentEvents
    default void listen(final JobShardingEvent jobShardingEvent) {
    }
    
    /**
     * Listen job state event.
     *
     * @param jobStateEvent job state event
     */
    @Subscribe
    @AllowConcurrentEvents
    default void listen(final JobStateEvent jobStateEvent) {
    }
    
    /**
     * Judge whether this listener consumes the runtime events, which are the misfire, failover, sharding and job state events.
     *
     * <p>
     * Some runtime events are only built after reading the registry center, which is skipped if no listener consumes them.
     * </p>
     *
     * @return true if this listener consumes the runtime events
     */
    default boolean isRuntimeEventListener() {
        return false;
    }
    
    /**
     * Release what the listener holds for the job, which is not run by its scheduler any more.
     *
     * <p>
     * Events which were posted before may still be delivered to the listener afterwards.
     * </p>
     */
    default void close() {
    }
}
