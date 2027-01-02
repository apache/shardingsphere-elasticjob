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

import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;

import java.util.concurrent.atomic.AtomicReference;
import java.util.Collections;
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
import java.util.function.Consumer;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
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
        holdRemovalOfInstance(left, removing);
        createScheduler(left);
        createScheduler(createRegistryCenter("newer"));
        removing.awaitEntered();
        createScheduler(apart);
        removing.open();
        awaitCleanups();
        verify(apart, times(1)).persistEphemeral(contains("/instances/"), anyString());
    }
    
    // The write of the cleanup arrives after a scheduler which uses the same data has written its own list and shut down.
    @Test
    void assertLateGracefulShutdownListDoesNotReplaceTheOneOfNewerScheduler() throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        final MemoryRegistryCenter sameData = createRegistryCenter("left");
        JobConfiguration config = JobConfiguration.newBuilder(jobName, 2).overwrite(true).failover(false).monitorExecution(false).cron("0 0 0 1 1 ? 2099").build();
        Gate writing = createGate(1);
        doAnswer(writing.hold()).when(left).compareAndSet(contains("/graceful-shutdown/"), any(), anyString(), anyBoolean());
        doAnswer(writing.hold()).when(left).persistEphemeral(contains("/graceful-shutdown/"), anyString());
        CountDownLatch oldStarted = new CountDownLatch(1);
        FooJob oldJob = job(context -> {
            if (0 == context.getShardingItem()) {
                oldStarted.countDown();
                sleep();
            }
        });
        trigger(left, createScheduler(left, oldJob, config), config);
        assertTrue(oldStarted.await(10L, TimeUnit.SECONDS));
        createScheduler(createRegistryCenter("newer"), mock(FooJob.class), config);
        writing.awaitEntered();
        CountDownLatch newStarted = new CountDownLatch(2);
        FooJob job = job(context -> {
            newStarted.countDown();
            while (!finished.get()) {
                Thread.interrupted();
                Thread.yield();
            }
        });
        JobScheduler returned = createScheduler(sameData, job, config);
        trigger(sameData, returned, config);
        assertTrue(newStarted.await(10L, TimeUnit.SECONDS));
        returned.shutdown();
        String path = jobPath + "/graceful-shutdown/" + new JobInstance().getJobInstanceId();
        String written = sameData.getDirectly(path);
        assertThat(written, is("0,1"));
        writing.open();
        awaitCleanups();
        assertThat(sameData.getDirectly(path), is(written));
    }
    
    // Each write of the graceful shutdown list in turn fails with an unknown outcome, and the registry center applies it only after a newer scheduler which uses
    // the same data has registered. Neither leaves items listed for that scheduler, which would not be failed over if it crashed.
    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void assertLateWriteOfGracefulShutdownListLeavesNoItemListedForNewerScheduler(final int lostWrite) throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        final MemoryRegistryCenter sameData = createRegistryCenter("left");
        JobConfiguration config = JobConfiguration.newBuilder(jobName, 1).overwrite(true).failover(false).monitorExecution(false).cron("0 0 0 1 1 ? 2099").build();
        AtomicInteger writes = new AtomicInteger();
        AtomicReference<Object[]> lost = new AtomicReference<>();
        CountDownLatch losing = new CountDownLatch(1);
        CountDownLatch registered = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (lostWrite != writes.incrementAndGet()) {
                return invocation.callRealMethod();
            }
            lost.set(invocation.getArguments().clone());
            losing.countDown();
            registered.await(30L, TimeUnit.SECONDS);
            throw new IllegalStateException("Timed out.");
        }).when(left).compareAndSet(contains("/graceful-shutdown/"), any(), anyString(), anyBoolean());
        CountDownLatch started = new CountDownLatch(1);
        FooJob oldJob = job(context -> {
            started.countDown();
            sleep();
        });
        trigger(left, createScheduler(left, oldJob, config), config);
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        createScheduler(createRegistryCenter("newer"), mock(FooJob.class), config);
        assertTrue(losing.await(20L, TimeUnit.SECONDS));
        createScheduler(sameData, mock(FooJob.class), config);
        registered.countDown();
        awaitCleanups();
        Object[] write = lost.get();
        sameData.compareAndSet((String) write[0], (String) write[1], (String) write[2], (Boolean) write[3]);
        assertThat(new InstanceService(sameData, jobName).getGracefulShutdownItems(new JobInstance().getJobInstanceId()), is(Collections.emptyList()));
    }
    
    // The instance node of a scheduler which uses the same data is removed by hand, to shut it down, while the cleanup removes the one it has found.
    @Test
    void assertShutdownRequestIsNotUndoneByCleanup() throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        final MemoryRegistryCenter sameData = createRegistryCenter("left");
        Gate removing = createGate(1);
        holdRemovalOfInstance(left, removing);
        createScheduler(left);
        createScheduler(createRegistryCenter("newer"));
        removing.awaitEntered();
        createScheduler(sameData).getJobScheduleController().scheduleJob(jobConfig);
        String instancePath = jobPath + "/instances/" + new JobInstance().getJobInstanceId();
        sameData.remove(instancePath);
        removing.open();
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> null == JobRegistry.getInstance().getJobScheduleController(jobName));
        awaitCleanups();
        assertFalse(sameData.isExisted(instancePath));
    }
    
    // The removal takes effect after a scheduler which uses the same data has written its instance node.
    @Test
    void assertLateRemovalDoesNotRemoveInstanceNodeOfNewerScheduler() throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        final MemoryRegistryCenter sameData = spy(createRegistryCenter("left"));
        Gate removing = createGate(1);
        holdRemovalOfInstance(left, removing);
        createScheduler(left);
        createScheduler(createRegistryCenter("newer"));
        removing.awaitEntered();
        createScheduler(sameData);
        String instancePath = jobPath + "/instances/" + new JobInstance().getJobInstanceId();
        String written = sameData.getDirectly(instancePath);
        removing.open();
        awaitCleanups();
        assertThat(sameData.getDirectly(instancePath), is(written));
        // The node has been kept, not removed and written again.
        verify(sameData, times(1)).persistEphemeral(contains("/instances/"), anyString());
    }
    
    // Writing for a newer scheduler from the cleanup, and electing a leader for it, can leave nodes behind and hang its shutdown.
    @Test
    void assertCleanupWritesNothingForNewerSchedulerAndDoesNotHoldItsShutdown() throws InterruptedException, ExecutionException, TimeoutException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        final MemoryRegistryCenter sameData = spy(createRegistryCenter("left"));
        Gate removing = createGate(1);
        holdRemovalOfInstance(left, removing);
        createScheduler(left);
        createScheduler(createRegistryCenter("newer"));
        removing.awaitEntered();
        AtomicInteger writes = new AtomicInteger();
        Gate hanging = createGate(1);
        Answer<Object> hang = hanging.hold();
        Answer<Object> write = invocation -> {
            if (Thread.currentThread().getName().startsWith("elasticjob-left-registry-center-")) {
                writes.incrementAndGet();
            }
            return hang.answer(invocation);
        };
        doAnswer(write).when(sameData).persistEphemeral(contains("/instances/"), anyString());
        doAnswer(write).when(sameData).executeInLeader(anyString(), any());
        JobScheduler returned = createScheduler(sameData);
        removing.open();
        Thread.sleep(2000L);
        CompletableFuture.runAsync(returned::shutdown).get(5L, TimeUnit.SECONDS);
        hanging.open();
        awaitCleanups();
        assertThat(writes.get(), is(0));
        assertFalse(sameData.isExisted(jobPath + "/leader/election/instance"));
    }
    
    // Electing a leader from the cleanup, for one which it has removed, would write a node which a shutdown at that moment does not remove.
    @Test
    void assertCleanupElectsNoLeaderForNewerScheduler() throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        final MemoryRegistryCenter sameData = spy(createRegistryCenter("left"));
        Gate removing = createGate(1);
        doAnswer(removing.hold()).when(left).remove(contains("/leader/election/instance"));
        doAnswer(removing.hold()).when(left).removeIfEquals(contains("/leader/election/instance"), anyString());
        createScheduler(left);
        createScheduler(createRegistryCenter("newer"));
        removing.awaitEntered();
        AtomicBoolean elected = new AtomicBoolean();
        doAnswer(invocation -> {
            elected.compareAndSet(false, Thread.currentThread().getName().startsWith("elasticjob-left-registry-center-"));
            return invocation.callRealMethod();
        }).when(sameData).persistEphemeral(contains("/leader/election/instance"), anyString());
        // Its listeners do not elect a leader on the thread of the cleanup, which would hide which of the two has done it.
        doAnswer(invocation -> null).when(sameData).watch(anyString(), any(), any());
        createScheduler(sameData);
        removing.open();
        awaitCleanups();
        assertFalse(elected.get());
    }
    
    // The instance node is removed to shut down a scheduler whose data is apart, while the old registry center does not answer.
    @Test
    void assertShutdownRequestOfSchedulerWhoseDataIsApartDoesNotWaitForLeftRegistryCenter() throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        final MemoryRegistryCenter apart = createRegistryCenter("apart");
        Gate removing = createGate(1);
        holdRemovalOfInstance(left, removing);
        createScheduler(left);
        createScheduler(createRegistryCenter("newer"));
        removing.awaitEntered();
        createScheduler(apart).getJobScheduleController().scheduleJob(jobConfig);
        String instancePath = jobPath + "/instances/" + new JobInstance().getJobInstanceId();
        apart.remove(instancePath);
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> null == JobRegistry.getInstance().getJobScheduleController(jobName));
        assertFalse(apart.isExisted(instancePath));
    }
    
    // A scheduler which uses the same data may register between the check and the removal of the leader node, which has its instance ID then too.
    @Test
    void assertNewerSchedulerElectsLeaderAgainWhenLateRemovalRemovesIt() throws InterruptedException {
        MemoryRegistryCenter left = spy(createRegistryCenter("left"));
        final MemoryRegistryCenter sameData = createRegistryCenter("left");
        final String leaderPath = jobPath + "/leader/election/instance";
        Gate removing = createGate(1);
        doAnswer(removing.hold()).when(left).removeIfEquals(contains("/leader/election/instance"), anyString());
        createScheduler(left);
        createScheduler(createRegistryCenter("newer"));
        removing.awaitEntered();
        CountDownLatch executed = new CountDownLatch(1);
        final JobScheduler returned = createScheduler(sameData, job(context -> executed.countDown()), jobConfig);
        removing.open();
        awaitCleanups();
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> sameData.isExisted(leaderPath));
        trigger(sameData, returned, jobConfig);
        assertTrue(executed.await(20L, TimeUnit.SECONDS));
    }
    
    // The only job of the registry center is removed from it, so that it lists none, as one which does not answer.
    @Test
    void assertExecutionIsInterruptedWhenOnlyJobIsRemovedFromLeftRegistryCenter() throws InterruptedException {
        MemoryRegistryCenter left = createRegistryCenter("left");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        FooJob job = job(context -> {
            started.countDown();
            if (!sleep()) {
                interrupted.countDown();
            }
        });
        trigger(left, createScheduler(left, job, jobConfig), jobConfig);
        assertTrue(started.await(10L, TimeUnit.SECONDS));
        // The listeners of the old scheduler react to the removal too, which is not what is tested here.
        left.removeDataListeners(jobPath);
        left.remove(jobPath);
        createScheduler(createRegistryCenter("newer"));
        assertTrue(interrupted.await(10L, TimeUnit.SECONDS));
        awaitCleanups();
        // The finishing execution may write to the removed job, which it removes again at once.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> left.getChildrenKeys("/").isEmpty());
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
    
    private FooJob job(final Consumer<ShardingContext> task) {
        FooJob result = mock(FooJob.class);
        doAnswer(invocation -> {
            task.accept(invocation.getArgument(0));
            return null;
        }).when(result).foo(any());
        return result;
    }
    
    private JobScheduler createScheduler(final MemoryRegistryCenter registryCenter) {
        return createScheduler(registryCenter, mock(FooJob.class), jobConfig);
    }
    
    private JobScheduler createScheduler(final MemoryRegistryCenter registryCenter, final ElasticJob job, final JobConfiguration config) {
        JobScheduler result = new JobScheduler(registryCenter, job, config);
        schedulers.add(result);
        return result;
    }
    
    // The job is marked to be sharded by a listener, which is notified asynchronously. An execution which is triggered before that has no sharding item to run.
    private void trigger(final MemoryRegistryCenter registryCenter, final JobScheduler scheduler, final JobConfiguration config) {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> registryCenter.isExisted(jobPath + "/leader/sharding/necessary"));
        scheduler.getJobScheduleController().scheduleJob(config);
        scheduler.getJobScheduleController().triggerJob();
    }
    
    // Whether the sleep is not interrupted.
    private boolean sleep() {
        try {
            Thread.sleep(30000L);
            return true;
        } catch (final InterruptedException ex) {
            return false;
        }
    }
    
    private void holdRemovalOfInstance(final MemoryRegistryCenter registryCenter, final Gate gate) {
        Answer<Object> held = gate.hold();
        doAnswer(held).when(registryCenter).remove(contains("/instances/"));
        doAnswer(held).when(registryCenter).removeIfEquals(contains("/instances/"), anyString());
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
