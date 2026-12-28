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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.fixture.executor.ClassedFooJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// A scheduler which another one of the same job has replaced has its own executor, whose sharding items may still be running.
@ExtendWith(MockitoExtension.class)
class ElasticJobExecutorReplacementTest {
    
    private final CountDownLatch started = new CountDownLatch(2);
    
    private final CountDownLatch released = new CountDownLatch(1);
    
    private final CountDownLatch interrupted = new CountDownLatch(2);
    
    @Mock
    private FooJob fooJob;
    
    @Mock
    private JobFacade jobFacade;
    
    @Mock
    private ClassedFooJobExecutor jobItemExecutor;
    
    private ElasticJobExecutor replacedExecutor;
    
    private ElasticJobExecutor newerExecutor;
    
    @BeforeEach
    void setUp() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("replacement_job", 2).cron("0/1 * * * * ?").build();
        when(jobFacade.loadJobConfiguration(true)).thenReturn(jobConfig);
        replacedExecutor = new ElasticJobExecutor(fooJob, jobConfig, jobFacade);
        ReflectionUtils.setFieldValue(replacedExecutor, "jobItemExecutor", jobItemExecutor);
        newerExecutor = new ElasticJobExecutor(fooJob, jobConfig, jobFacade);
        Map<Integer, String> items = new HashMap<>();
        items.put(0, "A");
        items.put(1, "B");
        lenient().when(jobFacade.getShardingContexts()).thenReturn(new ShardingContexts(
                "replacement_job@-@0,1@-@READY@-@" + new JobInstance("127.0.0.1@-@1").getJobInstanceId(), "replacement_job", 2, "", items));
        lenient().when(jobFacade.registerRunningNode(anyInt(), any())).thenReturn(true);
        lenient().doAnswer(invocation -> {
            started.countDown();
            try {
                released.await();
            } catch (final InterruptedException ignored) {
                interrupted.countDown();
            }
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
    }
    
    @Test
    @Timeout(30)
    void assertNewerExecutorSeesAndInterruptsShardingItemsOfReplacedOne() throws InterruptedException {
        Thread executingThread = new Thread(replacedExecutor::execute);
        executingThread.start();
        try {
            assertTrue(started.await(10L, TimeUnit.SECONDS));
            assertTrue(newerExecutor.isProcessingItems(Collections.emptySet()));
            assertThat(newerExecutor.getProcessingItems(), containsInAnyOrder(0, 1));
            newerExecutor.interruptRunningItems();
            assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        } finally {
            released.countDown();
        }
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(newerExecutor.isProcessingItems(Collections.emptySet()));
        assertTrue(newerExecutor.getProcessingItems().isEmpty());
    }
    
    // The graceful shutdown of the newer scheduler lists the items which are being processed, and no item may start afterwards.
    @Test
    @Timeout(30)
    void assertNoItemOfReplacedExecutorStartsAfterSnapshotWhichDidNotListIt() throws InterruptedException {
        CountDownLatch inListener = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        doAnswer(invocation -> {
            inListener.countDown();
            go.await();
            return null;
        }).when(jobFacade).beforeJobExecuted(any());
        released.countDown();
        Thread executingThread = new Thread(replacedExecutor::execute);
        executingThread.start();
        assertTrue(inListener.await(10L, TimeUnit.SECONDS));
        assertTrue(newerExecutor.getProcessingItems().isEmpty());
        go.countDown();
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
        verify(jobItemExecutor, never()).process(any(), any(), any(), any());
    }
    
    // An execution which was fired before its scheduler was replaced may begin after the executor has been closed as idle.
    @Test
    @Timeout(30)
    void assertExecutionWhichBeginsAfterReplacedExecutorIsClosedRunsItsItems() {
        released.countDown();
        replacedExecutor.retire();
        replacedExecutor.execute();
        verify(jobItemExecutor, times(2)).process(any(), any(), any(), any());
        assertFalse(newerExecutor.hasRetiredExecutions());
    }
    
    @Test
    @Timeout(30)
    void assertShutdownStopsExecutionOfReplacedExecutor() throws InterruptedException {
        Thread executingThread = new Thread(replacedExecutor::execute);
        executingThread.start();
        try {
            assertTrue(started.await(10L, TimeUnit.SECONDS));
            replacedExecutor.retire();
            assertTrue(newerExecutor.hasRetiredExecutions());
            assertThat(interrupted.getCount(), is(2L));
            newerExecutor.shutdown();
            assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        } finally {
            released.countDown();
        }
        executingThread.join(TimeUnit.SECONDS.toMillis(10L));
        // The interrupted execution does not wait for the threads of its sharding items, which return on their own.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !newerExecutor.hasRetiredExecutions());
    }
}
