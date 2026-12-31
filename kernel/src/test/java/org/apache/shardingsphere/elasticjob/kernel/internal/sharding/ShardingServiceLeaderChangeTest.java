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
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerStatus;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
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
        shardingService.shardingIfNecessary();
        final List<Integer> previousItems = shardingService.getShardingItems(LOCAL_JOB_INSTANCE.getJobInstanceId());
        String configPath = jobNodePath.getFullPath("config");
        String config = regCenter.get(configPath);
        // The type is written directly, as storing a configuration with an unknown type is rejected.
        regCenter.persist(configPath, config + "jobShardingStrategyType: UNKNOWN\n");
        regCenter.persist(jobNodePath.getFullPath(ShardingNode.NECESSARY), "");
        shardingService.shardingIfNecessary();
        assertThat(shardingService.getShardingItems(LOCAL_JOB_INSTANCE.getJobInstanceId()), is(previousItems));
        assertTrue(shardingService.isNeedSharding());
        assertTrue(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.PROCESSING)));
        regCenter.persist(configPath, config);
        shardingService.shardingIfNecessary();
        assertFalse(shardingService.isNeedSharding());
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertStopWaitingSoonForShardingWhichHasFailed() {
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), "");
        long start = System.nanoTime();
        shardingService.shardingIfNecessary();
        long actual = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(actual >= 1000L && actual < 10000L, () -> "Waited " + actual + " ms");
        assertTrue(shardingService.isNeedSharding());
    }
    
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertDoNotRunItemTwiceWhenFailedShardingStrategyWorksAgainForSameFire() {
        regCenter.remove(jobNodePath.getFullPath(ShardingNode.PROCESSING));
        for (int i = 0; i < 3; i++) {
            regCenter.persist(jobNodePath.getFullPath(ShardingNode.getInstanceNode(i)), LOCAL_JOB_INSTANCE.getJobInstanceId());
        }
        regCenter.persistEphemeral(jobNodePath.getFullPath(ShardingNode.FAILED), "");
        shardingService.shardingIfNecessary();
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        // The local instance is elected as the leader, and its retry of the sharding strategy succeeds.
        regCenter.persistEphemeral(jobNodePath.getFullPath("leader/election/instance"), LOCAL_JOB_INSTANCE.getJobInstanceId());
        shardingService.shardingIfNecessary();
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(0, 1, 2)));
        assertTrue(shardingService.isNeedSharding());
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.FAILED)));
        assertFalse(regCenter.isExisted(jobNodePath.getFullPath(ShardingNode.DEFERRED)));
        // The next fire applies the new sharding result.
        shardingService.shardingIfNecessary();
        assertFalse(shardingService.isNeedSharding());
        assertThat(shardingService.getLocalShardingItems(), is(Arrays.asList(1)));
        assertThat(shardingService.getShardingItems(LEADER_JOB_INSTANCE.getJobInstanceId()), is(Arrays.asList(0, 2)));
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
