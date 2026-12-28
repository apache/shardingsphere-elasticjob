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

import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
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
        doAnswer(invocation -> 1 == removals.incrementAndGet() ? null : invocation.callRealMethod()).when(left).remove(instancePath);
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
    
    // A scheduler which registers while the nodes are removed may use the same data.
    @Test
    void assertSchedulerRegisteredDuringRemovalWritesItsNodesAgain() {
        JobScheduleController newer = mock(JobScheduleController.class);
        registerDuringRemoval(newer);
        AtomicBoolean removingWhileRepaired = new AtomicBoolean();
        doAnswer(invocation -> {
            removingWhileRepaired.set(LeftRegistryCenterCleanup.isRemovingNodesOfOtherThan(jobName, newer));
            return null;
        }).when(newer).reassertRegistration(true, false);
        createCleanup().run();
        verify(newer).reassertRegistration(true, false);
        assertTrue(removingWhileRepaired.get());
        assertFalse(LeftRegistryCenterCleanup.isRemovingNodesOfOtherThan(jobName, newer));
    }
    
    @Test
    void assertStartsOverWhenSchedulerIsReplacedWhileItWritesItsNodesAgain() {
        JobScheduleController newer = mock(JobScheduleController.class);
        JobScheduleController newest = mock(JobScheduleController.class);
        registerDuringRemoval(newer);
        doAnswer(invocation -> {
            JobRegistry.getInstance().registerJob(jobName, newest);
            return null;
        }).when(newer).reassertRegistration(true, false);
        createCleanup().run();
        verify(newest).reassertRegistration(true, false);
    }
    
    private void registerDuringRemoval(final JobScheduleController scheduler) {
        AtomicInteger removals = new AtomicInteger();
        doAnswer(invocation -> {
            if (1 == removals.incrementAndGet()) {
                // It uses the data through another object.
                MemoryRegistryCenter sameData = createRegistryCenter("left_" + jobName);
                JobRegistry.getInstance().registerRegistryCenter(jobName, sameData);
                JobRegistry.getInstance().registerJob(jobName, scheduler);
            }
            return invocation.callRealMethod();
        }).when(left).remove(instancePath);
    }
    
    private LeftRegistryCenterCleanup createCleanup() {
        return new LeftRegistryCenterCleanup(jobName, left, executor, each -> {
        }, Collections.emptyList());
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
