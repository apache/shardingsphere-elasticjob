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
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.strategy.JobShardingStrategy;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.MockedStatic;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * The job instance which waits for the leader to complete the sharding, and is elected as the leader because the leader has gone, shards by itself.
 */
class ShardingServiceLeaderChangeTest {
    
    private static final String JOB_NAME = "test_sharding_leader_change_job";
    
    private static final JobInstance LOCAL_JOB_INSTANCE = new JobInstance("127.0.0.1@-@1", null, "127.0.0.1");
    
    private static final JobInstance LEADER_JOB_INSTANCE = new JobInstance("127.0.0.2@-@2", null, "127.0.0.2");
    
    private final MemoryRegistryCenter regCenter = new MemoryRegistryCenter(new MemoryConfiguration(ShardingServiceLeaderChangeTest.class.getSimpleName()));
    
    private final JobNodePath jobNodePath = new JobNodePath(JOB_NAME);
    
    private final JobScheduleController jobScheduleController = mock(JobScheduleController.class);
    
    private ShardingService shardingService;
    
    @BeforeEach
    void setUp() {
        regCenter.init();
        JobRegistry.getInstance().addJobInstance(JOB_NAME, LOCAL_JOB_INSTANCE);
        JobRegistry.getInstance().registerJob(JOB_NAME, jobScheduleController);
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 3).build());
        shardingService = new ShardingService(regCenter, JOB_NAME);
        regCenter.persist(jobNodePath.getFullPath("servers/127.0.0.1"), ServerStatus.ENABLED.name());
        regCenter.persist(jobNodePath.getFullPath("servers/127.0.0.2"), ServerStatus.ENABLED.name());
        regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + LOCAL_JOB_INSTANCE.getJobInstanceId()), YamlEngine.marshal(LOCAL_JOB_INSTANCE));
        regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + LEADER_JOB_INSTANCE.getJobInstanceId()), YamlEngine.marshal(LEADER_JOB_INSTANCE));
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LEADER_JOB_INSTANCE.getJobInstanceId());
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.NECESSARY), "");
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.PROCESSING), "");
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
        regCenter.remove("/" + JOB_NAME);
        regCenter.close();
    }
    
    @Test
    void assertShardingByInstanceElectedWhileWaitingForLeaderWhichHasGone() throws InterruptedException {
        final Thread worker = startWorkerAndAwaitItWaiting();
        // The leader has gone with its session. The leader node is removed last, so that the worker is elected when the other nodes of the leader are gone already
        regCenter.remove(jobNodePath.getFullPath("instances/" + LEADER_JOB_INSTANCE.getJobInstanceId()));
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        regCenter.remove(jobNodePath.getFullPath("leader/election"));
        worker.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(worker.isAlive());
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getShardingItems(LOCAL_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 1, 2)));
    }
    
    @Test
    void assertShardingOnlyToJobInstancesWithJobLabelByInstanceElectedWhileWaitingForLeaderWhichHasGone() throws InterruptedException {
        JobInstance grayJobInstance = new JobInstance(LOCAL_JOB_INSTANCE.getJobInstanceId(), "gray", "127.0.0.1");
        JobRegistry.getInstance().addJobInstance(JOB_NAME, grayJobInstance);
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 3).label("gray").overwrite(true).build());
        regCenter.persist(jobNodePath.getFullPath("servers/127.0.0.3"), ServerStatus.ENABLED.name());
        regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + grayJobInstance.getJobInstanceId()), YamlEngine.marshal(grayJobInstance));
        JobInstance blueJobInstance = new JobInstance("127.0.0.3@-@3", "blue", "127.0.0.3");
        regCenter.persistEphemeral(jobNodePath.getFullPath("instances/" + blueJobInstance.getJobInstanceId()), YamlEngine.marshal(blueJobInstance));
        final Thread worker = startWorkerAndAwaitItWaiting();
        regCenter.remove(jobNodePath.getFullPath("instances/" + LEADER_JOB_INSTANCE.getJobInstanceId()));
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        regCenter.remove(jobNodePath.getFullPath("leader/election"));
        worker.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(worker.isAlive());
        assertFalse(shardingService.isNeedSharding());
        // The sharding nodes are read directly, because getShardingItems returns nothing for a job instance which cannot run the job, whether it is assigned an item or not.
        for (int i = 0; i < 3; i++) {
            assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i))), is(grayJobInstance.getJobInstanceId()));
        }
    }
    
    @Test
    void assertStopWaitingForShardingWhenJobShutsDownWhileRegistryCenterIsUnavailable() throws InterruptedException {
        final Thread worker = startWorkerAndAwaitItWaiting();
        when(jobScheduleController.isShutdownStarted()).thenReturn(true);
        JobRegistry.getInstance().markRegistryCenterUnavailable(JOB_NAME);
        worker.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(worker.isAlive());
        assertTrue(shardingService.isNeedSharding());
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertKeepPreviousShardingResultWhileShardingStrategyFails() {
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        long firstFireTime = System.currentTimeMillis();
        shardingService.shardingIfNecessary(firstFireTime);
        final List<Integer> previousItems = shardingService.getShardingItems(LOCAL_JOB_INSTANCE.getJobInstanceId());
        String configPath = jobNodePath.getFullPath("config");
        String config = regCenter.get(configPath);
        // The type is written directly, as storing a configuration with an unknown type is rejected.
        regCenter.persist(configPath, config + "jobShardingStrategyType: UNKNOWN\n");
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.NECESSARY), "");
        long failedFireTime = firstFireTime + 1000L;
        shardingService.shardingIfNecessary(failedFireTime);
        assertThat(shardingService.getShardingItems(LOCAL_JOB_INSTANCE.getJobInstanceId()), is(previousItems));
        assertTrue(shardingService.isNeedSharding());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.FAILED)), is(String.valueOf(failedFireTime)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.PROCESSING)));
        regCenter.persist(configPath, config);
        shardingService.shardingIfNecessary(failedFireTime + 1000L);
        assertFalse(shardingService.isNeedSharding());
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertStopWaitingSoonForShardingWhichHasFailed() {
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        long fireTime = System.currentTimeMillis();
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(fireTime));
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(fireTime);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual >= 1000L && actual < 10000L, () -> "Waited " + actual + " ms");
        assertTrue(shardingService.isNeedSharding());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(fireTime)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertDoNotRunItemTwiceWhenFailedShardingStrategyWorksAgainForSameFire() {
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        long fireTime = 1000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(fireTime));
        shardingService.shardingIfNecessary(fireTime);
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        // The local instance is elected as the leader, and its retry of the sharding strategy succeeds.
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        shardingService.shardingIfNecessary(fireTime);
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertTrue(shardingService.isNeedSharding());
        // The failed record stays until the sharding strategy succeeds.
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.FAILED)), is(String.valueOf(fireTime)));
        // The deferred record stays readable for another instance which fires late for the same fire.
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(fireTime)));
        // The next fire applies the new sharding result.
        shardingService.shardingIfNecessary(fireTime + 10000L);
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 2)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertLateInstanceForSameFireGoesOnWithoutWaitingAfterLeaderKeptPreviousResult() {
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        long fireTime = 1000L;
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), String.valueOf(fireTime));
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(fireTime);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual < 1000L, () -> "Waited " + actual + " ms");
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertTrue(shardingService.isNeedSharding());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(fireTime)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertTryShardingStrategyAtNextFireInsteadOfConsumingDeferredFromPreviousFire() {
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        String configPath = jobNodePath.getFullPath("config");
        String config = regCenter.get(configPath);
        // The type is written directly, as storing a configuration with an unknown type is rejected.
        regCenter.persist(configPath, config + "jobShardingStrategyType: UNKNOWN\n");
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        long firstFireTime = 1000L;
        shardingService.shardingIfNecessary(firstFireTime);
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.FAILED)), is(String.valueOf(firstFireTime)));
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), String.valueOf(firstFireTime));
        long secondFireTime = firstFireTime + 1000L;
        shardingService.shardingIfNecessary(secondFireTime);
        // The deferred record of the previous fire is stale, so the leader tries the sharding strategy again and records its new failure instead of keeping the previous result.
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.FAILED)), is(String.valueOf(secondFireTime)));
        assertTrue(shardingService.isNeedSharding());
        // The strategy works again at the next fire, which shards the job.
        regCenter.persist(configPath, config);
        long thirdFireTime = secondFireTime + 1000L;
        shardingService.shardingIfNecessary(thirdFireTime);
        assertFalse(shardingService.isNeedSharding());
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 2)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertApplyRecoveredShardingStrategyAtNextFireAfterDeferredFire() {
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        String configPath = jobNodePath.getFullPath("config");
        String config = regCenter.get(configPath);
        // The type is written directly, as storing a configuration with an unknown type is rejected.
        regCenter.persist(configPath, config + "jobShardingStrategyType: UNKNOWN\n");
        long deferredFireTime = 1000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(deferredFireTime));
        shardingService.shardingIfNecessary(deferredFireTime);
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(deferredFireTime)));
        // The strategy works again, and the leader shards at the next fire instead of keeping the previous result.
        regCenter.persist(configPath, config);
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        long nextFireTime = deferredFireTime + 10000L;
        shardingService.shardingIfNecessary(nextFireTime);
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 2)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
        // Another instance which fires for that next fire finds no stale deferred record and does not wait.
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LEADER_JOB_INSTANCE.getJobInstanceId());
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(nextFireTime);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual < 1000L, () -> "Waited " + actual + " ms");
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertKeepPreviousShardingResultWhenDeferredFireTimesCoverQueuedManualFire() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        long manualFireTime = 1000L;
        long cronFireTime = 11000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(manualFireTime));
        // The follower defers for the manual fire, and then gives up again at a later cron fire before the leader runs the queued manual fire.
        shardingService.shardingIfNecessary(manualFireTime);
        shardingService.shardingIfNecessary(cronFireTime);
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("1000,11000"));
        // The leader then runs the queued manual fire, which matches one of the recorded fire times, so it keeps the previous result instead of assigning items which the follower has already run.
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        shardingService.shardingIfNecessary(manualFireTime);
        assertTrue(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("1000,11000"));
        // At the later cron fire the leader keeps the previous result too, and drops the fire time which is older than the tolerance.
        shardingService.shardingIfNecessary(cronFireTime);
        assertTrue(shardingService.isNeedSharding());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(cronFireTime)));
        // A fire which matches no recorded fire time shards the job again.
        shardingService.shardingIfNecessary(cronFireTime + 10000L);
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 2)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertReshardWhenRecordedFireTimesAreWidelySeparated() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LEADER_JOB_INSTANCE.getJobInstanceId());
        }
        long firstDeferredFireTime = 10000L;
        long secondDeferredFireTime = 3610000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(firstDeferredFireTime));
        // One job instance gives up with its clock, and another gives up with a clock which is an hour ahead.
        shardingService.shardingIfNecessary(firstDeferredFireTime);
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(secondDeferredFireTime));
        shardingService.shardingIfNecessary(secondDeferredFireTime);
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("10000,3610000"));
        // The instance which held all sharding items has gone, and the local instance becomes the leader.
        regCenter.remove(jobNodePath.getFullPath("instances/" + LEADER_JOB_INSTANCE.getJobInstanceId()));
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        // A fire which matches neither recorded fire time has to shard the items to the remaining instance, also while it stays below the later recorded time.
        shardingService.shardingIfNecessary(20000L);
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertBoundDeferredFireTimesLeavingEarliestAndLatest() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        StringBuilder recordedFireTimes = new StringBuilder();
        for (int i = 1; i <= 100; i++) {
            if (i > 1) {
                recordedFireTimes.append(',');
            }
            recordedFireTimes.append(i * 10000L);
        }
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), recordedFireTimes.toString());
        long newFireTime = 1010000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(newFireTime));
        shardingService.shardingIfNecessary(newFireTime);
        List<String> actualFireTimes = Arrays.asList(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)).split(","));
        assertThat(actualFireTimes.size() <= 64, is(true));
        assertThat(actualFireTimes.get(0), is("10000"));
        assertThat(actualFireTimes.get(actualFireTimes.size() - 1), is(String.valueOf(newFireTime)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertKeepPreviousShardingResultForManualFireTrimmedFromMiddleOfDeferredRecord() {
        useMaxWaitMillis(100L);
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        StringBuilder recordedFireTimes = new StringBuilder();
        for (int i = 0; i < 32; i++) {
            recordedFireTimes.append(100000L + i * 10000L).append(',');
        }
        recordedFireTimes.append(415000L).append(',');
        for (int i = 0; i < 32; i++) {
            recordedFireTimes.append(420000L + i * 10000L).append(',');
        }
        recordedFireTimes.setLength(recordedFireTimes.length() - 1);
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), recordedFireTimes.toString());
        long nextCronFireTime = 740000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(nextCronFireTime));
        // The follower times out at the next cron fire and records it, which bounds the deferred record.
        shardingService.shardingIfNecessary(nextCronFireTime);
        assertTrue(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)).split(",").length <= 64);
        // The leader then runs the queued manual fire whose fire time was trimmed from the middle, and keeps the previous sharding result.
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        shardingService.shardingIfNecessary(415000L);
        assertTrue(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertReshardWhenDeferredFireTimeIsTrimmedBetweenEntriesOfDifferentClocks() {
        useMaxWaitMillis(100L);
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        StringBuilder recordedFireTimes = new StringBuilder();
        for (int i = 0; i < 33; i++) {
            recordedFireTimes.append(10000L + i * 10000L).append(',');
        }
        for (int i = 0; i < 32; i++) {
            recordedFireTimes.append(3610000L + i * 10000L);
            if (i < 31) {
                recordedFireTimes.append(',');
            }
        }
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), recordedFireTimes.toString());
        long newFireTime = 3930000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(newFireTime));
        shardingService.shardingIfNecessary(newFireTime);
        assertTrue(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)).split(",").length <= 64);
        // A fire between the two clocks matches none of the recorded fire times, so the leader applies the sharding strategy.
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        shardingService.shardingIfNecessary(350000L);
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 2)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertKeepFailedRecordWhenLeaderKeepsPreviousResultForDeferredFire() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        long fireTime = 1000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(fireTime));
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), String.valueOf(fireTime));
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        shardingService.shardingIfNecessary(fireTime);
        assertTrue(shardingService.isNeedSharding());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.FAILED)), is(String.valueOf(fireTime)));
        // A follower at the next fire waits the short failed sharding retry time instead of the full max wait time.
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LEADER_JOB_INSTANCE.getJobInstanceId());
        long nextFireTime = 11000L;
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(nextFireTime);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual >= 900L && actual < 4000L, () -> "Waited " + actual + " ms");
        assertTrue(shardingService.isNeedSharding());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("1000,11000"));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertKeepFailedRecordWhileLeaderWaitsForRunningItemsBeforeRetrying() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), "1000");
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        ExecutionService executionService = mock(ExecutionService.class);
        ReflectionUtils.setFieldValue(shardingService, "executionService", executionService);
        AtomicBoolean failedRecordPresentWhileWaiting = new AtomicBoolean();
        when(executionService.hasRunningItems()).thenAnswer(invocation -> {
            if (!failedRecordPresentWhileWaiting.get()) {
                failedRecordPresentWhileWaiting.set(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
            }
            return false;
        });
        shardingService.shardingIfNecessary(11000L);
        assertTrue(failedRecordPresentWhileWaiting.get());
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
        assertFalse(shardingService.isNeedSharding());
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertRecordDeferredWhenWaitingTimesOutBeforeFailedShardingRetryWait() {
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 3).maxWaitMillis(500L).overwrite(true).build());
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        long fireTime = 1000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(fireTime));
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(fireTime);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual >= 400L && actual < 3000L, () -> "Waited " + actual + " ms");
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(fireTime)));
        // The leader retries the same fire, but keeps the previous result because the other instance has already gone on with it.
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        shardingService.shardingIfNecessary(fireTime);
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertTrue(shardingService.isNeedSharding());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(fireTime)));
        // The next fire applies the new sharding result.
        shardingService.shardingIfNecessary(fireTime + 10000L);
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 2)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertStopWaitingSoonWhenFailedRecordHasAnotherFireTime() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        long fireTime = 1005L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), "1000");
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(fireTime);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual >= 900L && actual < 3500L, () -> "Waited " + actual + " ms");
        assertTrue(shardingService.isNeedSharding());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(fireTime)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertStopWaitingSoonWhenOldLeaderWroteEmptyFailedRecord() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        long fireTime = 1000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), "");
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(fireTime);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual >= 900L && actual < 3500L, () -> "Waited " + actual + " ms");
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(fireTime)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertStopWaitingSoonWhenLeaderSkippedThePreviousFire() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        long fireTime = 5000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), "1000");
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(fireTime);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual >= 900L && actual < 3500L, () -> "Waited " + actual + " ms");
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(fireTime)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertReassignShardingItemsAfterHealthyWaitTimesOut() {
        useMaxWaitMillis(300L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), 1 == i ? LOCAL_JOB_INSTANCE.getJobInstanceId() : LEADER_JOB_INSTANCE.getJobInstanceId());
        }
        // The instance of the previous sharding result has gone.
        regCenter.remove(jobNodePath.getFullPath("instances/" + LEADER_JOB_INSTANCE.getJobInstanceId()));
        long fireTime = 1000L;
        shardingService.shardingIfNecessary(fireTime);
        assertTrue(shardingService.isNeedSharding());
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
        // The local instance becomes the leader, and shards for the same fire without keeping the old assignment to the instance which has gone.
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        shardingService.shardingIfNecessary(fireTime);
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertWaitForCommittedResultInsteadOfUsingPreviousResult() throws InterruptedException {
        useMaxWaitMillis(300L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        long fireTime = 1000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(fireTime));
        // The leader has claimed the new sharding result for this fire before it writes the sharding result.
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "committed:" + fireTime);
        AtomicBoolean finished = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            shardingService.shardingIfNecessary(fireTime);
            finished.set(true);
        });
        worker.setDaemon(true);
        worker.start();
        Thread.sleep(700L);
        assertTrue(worker.isAlive());
        assertFalse(finished.get());
        // The leader finishes writing the new result, which assigns only item 1 to the local instance.
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(0)), LEADER_JOB_INSTANCE.getJobInstanceId());
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(2)), LEADER_JOB_INSTANCE.getJobInstanceId());
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.NECESSARY));
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.DEFERRED));
        worker.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(worker.isAlive());
        assertTrue(finished.get());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertLateInstanceWithSlightlyDifferentFireTimeGoesOnWithoutWaiting() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "1000");
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(1005L);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual < 1000L, () -> "Waited " + actual + " ms");
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertTrue(shardingService.isNeedSharding());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("1000"));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertRecordDeferredWhenWaitingTimesOutWhileLeaderRetriesFailedSharding() {
        useMaxWaitMillis(300L);
        long fireTime = 1000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(fireTime));
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(fireTime);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual >= 250L && actual < 2000L, () -> "Waited " + actual + " ms");
        assertTrue(shardingService.isNeedSharding());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is(String.valueOf(fireTime)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertDoNotOverwriteCommittedShardingResultWithDeferralForAnotherFire() {
        useMaxWaitMillis(300L);
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), "11000");
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "committed:1000");
        shardingService.shardingIfNecessary(11000L);
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("committed:1000"));
        // An instance which fires for the committed fire keeps waiting for the new result instead of deferring.
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(1000L);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual >= 1000L && actual < 4000L, () -> "Waited " + actual + " ms");
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("committed:1000"));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertWaitForCommittedResultWithSlightlyDifferentFireTime() throws InterruptedException {
        useMaxWaitMillis(300L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        long fireTime = 1005L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(fireTime));
        // The leader has claimed the new sharding result for a fire time which differs slightly from the fire time of this job instance.
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "committed:1000");
        AtomicBoolean finished = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            shardingService.shardingIfNecessary(fireTime);
            finished.set(true);
        });
        worker.setDaemon(true);
        worker.start();
        Thread.sleep(700L);
        assertTrue(worker.isAlive());
        assertFalse(finished.get());
        // The leader finishes writing the new result, which assigns only item 1 to the local instance.
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(0)), LEADER_JOB_INSTANCE.getJobInstanceId());
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(2)), LEADER_JOB_INSTANCE.getJobInstanceId());
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.NECESSARY));
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.DEFERRED));
        worker.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(worker.isAlive());
        assertTrue(finished.get());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertDoNotKeepPreviousShardingResultAtNextFixedRateFire() {
        useFixedRateMillis(100L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "1000");
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        // A fixed rate fire 100 ms later is the next fire, not the fire of the deferred record.
        shardingService.shardingIfNecessary(1100L);
        assertFalse(shardingService.isNeedSharding());
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 2)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertKeepPreviousShardingResultForManualFireWithDifferentInstanceClocks() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "1000");
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        // The leader fires 600 ms later for the same manual trigger, as each instance uses its own clock.
        shardingService.shardingIfNecessary(1600L);
        assertTrue(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("1000"));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertReshardWhenDeferredRecordIsLaterThanLeaderBeyondTolerance() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "2000");
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        // A record which is further ahead of the leader than the tolerance is stale, so the leader applies the sharding strategy.
        shardingService.shardingIfNecessary(1000L);
        assertFalse(shardingService.isNeedSharding());
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 2)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertKeepPreviousShardingResultWhenDeferredRecordIsOverwrittenWhileLeaderWaitsForRunningItems() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        ExecutionService executionService = mock(ExecutionService.class);
        ReflectionUtils.setFieldValue(shardingService, "executionService", executionService);
        AtomicInteger runningItemChecks = new AtomicInteger();
        when(executionService.hasRunningItems()).thenAnswer(invocation -> {
            int check = runningItemChecks.incrementAndGet();
            if (1 == check) {
                // Another job instance gives up for this fire and goes on with the previous sharding result while the leader waits for a running item.
                regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "1000");
                return true;
            }
            if (2 == check) {
                // The other job instance fires again while the leader still waits, and overwrites the deferred record with a later fire time.
                regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "11000");
                return true;
            }
            return false;
        });
        shardingService.shardingIfNecessary(1000L);
        // The deferred record was written after this sharding started, so the leader keeps the previous result although its fire time is beyond the tolerance.
        assertTrue(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("11000"));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertKeepPreviousShardingResultWhenAnotherInstanceDefersWhileShardingStrategyRuns() {
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        JobShardingStrategy jobShardingStrategy = mock(JobShardingStrategy.class);
        when(jobShardingStrategy.sharding(any(), eq(JOB_NAME), eq(3))).thenAnswer(invocation -> {
            // Another job instance defers with a later fire time while the leader runs the sharding strategy, before the leader commits its new result.
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "11000");
            return Collections.singletonMap(LEADER_JOB_INSTANCE, Arrays.asList(0, 1, 2));
        });
        try (MockedStatic<TypedSPILoader> typedSPILoader = mockStatic(TypedSPILoader.class)) {
            typedSPILoader.when(() -> TypedSPILoader.getService(JobShardingStrategy.class, null)).thenReturn(jobShardingStrategy);
            shardingService.shardingIfNecessary(1000L);
        }
        // The deferred record was written after this sharding started, so the leader keeps the previous result instead of committing the new one.
        assertTrue(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("11000"));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertKeepPreviousShardingResultWhenDeferredRecordIsSlightlyLaterThanLeader() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "1001");
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        // The other job instance has fired 1 ms later for the same fire, as the clock of either job instance can be ahead.
        shardingService.shardingIfNecessary(1000L);
        assertTrue(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("1001"));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertKeepPreviousShardingResultForManualTriggerOfCronJobWithDifferentInstanceClocks() {
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration(
                "TestJob", JobConfiguration.newBuilder(JOB_NAME, 3).cron("0/1 * * * * ?").maxWaitMillis(5000L).overwrite(true).build());
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "1000");
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        // A manual trigger of a CRON job gives each job instance its own fire time, so the tolerance of the manual trigger applies.
        shardingService.shardingIfNecessary(1600L, FireTimeTolerance.forManual());
        assertTrue(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("1000"));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertGoOnWithoutWaitingWhenFireTimeIsSlightlyBeforeDeferredRecord() {
        useMaxWaitMillis(5000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "1000");
        long start = System.nanoTime();
        shardingService.shardingIfNecessary(999L);
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual < 1000L, () -> "Waited " + actual + " ms");
        assertTrue(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("1000"));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertDoNotOverwriteCommittedResultFromSlightlyLaterFireTime() throws InterruptedException {
        useMaxWaitMillis(300L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        long fireTime = 1000L;
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), String.valueOf(fireTime));
        // The leader has claimed the new sharding result for a fire time which is 1 ms later than the fire time of this job instance.
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "committed:1001");
        AtomicBoolean finished = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            shardingService.shardingIfNecessary(fireTime);
            finished.set(true);
        });
        worker.setDaemon(true);
        worker.start();
        Thread.sleep(700L);
        assertTrue(worker.isAlive());
        assertFalse(finished.get());
        assertThat(regCenter.get(jobNodePath.getFullPath(ShardingNode.DEFERRED)), is("committed:1001"));
        // The leader finishes writing the new result, which assigns only item 1 to the local instance.
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(0)), LEADER_JOB_INSTANCE.getJobInstanceId());
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(2)), LEADER_JOB_INSTANCE.getJobInstanceId());
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.NECESSARY));
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.DEFERRED));
        worker.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(worker.isAlive());
        assertTrue(finished.get());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertRemoveCommittedRecordWhenLeaderThrowsAfterCommit() {
        useMaxWaitMillis(1000L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        // A non-numeric fencing token makes increaseFencingToken throw after the leader has committed the new result.
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.FENCING_TOKEN), "not-a-number");
        long fireTime = 1000L;
        assertThrows(NumberFormatException.class, () -> shardingService.shardingIfNecessary(fireTime));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.PROCESSING)));
        assertTrue(shardingService.isNeedSharding());
        // The instance which waits for the failed leader gives up within its bounded wait and notifies the error handler.
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LEADER_JOB_INSTANCE.getJobInstanceId());
        long start = System.nanoTime();
        try (MockedStatic<WaitTimeoutNotifier> notifier = mockStatic(WaitTimeoutNotifier.class)) {
            shardingService.shardingIfNecessary(fireTime);
            notifier.verify(() -> WaitTimeoutNotifier.notifyTimeout(eq(JOB_NAME), any(JobConfiguration.class), eq("sharding to complete")));
        }
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual < 3000L, () -> "Waited " + actual + " ms");
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertStopWaitingWhenCommittedResultIsNotWritten() {
        useMaxWaitMillis(300L);
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        long fireTime = 1000L;
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.NECESSARY), "");
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.DEFERRED), "committed:" + fireTime);
        long start = System.nanoTime();
        try (MockedStatic<WaitTimeoutNotifier> notifier = mockStatic(WaitTimeoutNotifier.class)) {
            shardingService.shardingIfNecessary(fireTime);
            notifier.verify(() -> WaitTimeoutNotifier.notifyTimeout(eq(JOB_NAME), any(JobConfiguration.class), eq("sharding to complete")));
        }
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual < 3000L, () -> "Waited " + actual + " ms");
    }
    
    private void useFixedRateMillis(final long fixedRateMillis) {
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 3).fixedRateMillis(fixedRateMillis).overwrite(true).build());
    }
    
    private void useMaxWaitMillis(final long maxWaitMillis) {
        new ConfigurationService(regCenter, JOB_NAME).setUpJobConfiguration("TestJob", JobConfiguration.newBuilder(JOB_NAME, 3).maxWaitMillis(maxWaitMillis).overwrite(true).build());
    }
    
    // The leader is alive and sharding, so the worker waits for the sharding to complete. It asks whether it is the leader before it waits, when it starts to wait, and after
    // each sleep, so it has slept once it has asked three times. The state of its thread is not sampled, as the sampling and the sleeps have the same interval.
    private Thread startWorkerAndAwaitItWaiting() {
        LeaderService leaderService = spy(new LeaderService(regCenter, JOB_NAME));
        ReflectionUtils.setFieldValue(shardingService, "leaderService", leaderService);
        Thread result = new Thread(shardingService::shardingIfNecessary);
        result.setDaemon(true);
        result.start();
        // The spy records the calls which the leader service makes to itself too, so only the questions of the sharding service are counted.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> mockingDetails(leaderService).getInvocations().stream()
                .filter(each -> "isLeaderUntilBlock".equals(each.getMethod().getName())).count() >= 3L);
        return result;
    }
}
