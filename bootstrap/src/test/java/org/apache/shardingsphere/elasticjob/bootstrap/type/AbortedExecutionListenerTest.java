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

package org.apache.shardingsphere.elasticjob.bootstrap.type;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;

class AbortedExecutionListenerTest {
    
    private final List<String> records = new CopyOnWriteArrayList<>();
    
    private MemoryRegistryCenter regCenter;
    
    private OneOffJobBootstrap bootstrap;
    
    @BeforeEach
    void setUp() {
        regCenter = new MemoryRegistryCenter(new MemoryConfiguration("aborted-execution-listener-" + System.nanoTime()));
        regCenter.init();
    }
    
    @AfterEach
    void tearDown() {
        bootstrap.shutdown();
        regCenter.close();
    }
    
    @Test
    void assertListenerWhichHasBeenCalledBeforeJobIsCalledAfterItWhenErrorHandlerStopsExecution() {
        start(shardingContext -> records.add("job"), new RecordingListener("failing", 1, true), new RecordingListener("second", 2, false));
        bootstrap.execute();
        awaitRecords("failing.before", "second.before", "second.after");
    }
    
    @Test
    void assertListenersAreCalledAfterJobWhenErrorHandlerStopsExecutionOfFailedJob() {
        SimpleJob job = shardingContext -> {
            records.add("job");
            throw new IllegalStateException("job failed");
        };
        start(job, new RecordingListener("first", 1, false), new RecordingListener("second", 2, false));
        bootstrap.execute();
        awaitRecords("first.before", "second.before", "job", "first.after", "second.after");
    }
    
    @Test
    void assertDistributeOnceListenerCompletesEveryRoundWhenErrorHandlerStopsExecution() {
        start(shardingContext -> records.add("job"), new RecordingDistributeOnceListener(records), new RecordingListener("failing", 2, true));
        bootstrap.execute();
        awaitRecords("once.before", "failing.before", "once.after");
        bootstrap.execute();
        awaitRecords("once.before", "failing.before", "once.after", "once.before", "failing.before", "once.after");
    }
    
    private void start(final SimpleJob job, final ElasticJobListener first, final ElasticJobListener second) {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("aborted_execution_listener_job", 1).jobErrorHandlerType("THROW")
                .jobListenerTypes(first.getType().toString(), second.getType().toString()).build();
        bootstrap = new OneOffJobBootstrap(regCenter, job, jobConfig, Arrays.asList(first, second));
    }
    
    private void awaitRecords(final String... expected) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> records.size() >= expected.length);
        assertThat(records, contains(expected));
    }
    
    private final class RecordingListener implements ElasticJobListener {
        
        private final String type;
        
        private final int order;
        
        private final boolean failBefore;
        
        private RecordingListener(final String type, final int order, final boolean failBefore) {
            this.type = type;
            this.order = order;
            this.failBefore = failBefore;
        }
        
        @Override
        public void beforeJobExecuted(final ShardingContexts shardingContexts) {
            records.add(type + ".before");
            if (failBefore) {
                throw new IllegalStateException(type + " failed");
            }
        }
        
        @Override
        public void afterJobExecuted(final ShardingContexts shardingContexts) {
            records.add(type + ".after");
        }
        
        @Override
        public int order() {
            return order;
        }
        
        @Override
        public String getType() {
            return type;
        }
    }
    
    private static final class RecordingDistributeOnceListener extends AbstractDistributeOnceElasticJobListener {
        
        private final List<String> records;
        
        private RecordingDistributeOnceListener(final List<String> records) {
            super(30_000L, 30_000L);
            this.records = records;
        }
        
        @Override
        public void doBeforeJobExecutedAtLastStarted(final ShardingContexts shardingContexts) {
            records.add("once.before");
        }
        
        @Override
        public void doAfterJobExecutedAtLastCompleted(final ShardingContexts shardingContexts) {
            records.add("once.after");
        }
        
        @Override
        public int order() {
            return 1;
        }
        
        @Override
        public String getType() {
            return "once";
        }
    }
}
