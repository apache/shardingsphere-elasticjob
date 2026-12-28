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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.stubbing.Answer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

// The cleanup of a left registry center, while real schedulers of the job register, are replaced and shut down.
@Timeout(60)
class LeftRegistryCenterCleanupSchedulersTest {
    
    private final String jobName = "cleanup_schedulers_job_" + UUID.randomUUID();
    
    private final String jobPath = "/" + jobName;
    
    private final JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).overwrite(true).cron("0 0 0 1 1 ? 2099").build();
    
    private final List<JobScheduler> schedulers = new ArrayList<>();
    
    private final Collection<Gate> gates = new ArrayList<>();
    
    private final AtomicBoolean finished = new AtomicBoolean();
    
    @AfterEach
    void tearDown() {
        gates.forEach(Gate::open);
        finished.set(true);
        schedulers.forEach(JobScheduler::shutdown);
    }
    
    // A later scheduler uses the very registry center object which the cleanup removes the nodes from.
    @Test
    void assertCacheIsKeptWhenJobReturnsToLeftRegistryCenterDuringCleanup() throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        // The fourth list of the jobs by the cleanup is the last read of its removal, after which it releases the cache.
        Gate removed = createGate(4);
        doAnswer(removed.hold()).when(left).getChildrenKeys("/");
        createScheduler(left);
        createScheduler(createRegistryCenter("newer"));
        removed.awaitEntered();
        createScheduler(left);
        removed.open();
        awaitCleanups();
        verify(left, never()).evictCacheData(anyString());
    }
    
    @Test
    void assertNothingIsWrittenAgainForSchedulerWhoseDataIsApart() throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        final MemoryRegistryCenter apart = spy(createRegistryCenter("apart"));
        Gate removing = createGate(1);
        doAnswer(removing.hold()).when(left).remove(contains("/instances/"));
        createScheduler(left);
        createScheduler(createRegistryCenter("newer"));
        removing.awaitEntered();
        createScheduler(apart);
        removing.open();
        awaitCleanups();
        verify(apart, times(1)).persistEphemeral(contains("/instances/"), anyString());
    }
    
    // Otherwise the rewriting removes the graceful shutdown node which the shutdown writes, and the others take over what is still executing.
    @Test
    void assertShutdownAndRewritingDoNotOverlap() throws InterruptedException, ExecutionException, TimeoutException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        MemoryRegistryCenter sameData = spy(createRegistryCenter("left"));
        // The third read of the configuration by the cleanup is the one right before it writes to the left registry center.
        Gate removing = createGate(3);
        Gate rewriting = createGate(1);
        doAnswer(removing.hold()).when(left).isExisted(jobPath + "/config");
        doAnswer(rewriting.hold()).when(sameData).remove(contains("/graceful-shutdown/"));
        CountDownLatch oldStarted = new CountDownLatch(1);
        FooJob oldJob = mock(FooJob.class);
        doAnswer(invocation -> {
            oldStarted.countDown();
            Thread.sleep(30000L);
            return null;
        }).when(oldJob).foo(any());
        trigger(createScheduler(left, oldJob));
        assertTrue(oldStarted.await(10L, TimeUnit.SECONDS));
        createScheduler(createRegistryCenter("newer"));
        removing.awaitEntered();
        CountDownLatch newStarted = new CountDownLatch(1);
        FooJob job = mock(FooJob.class);
        doAnswer(invocation -> {
            newStarted.countDown();
            while (!finished.get()) {
                Thread.interrupted();
                Thread.yield();
            }
            return null;
        }).when(job).foo(any());
        JobScheduler returned = createScheduler(sameData, job);
        trigger(returned);
        assertTrue(newStarted.await(10L, TimeUnit.SECONDS));
        removing.open();
        rewriting.awaitEntered();
        CompletableFuture<Void> shutdown = CompletableFuture.runAsync(returned::shutdown);
        assertThrows(TimeoutException.class, () -> shutdown.get(3L, TimeUnit.SECONDS));
        rewriting.open();
        shutdown.get(30L, TimeUnit.SECONDS);
        awaitCleanups();
        assertThat(sameData.getChildrenKeys(jobPath + "/graceful-shutdown").size(), is(1));
    }
    
    @Test
    void assertProbeIsRemovedFromUsedRegistryCenterWhenLeftOneRefusesRemovals() throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        MemoryRegistryCenter used = createRegistryCenter("used");
        CountDownLatch refused = new CountDownLatch(2);
        doAnswer(invocation -> {
            refused.countDown();
            throw new IllegalStateException("The removal is refused.");
        }).when(left).remove(contains("/systemTime/"));
        createScheduler(left);
        createScheduler(used);
        assertTrue(refused.await(10L, TimeUnit.SECONDS));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> used.getChildrenKeys(jobPath + "/systemTime").isEmpty());
    }
    
    // The instance node is removed to shut the scheduler down, before the cleanup has found that the scheduler uses other data.
    @Test
    void assertShutdownRequestOfSchedulerWhoseDataIsApartIsNotLost() throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        final MemoryRegistryCenter apart = createRegistryCenter("apart");
        Gate removing = createGate(1);
        doAnswer(removing.hold()).when(left).remove(contains("/instances/"));
        createScheduler(left);
        createScheduler(createRegistryCenter("newer"));
        removing.awaitEntered();
        createScheduler(apart).getJobScheduleController().scheduleJob(jobConfig);
        String instancePath = jobPath + "/instances/" + apart.getChildrenKeys(jobPath + "/instances").get(0);
        apart.remove(instancePath);
        // Longer than the delay after which the removal of an instance node is confirmed.
        Thread.sleep(4000L);
        removing.open();
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> null == JobRegistry.getInstance().getJobScheduleController(jobName));
        assertThat(apart.isExisted(instancePath), is(false));
    }
    
    private JobScheduler createScheduler(final MemoryRegistryCenter registryCenter) {
        return createScheduler(registryCenter, mock(FooJob.class));
    }
    
    private JobScheduler createScheduler(final MemoryRegistryCenter registryCenter, final FooJob job) {
        JobScheduler result = new JobScheduler(registryCenter, job, jobConfig);
        schedulers.add(result);
        return result;
    }
    
    private void trigger(final JobScheduler scheduler) {
        scheduler.getJobScheduleController().scheduleJob(jobConfig);
        scheduler.getJobScheduleController().triggerJob();
    }
    
    private MemoryRegistryCenter createRegistryCenter(final String name) {
        MemoryRegistryCenter result = new MemoryRegistryCenter(new MemoryConfiguration(name + "_" + jobName));
        result.init();
        return result;
    }
    
    private void awaitCleanups() {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).pollDelay(1L, TimeUnit.SECONDS).until(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(each -> each.getName().equals("elasticjob-left-registry-center-" + jobName)));
    }
    
    private Gate createGate(final int call) {
        Gate result = new Gate(call);
        gates.add(result);
        return result;
    }
    
    // Holds one call which the thread of a cleanup makes, until it is opened.
    private static final class Gate {
        
        private final CountDownLatch entered = new CountDownLatch(1);
        
        private final CountDownLatch opened = new CountDownLatch(1);
        
        private final AtomicInteger calls = new AtomicInteger();
        
        private final int heldCall;
        
        private Gate(final int heldCall) {
            this.heldCall = heldCall;
        }
        
        private Answer<Object> hold() {
            return invocation -> {
                if (Thread.currentThread().getName().startsWith("elasticjob-left-registry-center-") && heldCall == calls.incrementAndGet()) {
                    entered.countDown();
                    opened.await(30L, TimeUnit.SECONDS);
                }
                return invocation.callRealMethod();
            };
        }
        
        private void awaitEntered() throws InterruptedException {
            assertTrue(entered.await(20L, TimeUnit.SECONDS));
        }
        
        private void open() {
            opened.countDown();
        }
    }
}
