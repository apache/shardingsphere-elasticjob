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

package org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.listener;

import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.config.TracingStorageFixture;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.listener.TracingListener;
import org.apache.shardingsphere.elasticjob.spi.tracing.listener.TracingListenerFactory;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Factory of a listener which does not write a status trace event until it is released.
 */
public final class BlockingTracingListenerFixtureFactory implements TracingListenerFactory<TracingStorageFixture> {
    
    // Replaced with a new latch by a test which has released it.
    public static final AtomicReference<CountDownLatch> RELEASE = new AtomicReference<>(new CountDownLatch(1));
    
    @Override
    public TracingListener create(final TracingStorageFixture storage) {
        return new TracingListener() {
            
            @Override
            public void listen(final JobExecutionEvent jobExecutionEvent) {
            }
            
            @Override
            public void listen(final JobStatusTraceEvent jobStatusTraceEvent) {
                Uninterruptibles.awaitUninterruptibly(RELEASE.get(), 60L, TimeUnit.SECONDS);
            }
        };
    }
    
    @Override
    public String getType() {
        return "BLOCK";
    }
}
