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

package org.apache.shardingsphere.elasticjob.kernel.internal.schedule;

import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import org.mockito.ArgumentCaptor;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

@Timeout(60)
class LeftRegistryCenterCleanupTest {
    
    private final String jobName = "cleanup_job_" + UUID.randomUUID();
    
    private final String jobInstanceId = new JobInstance().getJobInstanceId();
    
    private final String instancePath = "/" + jobName + "/instances/" + jobInstanceId;
    
    private final String leaderPath = "/" + jobName + "/leader/election/instance";
    
    private final ElasticJobExecutor executor = mock(ElasticJobExecutor.class);
    
    private MemoryRegistryCenter left;
    
    private MemoryRegistryCenter used;
    
    @BeforeEach
    void setUp() {
        left = spy(createRegistryCenter("left_" + jobName));
        used = spy(createRegistryCenter("used_" + jobName));
        left.persist("/" + jobName, "");
        left.persist("/" + jobName + "/config", "config");
        left.persist(instancePath, "");
        left.persist(leaderPath, jobInstanceId);
        JobRegistry.getInstance().registerRegistryCenter(jobName, used);
        JobRegistry.getInstance().registerJob(jobName, mock(JobScheduleController.class));
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown(jobName);
        left.close();
        used.close();
    }
    
    @Test
    void assertTriedAgainAfterFailureOfRegistryCenter() {
        doThrow(new IllegalStateException("The registry center fails.")).doCallRealMethod().when(left).compareAndSet(anyString(), any(), anyString());
        createCleanup().run();
        assertRemoved();
    }
    
    // The calls of an unreachable registry center may do nothing without failing.
    @Test
    void assertTriedAgainWhenRemovalDoesNothing() {
        AtomicInteger removals = new AtomicInteger();
        doAnswer(invocation -> 1 == removals.incrementAndGet() ? false : invocation.callRealMethod()).when(left).removeIfEquals(instancePath, "");
        createCleanup().run();
        assertRemoved();
    }
    
    @Test
    void assertNothingIsRemovedBeforeUsedRegistryCenterAnswers() {
        AtomicInteger reads = new AtomicInteger();
        doAnswer(invocation -> {
            if (1 == reads.incrementAndGet()) {
                assertTrue(left.isExisted(instancePath));
                return null;
            }
            return invocation.callRealMethod();
        }).when(used).getDirectly(anyString());
        createCleanup().run();
        assertRemoved();
    }
    
    @Test
    void assertWaitsForStartingScheduler() {
        JobScheduleController controller = JobRegistry.getInstance().getJobScheduleController(jobName);
        doReturn(true, false).when(controller).isStarting();
        createCleanup().run();
        assertRemoved();
        verify(used).persist(anyString(), anyString());
    }
    
    @Test
    void assertNothingIsWrittenWhenJobIsRemovedFromLeftRegistryCenter() {
        left.persist("/another_job", "");
        left.remove("/" + jobName);
        createCleanup().run();
        assertFalse(left.isExisted("/" + jobName));
    }
    
    @Test
    void assertItemsFoundLaterAreAddedToGracefulShutdownNodeOfEarlierRound() {
        String path = "/" + jobName + "/graceful-shutdown/" + jobInstanceId;
        left.persistEphemeral(path, "0,");
        createCleanup(Arrays.asList(0, 1)).run();
        assertThat(left.getDirectly(path), is("0,1,"));
    }
    
    @Test
    void assertPlaceholderOfEarlierRoundIsReplacedByList() {
        String path = "/" + jobName + "/graceful-shutdown/" + jobInstanceId;
        left.persistEphemeral(path, ",,");
        createCleanup(Collections.singletonList(0)).run();
        assertThat(left.getDirectly(path), is("0,"));
    }
    
    @Test
    void assertGracefulShutdownNodeOfSchedulerIsNotReplaced() {
        String path = "/" + jobName + "/graceful-shutdown/" + jobInstanceId;
        left.persistEphemeral(path, "2");
        createCleanup(Collections.singletonList(0)).run();
        assertThat(left.getDirectly(path), is("2"));
        assertRemoved();
    }
    
    @Test
    void assertOwnGracefulShutdownNodeIsRemovedWhenSchedulerOfSameDataRegistersAfterItIsWritten() {
        String path = "/" + jobName + "/graceful-shutdown/" + jobInstanceId;
        MemoryRegistryCenter sameData = createRegistryCenter("left_" + jobName);
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            JobRegistry.getInstance().registerRegistryCenter(jobName, sameData);
            JobRegistry.getInstance().registerJob(jobName, mock(JobScheduleController.class));
            return result;
        }).when(left).compareAndSet(eq(path), any(), anyString(), anyBoolean());
        createCleanup(Collections.singletonList(0)).run();
        assertFalse(sameData.isExisted(path));
        sameData.close();
    }
    
    // Nacos keeps a config of every name which has been written, so one name is used for all the probes.
    @Test
    void assertEveryProbeHasSameName() {
        left.remove("/" + jobName);
        createCleanup().run();
        ArgumentCaptor<String> probes = ArgumentCaptor.forClass(String.class);
        verify(left, atLeastOnce()).compareAndSet(probes.capture(), any(), anyString(), anyBoolean());
        assertThat(new HashSet<>(probes.getAllValues()), is(Collections.singleton("/elasticjob-probe")));
    }
    
    // The probe of another cleanup, or of a process which has died, is listed, but tells nothing about whether the registry center answers now.
    @Test
    void assertNothingIsDecidedWhileProbeOfAnotherWriterIsThere() {
        left.remove("/" + jobName);
        left.persistEphemeral("/elasticjob-probe", "another");
        AtomicInteger probes = new AtomicInteger();
        AtomicInteger executionChecks = new AtomicInteger();
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            if (1 == probes.incrementAndGet()) {
                executionChecks.set(mockingDetails(executor).getInvocations().size());
                left.remove("/elasticjob-probe");
            }
            return result;
        }).when(left).compareAndSet(eq("/elasticjob-probe"), any(), anyString(), anyBoolean());
        createCleanup().run();
        assertThat(executionChecks.get(), is(0));
        assertTrue(probes.get() > 1);
        assertFalse(left.isExisted("/elasticjob-probe"));
    }
    
    private LeftRegistryCenterCleanup createCleanup() {
        return createCleanup(Collections.emptyList());
    }
    
    private LeftRegistryCenterCleanup createCleanup(final Collection<Integer> processingItems) {
        return new LeftRegistryCenterCleanup(jobName, left, executor, each -> {
        }, processingItems);
    }
    
    private void assertRemoved() {
        assertFalse(left.isExisted(instancePath));
        assertFalse(left.isExisted(leaderPath));
    }
    
    private MemoryRegistryCenter createRegistryCenter(final String namespace) {
        MemoryRegistryCenter result = new MemoryRegistryCenter(new MemoryConfiguration(namespace));
        result.init();
        return result;
    }
}
