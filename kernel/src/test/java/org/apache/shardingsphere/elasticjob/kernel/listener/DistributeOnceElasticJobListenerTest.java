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

package org.apache.shardingsphere.elasticjob.kernel.listener;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.common.collect.Sets;
import org.apache.shardingsphere.elasticjob.kernel.infra.time.TimeService;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.ElasticJobListenerCaller;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.TestDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.internal.guarantee.GuaranteeService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Timeout(value = 10000L, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class DistributeOnceElasticJobListenerTest {
    
    @Mock
    private GuaranteeService guaranteeService;
    
    @Mock
    private TimeService timeService;
    
    @Mock
    private ElasticJobListenerCaller elasticJobListenerCaller;
    
    private ShardingContexts shardingContexts;
    
    private TestDistributeOnceElasticJobListener distributeOnceElasticJobListener;
    
    @BeforeEach
    void setUp() {
        distributeOnceElasticJobListener = createDistributeOnceElasticJobListener(1L, 1L);
        Map<Integer, String> map = new HashMap<>(2, 1);
        map.put(0, "");
        map.put(1, "");
        shardingContexts = new ShardingContexts("fake_task_id", "test_job", 10, "", map);
    }
    
    @AfterEach
    void tearDown() {
        // drops the registry center connection state which a test has recorded
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    private TestDistributeOnceElasticJobListener createDistributeOnceElasticJobListener(final long startedTimeoutMilliseconds, final long completedTimeoutMilliseconds) {
        TestDistributeOnceElasticJobListener result = new TestDistributeOnceElasticJobListener(elasticJobListenerCaller, startedTimeoutMilliseconds, completedTimeoutMilliseconds);
        result.setGuaranteeService(guaranteeService);
        ReflectionUtils.setSuperclassFieldValue(result, "timeService", timeService);
        return result;
    }
    
    private static ShardingContexts createEmptyShardingContexts() {
        return new ShardingContexts("fake_task_id", "test_job", 10, "", Collections.<Integer, String>emptyMap());
    }
    
    @Test
    void assertNewWithZeroStartedTimeout() {
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> new TestDistributeOnceElasticJobListener(elasticJobListenerCaller, 0L, 1L));
        assertThat(actual.getMessage(), is("startedTimeoutMilliseconds must be positive, but was 0. Use Long.MAX_VALUE to wait without a time limit."));
    }
    
    @Test
    void assertNewWithNegativeStartedTimeout() {
        assertThrows(IllegalArgumentException.class, () -> new TestDistributeOnceElasticJobListener(elasticJobListenerCaller, -1L, 1L));
    }
    
    @Test
    void assertNewWithZeroCompletedTimeout() {
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> new TestDistributeOnceElasticJobListener(elasticJobListenerCaller, 1L, 0L));
        assertThat(actual.getMessage(), is("completedTimeoutMilliseconds must be positive, but was 0. Use Long.MAX_VALUE to wait without a time limit."));
    }
    
    @Test
    void assertNewWithNegativeCompletedTimeout() {
        assertThrows(IllegalArgumentException.class, () -> new TestDistributeOnceElasticJobListener(elasticJobListenerCaller, 1L, -1L));
    }
    
    @Test
    void assertNewWithoutTimeLimit() {
        assertDoesNotThrow(() -> new TestDistributeOnceElasticJobListener(elasticJobListenerCaller, Long.MAX_VALUE, Long.MAX_VALUE));
    }
    
    @Test
    void assertBeforeJobExecutedWithNoShardingItems() {
        distributeOnceElasticJobListener.beforeJobExecuted(createEmptyShardingContexts());
        verifyNoInteractions(guaranteeService);
    }
    
    @Test
    void assertAfterJobExecutedWithNoShardingItems() {
        distributeOnceElasticJobListener.afterJobExecuted(createEmptyShardingContexts());
        verifyNoInteractions(guaranteeService);
    }
    
    @Test
    void assertExecutionKeepsItsGuaranteeServiceWhenTheListenerIsBoundToAnotherJob() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllStarted()).thenReturn(true);
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllCompleted()).thenReturn(true);
        GuaranteeService otherGuaranteeService = mock(GuaranteeService.class);
        lenient().when(otherGuaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
        // The job is shut down while it runs, and the listener is bound to another job.
        distributeOnceElasticJobListener.setGuaranteeService(otherGuaranteeService);
        distributeOnceElasticJobListener.afterJobExecuted(shardingContexts);
        verify(guaranteeService).registerComplete(Sets.newHashSet(0, 1));
        verify(guaranteeService).executeInLeaderForLastCompleted(distributeOnceElasticJobListener, shardingContexts);
        verifyNoInteractions(otherGuaranteeService);
    }
    
    @Test
    void assertExecutionLooksUpTheClearedRegistrationWithItsOwnGuaranteeService() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllStarted()).thenReturn(true);
        // The completed registration is cleared before it is read back, so only the record of the job tells that it was written
        when(guaranteeService.registerComplete(Sets.newHashSet(0, 1))).thenReturn("registration_id");
        when(guaranteeService.isCompletedRegistrationCleared("registration_id")).thenReturn(true);
        when(guaranteeService.isAllCompleted()).thenReturn(true);
        GuaranteeService otherGuaranteeService = mock(GuaranteeService.class);
        distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
        distributeOnceElasticJobListener.setGuaranteeService(otherGuaranteeService);
        distributeOnceElasticJobListener.afterJobExecuted(shardingContexts);
        verify(guaranteeService).isCompletedRegistrationCleared("registration_id");
        verifyNoInteractions(otherGuaranteeService);
    }
    
    @Test
    void assertWaitingForClearedCompletedInfoUsesItsOwnGuaranteeService() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllStarted()).thenReturn(true);
        when(guaranteeService.registerComplete(Sets.newHashSet(0, 1))).thenReturn("registration_id");
        when(guaranteeService.isCompletedRegistrationCleared("registration_id")).thenReturn(true);
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(false);
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        GuaranteeService otherGuaranteeService = mock(GuaranteeService.class);
        lenient().when(otherGuaranteeService.isJobRootNodeExisted()).thenReturn(true);
        distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
        distributeOnceElasticJobListener.setGuaranteeService(otherGuaranteeService);
        distributeOnceElasticJobListener.afterJobExecuted(shardingContexts);
        verify(guaranteeService).isJobRootNodeExisted();
        verifyNoInteractions(otherGuaranteeService);
    }
    
    @Test
    void assertNextExecutionUsesTheGuaranteeServiceOfTheNewJob() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllStarted()).thenReturn(true);
        GuaranteeService otherGuaranteeService = mock(GuaranteeService.class);
        when(otherGuaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(otherGuaranteeService.isAllStarted()).thenReturn(true);
        distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
        distributeOnceElasticJobListener.setGuaranteeService(otherGuaranteeService);
        distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
        verify(otherGuaranteeService).executeInLeaderForLastStarted(distributeOnceElasticJobListener, shardingContexts);
    }
    
    @Test
    void assertBeforeJobExecutedWhenIsAllStarted() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllStarted()).thenReturn(true);
        distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
        verify(guaranteeService).registerStart(Sets.newHashSet(0, 1));
        verify(guaranteeService).executeInLeaderForLastStarted(distributeOnceElasticJobListener, shardingContexts);
    }
    
    @Test
    void assertBeforeJobExecutedWhenStartedInfoIsClearedBeforeWaiting() {
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true, false);
        when(guaranteeService.isAllStarted()).thenReturn(false);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(60000L, 60000L);
        listener.beforeJobExecuted(shardingContexts);
        verify(guaranteeService).registerStart(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).executeInLeaderForLastStarted(listener, shardingContexts);
        verify(guaranteeService, never()).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedKeepsWaitingUntilStartedInfoIsCleared() {
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true, true, true, false);
        when(guaranteeService.isAllStarted()).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L);
        distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
        verify(guaranteeService, times(5)).isRegisterStartSuccess(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedWhenIsNotAllStartedAndTimeout() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllStarted()).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        JobSystemException actual = assertThrows(JobSystemException.class, () -> distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts));
        assertThat(actual.getMessage(), is("Job timeout. timeout mills is 1."));
        verify(guaranteeService).registerStart(Sets.newHashSet(0, 1));
        verify(guaranteeService).clearAllStartedInfo();
        verify(guaranteeService, never()).executeInLeaderForLastStarted(distributeOnceElasticJobListener, shardingContexts);
    }
    
    @Test
    void assertBeforeJobExecutedTimeoutWhenRegisterStart() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        assertThrows(JobSystemException.class, () -> distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts));
        verify(guaranteeService).registerStart(Sets.newHashSet(0, 1));
        verify(guaranteeService).clearAllStartedInfo();
        verify(guaranteeService, never()).isAllStarted();
        verify(guaranteeService, never()).executeInLeaderForLastStarted(distributeOnceElasticJobListener, shardingContexts);
    }
    
    @Test
    void assertBeforeJobExecutedTimeoutIncludesTimeWaitingForRegisterStart() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(false, true);
        when(guaranteeService.isAllStarted()).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L, 59000L, 60000L);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(60000L, 60000L);
        assertThrows(JobSystemException.class, () -> listener.beforeJobExecuted(shardingContexts));
        verify(guaranteeService).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedStopsWaitingWhenInterrupted() throws InterruptedException {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllStarted()).thenReturn(false);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(60000L, 60000L);
        assertWaitingStopsWhenInterrupted(() -> listener.beforeJobExecuted(shardingContexts));
        verify(guaranteeService, never()).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedStopsWaitingForRegisterStartWhenInterrupted() throws InterruptedException {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(false);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(60000L, 60000L);
        assertWaitingStopsWhenInterrupted(() -> listener.beforeJobExecuted(shardingContexts));
        verify(guaranteeService, never()).isAllStarted();
        verify(guaranteeService, never()).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedWhenInterruptedBeforeWaiting() {
        Thread.currentThread().interrupt();
        try {
            distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verify(guaranteeService).registerStart(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).isRegisterStartSuccess(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedWarnsAtMostOncePerIntervalWhenWaitingLong() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(false, false, false, false, true);
        when(guaranteeService.isAllStarted()).thenReturn(true);
        when(guaranteeService.getStartedCount()).thenReturn(1);
        when(timeService.getCurrentMillis()).thenReturn(0L, 59999L, 60000L, 119999L, 185000L);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(600000L, 600000L);
        List<String> actual = collectWarnings(() -> listener.beforeJobExecuted(shardingContexts));
        assertThat(actual, is(Arrays.asList(
                "Job 'test_job' has been waiting 60000 ms in distributed once listener 'DISTRIBUTE' for all sharding items to be started, 1/10 sharding items started, timeout is 600000 ms.",
                "Job 'test_job' has been waiting 185000 ms in distributed once listener 'DISTRIBUTE' for all sharding items to be started, 1/10 sharding items started, timeout is 600000 ms.")));
        verify(guaranteeService).executeInLeaderForLastStarted(listener, shardingContexts);
    }
    
    @Test
    void assertBeforeJobExecutedWhenStartedInfoIsClearedBeforeRegistrationIsRead() {
        when(guaranteeService.isGuaranteeRootNodeExisted()).thenReturn(true);
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(false);
        when(guaranteeService.isAllStarted()).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
        verify(guaranteeService).registerStart(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).executeInLeaderForLastStarted(distributeOnceElasticJobListener, shardingContexts);
        verify(guaranteeService, never()).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedWaitsForRegistrationWhenConnectionChangedWhileRegistering() {
        doAnswer(invocation -> {
            reestablishRegistryCenterConnection();
            return null;
        }).when(guaranteeService).registerStart(Sets.newHashSet(0, 1));
        when(guaranteeService.isGuaranteeRootNodeExisted()).thenReturn(true);
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        assertThrows(JobSystemException.class, () -> distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts));
        verify(guaranteeService, never()).isAllStarted();
        verify(guaranteeService).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedKeepsWaitingWhenConnectionIsLost() {
        AtomicInteger reads = new AtomicInteger();
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenAnswer(invocation -> {
            if (0 == reads.getAndIncrement()) {
                return true;
            }
            JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
            return false;
        });
        when(guaranteeService.isAllStarted()).thenReturn(false);
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        assertThrows(JobSystemException.class, () -> distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts));
        verify(guaranteeService).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedReadsAgainWhenConnectionChangedWhileReading() {
        AtomicInteger reads = new AtomicInteger();
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenAnswer(invocation -> {
            int read = reads.getAndIncrement();
            if (1 == read) {
                reestablishRegistryCenterConnection();
            }
            return 0 == read;
        });
        when(guaranteeService.isAllStarted()).thenReturn(false);
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
        verify(guaranteeService, times(5)).isRegisterStartSuccess(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedKeepsWaitingWhenJobRootNodeCannotBeRead() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true, false);
        when(guaranteeService.isAllStarted()).thenReturn(false);
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        assertThrows(JobSystemException.class, () -> distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts));
        verify(guaranteeService).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedKeepsWaitingWhenStartedInfoIsFoundAgain() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(true, false, true);
        when(guaranteeService.isAllStarted()).thenReturn(false);
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        assertThrows(JobSystemException.class, () -> distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts));
        verify(guaranteeService).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedKeepsWaitingWhenRegistryCenterFails() {
        when(guaranteeService.isGuaranteeRootNodeExisted()).thenThrow(new RegException(new IllegalStateException("Session expired")));
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1)))
                .thenReturn(true).thenThrow(new RegException(new IllegalStateException("Session expired"))).thenReturn(false);
        when(guaranteeService.isAllStarted()).thenReturn(false);
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        distributeOnceElasticJobListener.beforeJobExecuted(shardingContexts);
        verify(guaranteeService, times(4)).isRegisterStartSuccess(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).clearAllStartedInfo();
    }
    
    @Test
    void assertBeforeJobExecutedWarnsWhenStartedCountCannotBeRead() {
        when(guaranteeService.isRegisterStartSuccess(Sets.newHashSet(0, 1))).thenReturn(false, true);
        when(guaranteeService.isAllStarted()).thenReturn(true);
        when(guaranteeService.getStartedCount()).thenThrow(new RegException(new IllegalStateException("Session expired")));
        when(timeService.getCurrentMillis()).thenReturn(0L, 60000L);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(600000L, 600000L);
        List<String> actual = collectWarnings(() -> listener.beforeJobExecuted(shardingContexts));
        assertThat(actual, is(Collections.singletonList(
                "Job 'test_job' has been waiting 60000 ms in distributed once listener 'DISTRIBUTE' for all sharding items to be started, unknown/10 sharding items started, timeout is 600000 ms.")));
        verify(guaranteeService).executeInLeaderForLastStarted(listener, shardingContexts);
    }
    
    @Test
    void assertAfterJobExecutedWhenIsAllCompleted() {
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllCompleted()).thenReturn(true);
        distributeOnceElasticJobListener.afterJobExecuted(shardingContexts);
        verify(guaranteeService).registerComplete(Sets.newHashSet(0, 1));
        verify(guaranteeService).executeInLeaderForLastCompleted(distributeOnceElasticJobListener, shardingContexts);
    }
    
    @Test
    void assertAfterJobExecutedWhenCompletedInfoIsClearedBeforeWaiting() {
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(true, false);
        when(guaranteeService.isAllCompleted()).thenReturn(false);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(60000L, 60000L);
        listener.afterJobExecuted(shardingContexts);
        verify(guaranteeService).registerComplete(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).executeInLeaderForLastCompleted(listener, shardingContexts);
        verify(guaranteeService, never()).clearAllCompletedInfo();
    }
    
    @Test
    void assertAfterJobExecutedKeepsWaitingUntilCompletedInfoIsCleared() {
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(true, true, true, false);
        when(guaranteeService.isAllCompleted()).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L);
        distributeOnceElasticJobListener.afterJobExecuted(shardingContexts);
        verify(guaranteeService, times(5)).isRegisterCompleteSuccess(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).clearAllCompletedInfo();
    }
    
    @Test
    void assertAfterJobExecutedWhenIsNotAllCompletedAndTimeout() {
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllCompleted()).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        JobSystemException actual = assertThrows(JobSystemException.class, () -> distributeOnceElasticJobListener.afterJobExecuted(shardingContexts));
        assertThat(actual.getMessage(), is("Job timeout. timeout mills is 1."));
        verify(guaranteeService).registerComplete(Sets.newHashSet(0, 1));
        verify(guaranteeService).clearAllCompletedInfo();
        verify(guaranteeService, never()).executeInLeaderForLastCompleted(distributeOnceElasticJobListener, shardingContexts);
    }
    
    @Test
    void assertAfterJobExecutedTimeoutWhenRegisterComplete() {
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        assertThrows(JobSystemException.class, () -> distributeOnceElasticJobListener.afterJobExecuted(shardingContexts));
        verify(guaranteeService).registerComplete(Sets.newHashSet(0, 1));
        verify(guaranteeService).clearAllCompletedInfo();
        verify(guaranteeService, never()).isAllCompleted();
        verify(guaranteeService, never()).executeInLeaderForLastCompleted(distributeOnceElasticJobListener, shardingContexts);
    }
    
    @Test
    void assertAfterJobExecutedTimeoutIncludesTimeWaitingForRegisterComplete() {
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(false, true);
        when(guaranteeService.isAllCompleted()).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L, 59000L, 60000L);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(60000L, 60000L);
        assertThrows(JobSystemException.class, () -> listener.afterJobExecuted(shardingContexts));
        verify(guaranteeService).clearAllCompletedInfo();
    }
    
    @Test
    void assertAfterJobExecutedStopsWaitingWhenInterrupted() throws InterruptedException {
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(true);
        when(guaranteeService.isAllCompleted()).thenReturn(false);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(60000L, 60000L);
        assertWaitingStopsWhenInterrupted(() -> listener.afterJobExecuted(shardingContexts));
        verify(guaranteeService, never()).clearAllCompletedInfo();
    }
    
    @Test
    void assertAfterJobExecutedStopsWaitingForRegisterCompleteWhenInterrupted() throws InterruptedException {
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(false);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(60000L, 60000L);
        assertWaitingStopsWhenInterrupted(() -> listener.afterJobExecuted(shardingContexts));
        verify(guaranteeService, never()).isAllCompleted();
        verify(guaranteeService, never()).clearAllCompletedInfo();
    }
    
    @Test
    void assertAfterJobExecutedWhenInterruptedBeforeWaiting() {
        Thread.currentThread().interrupt();
        try {
            distributeOnceElasticJobListener.afterJobExecuted(shardingContexts);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verify(guaranteeService).registerComplete(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).isRegisterCompleteSuccess(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).clearAllCompletedInfo();
    }
    
    @Test
    void assertAfterJobExecutedWarnsAtMostOncePerIntervalWhenWaitingLong() {
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(false, false, false, false, true);
        when(guaranteeService.isAllCompleted()).thenReturn(true);
        when(guaranteeService.getCompletedCount()).thenReturn(1);
        when(timeService.getCurrentMillis()).thenReturn(0L, 59999L, 60000L, 119999L, 185000L);
        TestDistributeOnceElasticJobListener listener = createDistributeOnceElasticJobListener(600000L, 600000L);
        List<String> actual = collectWarnings(() -> listener.afterJobExecuted(shardingContexts));
        assertThat(actual, is(Arrays.asList(
                "Job 'test_job' has been waiting 60000 ms in distributed once listener 'DISTRIBUTE' for all sharding items to be completed, 1/10 sharding items completed, timeout is 600000 ms.",
                "Job 'test_job' has been waiting 185000 ms in distributed once listener 'DISTRIBUTE' for all sharding items to be completed, 1/10 sharding items completed, timeout is 600000 ms.")));
        verify(guaranteeService).executeInLeaderForLastCompleted(listener, shardingContexts);
    }
    
    @Test
    void assertAfterJobExecutedWhenCompletedInfoIsClearedBeforeRegistrationIsRead() {
        when(guaranteeService.isGuaranteeRootNodeExisted()).thenReturn(true);
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenReturn(false);
        when(guaranteeService.isAllCompleted()).thenReturn(false);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        distributeOnceElasticJobListener.afterJobExecuted(shardingContexts);
        verify(guaranteeService).registerComplete(Sets.newHashSet(0, 1));
        verify(guaranteeService, never()).executeInLeaderForLastCompleted(distributeOnceElasticJobListener, shardingContexts);
        verify(guaranteeService, never()).clearAllCompletedInfo();
    }
    
    @Test
    void assertAfterJobExecutedKeepsWaitingWhenConnectionIsLost() {
        AtomicInteger reads = new AtomicInteger();
        when(guaranteeService.isRegisterCompleteSuccess(Sets.newHashSet(0, 1))).thenAnswer(invocation -> {
            if (0 == reads.getAndIncrement()) {
                return true;
            }
            JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
            return false;
        });
        when(guaranteeService.isAllCompleted()).thenReturn(false);
        when(guaranteeService.isJobRootNodeExisted()).thenReturn(true);
        when(timeService.getCurrentMillis()).thenReturn(0L, 2L);
        assertThrows(JobSystemException.class, () -> distributeOnceElasticJobListener.afterJobExecuted(shardingContexts));
        verify(guaranteeService).clearAllCompletedInfo();
    }
    
    private void reestablishRegistryCenterConnection() {
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job");
        JobRegistry.getInstance().beginRegistryCenterRestoration("test_job").run();
    }
    
    private void assertWaitingStopsWhenInterrupted(final Runnable waitingAction) throws InterruptedException {
        AtomicBoolean interruptStatusRestored = new AtomicBoolean();
        AtomicReference<Throwable> uncaughtException = new AtomicReference<>();
        Thread waitingThread = new Thread(() -> {
            waitingAction.run();
            interruptStatusRestored.set(Thread.currentThread().isInterrupted());
        });
        waitingThread.setDaemon(true);
        waitingThread.setUncaughtExceptionHandler((thread, ex) -> uncaughtException.set(ex));
        waitingThread.start();
        // The waiting loop reads the registration again, so it is waiting once the registration has been read twice. The state of the thread is not sampled,
        // as the sampling and the waits of the loop have the same interval, and can fall together each time.
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> countRegistrationReads() >= 2L);
        waitingThread.interrupt();
        waitingThread.join(5000L);
        assertFalse(waitingThread.isAlive());
        assertThat(uncaughtException.get(), is(nullValue()));
        assertTrue(interruptStatusRestored.get());
    }
    
    private long countRegistrationReads() {
        return mockingDetails(guaranteeService).getInvocations().stream().map(each -> each.getMethod().getName())
                .filter(each -> "isRegisterStartSuccess".equals(each) || "isRegisterCompleteSuccess".equals(each)).count();
    }
    
    private List<String> collectWarnings(final Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(AbstractDistributeOnceElasticJobListener.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().filter(each -> Level.WARN == each.getLevel()).map(ILoggingEvent::getFormattedMessage).collect(Collectors.toList());
    }
}
