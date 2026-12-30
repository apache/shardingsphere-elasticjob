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

package org.apache.shardingsphere.elasticjob.kernel.internal;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverService;
import org.apache.shardingsphere.elasticjob.kernel.internal.guarantee.GuaranteeService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.LiteJob;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

/**
 * Only ZooKeeper has a node for the parent of other nodes, such as {@code guarantee/started}.
 * The other registry centers do not report such a parent as existed, so the kernel must not rely on it.
 */
class RegistryCenterWithoutParentNodeTest {
    
    private static final String JOB_NAME = "test_parent_node_job";
    
    private final MemoryRegistryCenter regCenter = new MemoryRegistryCenter(new MemoryConfiguration(RegistryCenterWithoutParentNodeTest.class.getSimpleName()));
    
    @BeforeEach
    void setUp() {
        regCenter.init();
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 2).failover(true).monitorExecution(true).build());
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
        regCenter.remove("/" + JOB_NAME);
        regCenter.close();
    }
    
    @Test
    void assertDetectAndClearAllStartedAndCompletedItems() {
        GuaranteeService guaranteeService = new GuaranteeService(regCenter, JOB_NAME);
        guaranteeService.registerStart(Arrays.asList(0, 1));
        guaranteeService.registerComplete(Arrays.asList(0, 1));
        assertTrue(guaranteeService.isAllStarted());
        assertTrue(guaranteeService.isAllCompleted());
        guaranteeService.clearAllStartedInfo();
        guaranteeService.clearAllCompletedInfo();
        assertFalse(guaranteeService.isRegisterStartSuccess(Collections.singletonList(0)));
        assertFalse(guaranteeService.isRegisterCompleteSuccess(Collections.singletonList(0)));
        assertThat(guaranteeService.getStartedCount(), is(0));
        assertThat(guaranteeService.getCompletedCount(), is(0));
    }
    
    @Test
    void assertDistributeOnceListenersRunOnceInEveryRound() throws InterruptedException, ExecutionException, TimeoutException {
        OnceListener first = createOnceListener();
        OnceListener second = createOnceListener();
        Semaphore firstReadBack = new Semaphore(0);
        first.setGuaranteeService(createReportingGuaranteeService(firstReadBack));
        ExecutorService executorService = Executors.newFixedThreadPool(2);
        try {
            for (int round = 1; round <= 2; round++) {
                runSecondAfterFirstReadBack(executorService, firstReadBack,
                        () -> first.beforeJobExecuted(createShardingContexts(0)), () -> second.beforeJobExecuted(createShardingContexts(1)));
                assertThat(first.started.get() + second.started.get(), is(round));
                runSecondAfterFirstReadBack(executorService, firstReadBack,
                        () -> first.afterJobExecuted(createShardingContexts(0)), () -> second.afterJobExecuted(createShardingContexts(1)));
                assertThat(first.completed.get() + second.completed.get(), is(round));
            }
        } finally {
            executorService.shutdownNow();
        }
    }
    
    @Test
    void assertReleaseInstanceWhoseRegistrationIsClearedBeforeItIsReadBack() {
        OnceListener last = createOnceListener();
        OnceListener slow = createOnceListener();
        GuaranteeService slowGuaranteeService = spy(new GuaranteeService(regCenter, JOB_NAME));
        slow.setGuaranteeService(slowGuaranteeService);
        AtomicBoolean lastStarted = new AtomicBoolean();
        AtomicBoolean lastCompleted = new AtomicBoolean();
        // The other instance registers, runs the once method and clears the records before this one reads its own registration back
        doAnswer(invocation -> {
            if (lastStarted.compareAndSet(false, true)) {
                last.beforeJobExecuted(createShardingContexts(1));
            }
            return invocation.callRealMethod();
        }).when(slowGuaranteeService).isRegisterStartSuccess(any());
        doAnswer(invocation -> {
            if (lastCompleted.compareAndSet(false, true)) {
                last.afterJobExecuted(createShardingContexts(1));
            }
            return invocation.callRealMethod();
        }).when(slowGuaranteeService).isRegisterCompleteSuccess(any());
        slow.beforeJobExecuted(createShardingContexts(0));
        slow.afterJobExecuted(createShardingContexts(0));
        assertThat(last.started.get(), is(1));
        assertThat(last.completed.get(), is(1));
        assertThat(slow.started.get() + slow.completed.get(), is(0));
    }
    
    @Test
    void assertDoNotReleaseInstanceWhoseRegistrationIsNotWritten() {
        GuaranteeService previousRound = new GuaranteeService(regCenter, JOB_NAME);
        previousRound.registerStart(Arrays.asList(0, 1));
        previousRound.executeInLeaderForLastStarted(createOnceListener(), createShardingContexts(1));
        OnceListener failing = new OnceListener(500L);
        GuaranteeService failingGuaranteeService = spy(new GuaranteeService(regCenter, JOB_NAME));
        // A registry center which is not available ignores the write, while the records of the previous round are still there
        doReturn("lost_registration").when(failingGuaranteeService).registerStart(any());
        failing.setGuaranteeService(failingGuaranteeService);
        assertThrows(JobSystemException.class, () -> failing.beforeJobExecuted(createShardingContexts(0)));
    }
    
    @Test
    void assertTakeOverItemOfCrashedInstance() throws SchedulerException {
        Scheduler scheduler = mock(Scheduler.class);
        JobRegistry.getInstance().registerRegistryCenter(JOB_NAME, regCenter);
        JobRegistry.getInstance().registerJob(JOB_NAME, new JobScheduleController(scheduler, JobBuilder.newJob(LiteJob.class).withIdentity(JOB_NAME).build(), JOB_NAME));
        JobRegistry.getInstance().addJobInstance(JOB_NAME, new JobInstance("127.0.0.1@-@1", null, "127.0.0.1"));
        regCenter.persist("/" + JOB_NAME + "/sharding/1/running", "127.0.0.1@-@0");
        FailoverService failoverService = new FailoverService(regCenter, JOB_NAME);
        failoverService.setCrashedFailoverFlag(1, "127.0.0.1@-@0");
        failoverService.failoverIfNecessary();
        assertThat(regCenter.get("/" + JOB_NAME + "/sharding/1/failover"), is("127.0.0.1@-@1"));
        verify(scheduler).scheduleJob(any(JobDetail.class), anySet(), eq(true));
    }
    
    @Test
    void assertSetCrashedFailoverFlagKeepsItemTakenOverByOtherInstance() {
        regCenter.persist("/" + JOB_NAME + "/sharding/1/running", "127.0.0.1@-@2");
        new FailoverService(regCenter, JOB_NAME).setCrashedFailoverFlag(1, "127.0.0.1@-@0");
        assertNull(regCenter.get("/" + JOB_NAME + "/leader/failover/items/1"));
        assertThat(regCenter.get("/" + JOB_NAME + "/sharding/1/running"), is("127.0.0.1@-@2"));
    }
    
    @Test
    void assertRemoveRunningNodeOwnedByKeepsItemTakenOverByOtherInstance() {
        regCenter.persist("/" + JOB_NAME + "/sharding/1/running", "127.0.0.1@-@2");
        new FailoverService(regCenter, JOB_NAME).removeRunningNodeOwnedBy(1, "127.0.0.1@-@0");
        assertThat(regCenter.get("/" + JOB_NAME + "/sharding/1/running"), is("127.0.0.1@-@2"));
    }
    
    @Test
    void assertRemoveRunningNodeOwnedByCrashedInstance() {
        regCenter.persist("/" + JOB_NAME + "/sharding/1/running", "127.0.0.1@-@0");
        new FailoverService(regCenter, JOB_NAME).removeRunningNodeOwnedBy(1, "127.0.0.1@-@0");
        assertFalse(regCenter.isExisted("/" + JOB_NAME + "/sharding/1/running"));
    }
    
    @Test
    void assertTriggerAllInstancesReplacesTriggerNodesLeftOver() {
        regCenter.persist("/" + JOB_NAME + "/instances/127.0.0.1@-@1", "");
        regCenter.persist("/" + JOB_NAME + "/trigger/127.0.0.1@-@1", "left over");
        regCenter.persist("/" + JOB_NAME + "/trigger/127.0.0.2@-@2", "left over");
        new InstanceService(regCenter, JOB_NAME).triggerAllInstances();
        assertThat(regCenter.get("/" + JOB_NAME + "/trigger/127.0.0.1@-@1"), is(""));
        assertNull(regCenter.get("/" + JOB_NAME + "/trigger/127.0.0.2@-@2"));
    }
    
    private OnceListener createOnceListener() {
        OnceListener result = new OnceListener();
        result.setGuaranteeService(new GuaranteeService(regCenter, JOB_NAME));
        return result;
    }
    
    private GuaranteeService createReportingGuaranteeService(final Semaphore readBack) {
        GuaranteeService result = spy(new GuaranteeService(regCenter, JOB_NAME));
        Answer<Object> report = invocation -> {
            Object success = invocation.callRealMethod();
            if ((Boolean) success) {
                readBack.release();
            }
            return success;
        };
        doAnswer(report).when(result).isRegisterStartSuccess(any());
        doAnswer(report).when(result).isRegisterCompleteSuccess(any());
        return result;
    }
    
    private ShardingContexts createShardingContexts(final int item) {
        return new ShardingContexts("fake_task_id", JOB_NAME, 2, "", Collections.singletonMap(item, ""));
    }
    
    // The second instance starts after the first one has read its registration back, otherwise it may clear the registration before that.
    private void runSecondAfterFirstReadBack(final ExecutorService executorService, final Semaphore firstReadBack,
                                             final Runnable first, final Runnable second) throws InterruptedException, ExecutionException, TimeoutException {
        firstReadBack.drainPermits();
        CompletableFuture<Void> firstFuture = CompletableFuture.runAsync(first, executorService);
        assertTrue(firstReadBack.tryAcquire(10L, TimeUnit.SECONDS));
        CompletableFuture<Void> secondFuture = CompletableFuture.runAsync(second, executorService);
        CompletableFuture.allOf(firstFuture, secondFuture).get(30L, TimeUnit.SECONDS);
    }
    
    private static final class OnceListener extends AbstractDistributeOnceElasticJobListener {
        
        private final AtomicInteger started = new AtomicInteger();
        
        private final AtomicInteger completed = new AtomicInteger();
        
        private OnceListener() {
            this(10000L);
        }
        
        private OnceListener(final long timeoutMilliseconds) {
            super(timeoutMilliseconds, timeoutMilliseconds);
        }
        
        @Override
        public void doBeforeJobExecutedAtLastStarted(final ShardingContexts shardingContexts) {
            started.incrementAndGet();
        }
        
        @Override
        public void doAfterJobExecutedAtLastCompleted(final ShardingContexts shardingContexts) {
            completed.incrementAndGet();
        }
        
        @Override
        public String getType() {
            return "onceListener";
        }
    }
}
