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

package org.apache.shardingsphere.elasticjob.kernel.internal.sharding;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.WaitTimeoutNotifier;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerStatus;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The sharding result removes the sharding flag, also the one which a change has set while the leader was sharding, so the leader shards again.
 */
class ShardingServiceChangeWhileShardingTest {
    
    private static final String JOB_NAME = "test_sharding_change_while_sharding_job";
    
    private static final JobInstance LEADER_JOB_INSTANCE = new JobInstance("127.0.0.1@-@1", null, "127.0.0.1");
    
    private static final JobInstance OTHER_JOB_INSTANCE = new JobInstance("127.0.0.2@-@2", null, "127.0.0.2");
    
    private final MemoryRegistryCenter regCenter = new MemoryRegistryCenter(new MemoryConfiguration(ShardingServiceChangeWhileShardingTest.class.getSimpleName()));
    
    private final JobNodePath jobNodePath = new JobNodePath(JOB_NAME);
    
    private final AtomicInteger changes = new AtomicInteger();
    
    private CoordinatorRegistryCenter transactionRegCenter;
    
    private ShardingService shardingService;
    
    @BeforeEach
    void setUp() {
        regCenter.init();
        JobRegistry.getInstance().addJobInstance(JOB_NAME, LEADER_JOB_INSTANCE);
        JobRegistry.getInstance().registerJob(JOB_NAME, mock(JobScheduleController.class));
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 2).build());
        regCenter.persist(jobNodePath.getFullPath("servers/127.0.0.1"), ServerStatus.ENABLED.name());
        regCenter.persist(jobNodePath.getFullPath("servers/127.0.0.2"), ServerStatus.ENABLED.name());
        regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + LEADER_JOB_INSTANCE.getJobInstanceId()), YamlEngine.marshal(LEADER_JOB_INSTANCE));
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LEADER_JOB_INSTANCE.getJobInstanceId());
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.NECESSARY), "");
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
        regCenter.remove("/" + JOB_NAME);
        regCenter.close();
    }
    
    @Test
    void assertShardingAgainWhenJobInstanceIsOnlineWhileSharding() throws Exception {
        shardingService = createShardingServiceWhichChangesWhileSharding(
                () -> regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + OTHER_JOB_INSTANCE.getJobInstanceId()), YamlEngine.marshal(OTHER_JOB_INSTANCE)), true);
        shardingService.shardingIfNecessary();
        assertThat(changes.get(), is(1));
        verify(transactionRegCenter, times(2)).executeInTransaction(anyList());
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()).size(), is(1));
        assertThat(shardingService.getShardingItems(OTHER_JOB_INSTANCE.getJobInstanceId()).size(), is(1));
    }
    
    @Test
    void assertShardingAgainWhenJobInstanceIsOfflineWhileSharding() throws Exception {
        regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + OTHER_JOB_INSTANCE.getJobInstanceId()), YamlEngine.marshal(OTHER_JOB_INSTANCE));
        shardingService = createShardingServiceWhichChangesWhileSharding(() -> regCenter.remove(jobNodePath.getFullPath("instances/" + OTHER_JOB_INSTANCE.getJobInstanceId())), true);
        shardingService.shardingIfNecessary();
        assertThat(changes.get(), is(1));
        verify(transactionRegCenter, times(2)).executeInTransaction(anyList());
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 1)));
    }
    
    @Test
    void assertShardingAgainWhenShardingTotalCountIsChangedWhileSharding() throws Exception {
        shardingService = createShardingServiceWhichChangesWhileSharding(
                () -> new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 4).overwrite(true).build()), true);
        shardingService.shardingIfNecessary();
        assertThat(changes.get(), is(1));
        verify(transactionRegCenter, times(2)).executeInTransaction(anyList());
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 1, 2, 3)));
    }
    
    @Test
    void assertNotShardingAgainWhenJobInstanceIsOnlineWhileShardingAndJobIsShardedStatically() throws Exception {
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 2).staticSharding(true).overwrite(true).build());
        // The listeners of the leader do not set the sharding flag, as the sharding info of a job which is sharded statically is kept once the job has been sharded.
        shardingService = createShardingServiceWhichChangesWhileSharding(
                () -> regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + OTHER_JOB_INSTANCE.getJobInstanceId()), YamlEngine.marshal(OTHER_JOB_INSTANCE)), false);
        shardingService.shardingIfNecessary();
        assertThat(changes.get(), is(1));
        verify(transactionRegCenter, times(1)).executeInTransaction(anyList());
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 1)));
        assertThat(shardingService.getShardingItems(OTHER_JOB_INSTANCE.getJobInstanceId()).size(), is(0));
    }
    
    @Test
    void assertJobInstanceWaitingForShardingDoesNotWaitForNextFireWhenJobInstanceIsOnlineWhileSharding() throws Exception {
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 2).maxWaitMillis(30000L).overwrite(true).build());
        ShardingService leader = createShardingServiceWhichChangesWhileSharding(
                () -> regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + OTHER_JOB_INSTANCE.getJobInstanceId()), YamlEngine.marshal(OTHER_JOB_INSTANCE)), true);
        LeaderService notLeaderService = createNotLeaderService();
        ShardingService waitingJobInstance = createJobInstanceWhichWaitsForSharding(notLeaderService);
        AtomicReference<Throwable> leaderFailure = new AtomicReference<>();
        Thread leaderThread = createThreadWhichRunsWhenJobInstanceIsWaiting(notLeaderService, leader::shardingIfNecessary, leaderFailure);
        try (MockedStatic<WaitTimeoutNotifier> notifier = mockStatic(WaitTimeoutNotifier.class)) {
            leaderThread.start();
            waitingJobInstance.shardingIfNecessary();
            // The job instance is released by the last sharding result, and neither before it nor by the timeout.
            verify(transactionRegCenter, times(2)).executeInTransaction(anyList());
            leaderThread.join(10000L);
            notifier.verifyNoInteractions();
        }
        assertNull(leaderFailure.get());
        assertThat(changes.get(), is(1));
        assertFalse(waitingJobInstance.isNeedSharding());
    }
    
    @Test
    void assertJobInstanceWaitingForShardingWaitsForShardingOfNextFireWhenShardingStopsAfterMaximumRounds() throws Exception {
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 2).maxWaitMillis(30000L).overwrite(true).build());
        ShardingService leader = createShardingServiceWhichChangesWhileSharding(() -> registerJobInstance(changes.get() + 2), true, 3, this::doNothing);
        LeaderService notLeaderService = createNotLeaderService();
        ShardingService waitingJobInstance = createJobInstanceWhichWaitsForSharding(notLeaderService);
        AtomicReference<Throwable> leaderFailure = new AtomicReference<>();
        Thread leaderThread = createThreadWhichRunsWhenJobInstanceIsWaiting(notLeaderService, () -> {
            leader.shardingIfNecessary();
            // The sharding flag is left for the next fire, so the job instance is not released by the sharding which stops after three rounds, but by the sharding of the next fire.
            // The job instance asks whether it is the leader each time it checks the flags, so it is still waiting if it asks three more times, and it is not if it stops asking.
            awaitChecks(notLeaderService, countChecks(notLeaderService) + 3);
            leader.shardingIfNecessary();
        }, leaderFailure);
        try (MockedStatic<WaitTimeoutNotifier> notifier = mockStatic(WaitTimeoutNotifier.class)) {
            leaderThread.start();
            waitingJobInstance.shardingIfNecessary();
            leaderThread.join(10000L);
            notifier.verifyNoInteractions();
        }
        assertNull(leaderFailure.get());
        verify(transactionRegCenter, times(4)).executeInTransaction(anyList());
        assertFalse(waitingJobInstance.isNeedSharding());
    }
    
    @Test
    void assertShardingFlagOrProcessingFlagExistsUntilShardingResultIsUpToDate() throws Exception {
        List<Boolean> flagExisted = new CopyOnWriteArrayList<>();
        shardingService = createShardingServiceWhichChangesWhileSharding(
                () -> regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + OTHER_JOB_INSTANCE.getJobInstanceId()), YamlEngine.marshal(OTHER_JOB_INSTANCE)), true, 1,
                () -> flagExisted.add(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.NECESSARY)) || regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.PROCESSING))));
        shardingService.shardingIfNecessary();
        verify(transactionRegCenter, times(2)).executeInTransaction(anyList());
        // A job instance which waits for the sharding to complete waits as long as one of the flags exists, so only the last change of the registry center may leave none.
        assertFalse(flagExisted.get(flagExisted.size() - 1));
        assertTrue(flagExisted.subList(0, flagExisted.size() - 1).stream().allMatch(each -> each));
        assertFalse(shardingService.isNeedSharding());
    }
    
    @Test
    void assertShardingStopsAfterMaximumRoundsAndShardsAgainAtNextFire() throws Exception {
        // A job instance is online whenever the sharding result is written, three times, so that the sharding result is outdated whenever it has been written.
        shardingService = createShardingServiceWhichChangesWhileSharding(() -> registerJobInstance(changes.get() + 2), true, 3, this::doNothing);
        shardingService.shardingIfNecessary();
        assertThat(changes.get(), is(3));
        verify(transactionRegCenter, times(3)).executeInTransaction(anyList());
        // The sharding flag is left for the next fire, and the processing flag is removed, as the leader does not shard again after the third round.
        assertTrue(shardingService.isNeedSharding());
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.PROCESSING)));
        shardingService.shardingIfNecessary();
        verify(transactionRegCenter, times(4)).executeInTransaction(anyList());
        assertFalse(shardingService.isNeedSharding());
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.PROCESSING)));
    }
    
    @Test
    void assertShardingOnceWhenNothingIsChangedWhileSharding() throws Exception {
        shardingService = createShardingServiceWhichChangesWhileSharding(this::doNothing, true, 0, this::doNothing);
        shardingService.shardingIfNecessary();
        assertThat(changes.get(), is(0));
        verify(transactionRegCenter, times(1)).executeInTransaction(anyList());
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 1)));
    }
    
    private ShardingService createShardingServiceWhichChangesWhileSharding(final Runnable change, final boolean listenersSetFlag) throws Exception {
        return createShardingServiceWhichChangesWhileSharding(change, listenersSetFlag, 1, this::doNothing);
    }
    
    // The change happens after the leader has read the job instances and the job configuration, and before the sharding result is written, for the first sharding results which it writes.
    // The listeners of the leader set the sharding flag for the change, which exists until the sharding result is written, so setting it has no effect.
    // The observer runs after each change of the registry center which the leader makes.
    private ShardingService createShardingServiceWhichChangesWhileSharding(final Runnable change, final boolean listenersSetFlag, final int maxChanges, final Runnable observer) throws Exception {
        transactionRegCenter = Mockito.spy(regCenter);
        ShardingService result = new ShardingService(transactionRegCenter, JOB_NAME);
        doAnswer(invocation -> {
            if (changes.get() < maxChanges) {
                changes.incrementAndGet();
                change.run();
                if (listenersSetFlag) {
                    result.setReshardingFlag();
                }
            }
            Object value = invocation.callRealMethod();
            observer.run();
            return value;
        }).when(transactionRegCenter).executeInTransaction(anyList());
        Answer<Object> observed = invocation -> {
            Object value = invocation.callRealMethod();
            observer.run();
            return value;
        };
        doAnswer(observed).when(transactionRegCenter).persist(anyString(), anyString());
        doAnswer(observed).when(transactionRegCenter).persistEphemeral(anyString(), anyString());
        doAnswer(observed).when(transactionRegCenter).remove(anyString());
        return result;
    }
    
    private void doNothing() {
    }
    
    private ShardingService createJobInstanceWhichWaitsForSharding(final LeaderService notLeaderService) {
        ShardingService result = new ShardingService(regCenter, JOB_NAME);
        ReflectionUtils.setFieldValue(result, "leaderService", notLeaderService);
        return result;
    }
    
    private LeaderService createNotLeaderService() {
        LeaderService result = mock(LeaderService.class);
        when(result.isLeaderUntilBlock()).thenReturn(false);
        return result;
    }
    
    // The thread of the test is the job instance which waits for the sharding to complete, so the action, which is the leader sharding, runs on another thread as soon as it is waiting.
    // It asks whether it is the leader before it waits, when it starts to wait, and after each sleep, so it has slept once it has asked three times. The state of its thread
    // is not sampled, as the sampling and the sleeps have the same interval, and can fall together each time.
    private Thread createThreadWhichRunsWhenJobInstanceIsWaiting(final LeaderService notLeaderService, final Runnable action, final AtomicReference<Throwable> failure) {
        Thread result = new Thread(() -> {
            try {
                awaitChecks(notLeaderService, 3);
                action.run();
                // CHECKSTYLE:OFF
            } catch (final Throwable ex) {
                // CHECKSTYLE:ON
                failure.set(ex);
            }
        });
        result.setDaemon(true);
        return result;
    }
    
    private void awaitChecks(final LeaderService notLeaderService, final int checks) {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> countChecks(notLeaderService) >= checks);
    }
    
    private int countChecks(final LeaderService notLeaderService) {
        return Mockito.mockingDetails(notLeaderService).getInvocations().size();
    }
    
    private void registerJobInstance(final int index) {
        String ip = "127.0.0." + index;
        JobInstance jobInstance = new JobInstance(ip + "@-@" + index, null, ip);
        regCenter.persist(jobNodePath.getFullPath("servers/" + ip), ServerStatus.ENABLED.name());
        regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + jobInstance.getJobInstanceId()), YamlEngine.marshal(jobInstance));
    }
}
