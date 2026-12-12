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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.ipv6;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.env.IpUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.context.TaskContext;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerStatus;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.internal.snapshot.SnapshotService;
import org.apache.shardingsphere.elasticjob.lifecycle.api.JobOperateAPI;
import org.apache.shardingsphere.elasticjob.lifecycle.api.JobStatisticsAPI;
import org.apache.shardingsphere.elasticjob.lifecycle.api.ServerStatisticsAPI;
import org.apache.shardingsphere.elasticjob.lifecycle.api.ShardingStatisticsAPI;
import org.apache.shardingsphere.elasticjob.lifecycle.domain.JobBriefInfo;
import org.apache.shardingsphere.elasticjob.lifecycle.domain.JobBriefInfo.JobStatus;
import org.apache.shardingsphere.elasticjob.lifecycle.domain.ServerBriefInfo;
import org.apache.shardingsphere.elasticjob.lifecycle.domain.ShardingInfo;
import org.apache.shardingsphere.elasticjob.lifecycle.internal.operate.JobOperateAPIImpl;
import org.apache.shardingsphere.elasticjob.lifecycle.internal.statistics.JobStatisticsAPIImpl;
import org.apache.shardingsphere.elasticjob.lifecycle.internal.statistics.ServerStatisticsAPIImpl;
import org.apache.shardingsphere.elasticjob.lifecycle.internal.statistics.ShardingStatisticsAPIImpl;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureTaskIdJobImpl;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.endsWith;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The job server IP is an IPv6 address, which is set by the instance IP property in a non-canonical form.
 * ZooKeeper is reached over IPv4 and the IPv6 address is only the text of the job server IP, so no IPv6 network is needed.
 */
class Ipv6JobInstanceE2ETest extends BaseE2ETest {
    
    private static final String CONFIGURED_IP = "2001:DB8:0:0:0:0:0:1";
    
    private static final String SERVER_IP = "2001:db8::1";
    
    private static Object originalCachedIpAddress;
    
    Ipv6JobInstanceE2ETest() {
        super(TestType.SCHEDULE, new E2EFixtureTaskIdJobImpl());
    }
    
    @BeforeAll
    static void setUpInstanceIp() {
        originalCachedIpAddress = ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedIpAddress");
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", null);
        System.setProperty(IpUtils.INSTANCE_IP, CONFIGURED_IP);
    }
    
    @AfterAll
    static void tearDownInstanceIp() {
        System.clearProperty(IpUtils.INSTANCE_IP);
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", originalCachedIpAddress);
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 3).cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").overwrite(true).build();
    }
    
    @Test
    void assertServerAndInstanceNodes() {
        String jobName = getJobName();
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        assertThat(IpUtils.getIp(), is(SERVER_IP));
        assertThat(jobInstance.getServerIp(), is(SERVER_IP));
        assertThat(jobInstance.getJobInstanceId(), startsWith(SERVER_IP + JobInstance.DELIMITER));
        String serverPath = "/" + jobName + "/servers/" + SERVER_IP;
        assertThat(getRegistryCenter().get(serverPath), is(ServerStatus.ENABLED.name()));
        assertTrue(new ServerNode(jobName).isServerPath(serverPath));
        assertTrue(new ServerNode(jobName).isLocalServerPath(serverPath));
        assertThat(getRegistryCenter().getChildrenKeys("/" + jobName + "/servers"), is(Collections.singletonList(SERVER_IP)));
        List<String> instances = getRegistryCenter().getChildrenKeys("/" + jobName + "/instances");
        assertThat(instances, is(Collections.singletonList(jobInstance.getJobInstanceId())));
        assertThat(instances.get(0), startsWith(SERVER_IP + JobInstance.DELIMITER));
        assertThat(JobInstance.parseServerIp(instances.get(0)), is(Optional.of(SERVER_IP)));
        JobInstance registeredJobInstance = YamlEngine.unmarshal(getRegistryCenter().get("/" + jobName + "/instances/" + instances.get(0)), JobInstance.class);
        assertThat(registeredJobInstance.getJobInstanceId(), is(jobInstance.getJobInstanceId()));
        assertThat(registeredJobInstance.getServerIp(), is(SERVER_IP));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(
                () -> assertThat(getRegistryCenter().get("/" + jobName + "/leader/election/instance"), is(jobInstance.getJobInstanceId())));
        assertTrue(new ServerService(getRegistryCenter(), jobName).isAvailableServer(SERVER_IP));
    }
    
    @Test
    void assertJobExecutedWithShardingItems() {
        awaitJobCompleted();
        String jobName = getJobName();
        String jobInstanceId = JobRegistry.getInstance().getJobInstance(jobName).getJobInstanceId();
        for (int i = 0; i < 3; i++) {
            assertThat(getRegistryCenter().get("/" + jobName + "/sharding/" + i + "/instance"), is(jobInstanceId));
        }
        assertThat(new ShardingService(getRegistryCenter(), jobName).getShardingItems(jobInstanceId), is(Arrays.asList(0, 1, 2)));
        Collection<String> taskIds = new ArrayList<>(((E2EFixtureTaskIdJobImpl) getElasticJob()).getTaskIds());
        assertFalse(taskIds.isEmpty());
        for (String each : taskIds) {
            TaskContext actual = TaskContext.from(each);
            assertThat(actual.getMetaInfo().getJobName(), is(jobName));
            assertThat(actual.getType(), is(ExecutionType.READY));
            assertThat(actual.getSlaveId(), is(SERVER_IP));
            assertThat(each, endsWith(JobInstance.DELIMITER + jobInstanceId));
        }
    }
    
    @Test
    void assertLifecycleStatistics() {
        awaitJobCompleted();
        String jobName = getJobName();
        JobStatisticsAPI jobStatisticsAPI = new JobStatisticsAPIImpl(getRegistryCenter());
        JobBriefInfo jobBriefInfo = jobStatisticsAPI.getJobBriefInfo(jobName);
        assertThat(jobBriefInfo.getInstanceCount(), is(1));
        assertThat(jobBriefInfo.getStatus(), is(JobStatus.OK));
        JobBriefInfo jobBriefInfoOnServer = findJobBriefInfoOnServer(jobStatisticsAPI, jobName);
        assertThat(jobBriefInfoOnServer.getInstanceCount(), is(1));
        assertThat(jobBriefInfoOnServer.getStatus(), is(JobStatus.OK));
        String jobInstanceId = JobRegistry.getInstance().getJobInstance(jobName).getJobInstanceId();
        ServerStatisticsAPI serverStatisticsAPI = new ServerStatisticsAPIImpl(getRegistryCenter());
        Optional<ServerBriefInfo> serverBriefInfo = serverStatisticsAPI.getAllServersBriefInfo().stream().filter(each -> SERVER_IP.equals(each.getServerIp())).findFirst();
        assertTrue(serverBriefInfo.isPresent());
        assertTrue(serverBriefInfo.get().getJobNames().contains(jobName));
        assertTrue(serverBriefInfo.get().getInstances().contains(jobInstanceId));
        assertThat(serverBriefInfo.get().getDisabledJobsNum().get(), is(0));
        ShardingStatisticsAPI shardingStatisticsAPI = new ShardingStatisticsAPIImpl(getRegistryCenter());
        Collection<ShardingInfo> shardingInfos = shardingStatisticsAPI.getShardingInfo(jobName);
        assertThat(shardingInfos.size(), is(3));
        for (ShardingInfo each : shardingInfos) {
            assertThat(each.getServerIp(), is(SERVER_IP));
            assertThat(each.getInstanceId(), is(jobInstanceId));
        }
    }
    
    @Test
    void assertDisableAndEnableByLifecycleApi() {
        awaitJobCompleted();
        String jobName = getJobName();
        String serverPath = "/" + jobName + "/servers/" + SERVER_IP;
        String leaderPath = "/" + jobName + "/leader/election/instance";
        CoordinatorRegistryCenter regCenter = getRegistryCenter();
        JobOperateAPI jobOperateAPI = new JobOperateAPIImpl(regCenter);
        jobOperateAPI.disable(jobName, SERVER_IP);
        assertThat(regCenter.getDirectly(serverPath), is(ServerStatus.DISABLED.name()));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertNull(regCenter.getDirectly(leaderPath)));
        ServerService serverService = new ServerService(regCenter, jobName);
        assertFalse(serverService.isEnableServer(SERVER_IP));
        assertFalse(serverService.isAvailableServer(SERVER_IP));
        JobStatisticsAPI jobStatisticsAPI = new JobStatisticsAPIImpl(regCenter);
        assertThat(jobStatisticsAPI.getJobBriefInfo(jobName).getStatus(), is(JobStatus.DISABLED));
        assertThat(findJobBriefInfoOnServer(jobStatisticsAPI, jobName).getStatus(), is(JobStatus.DISABLED));
        jobOperateAPI.enable(jobName, SERVER_IP);
        assertThat(regCenter.getDirectly(serverPath), is(ServerStatus.ENABLED.name()));
        String jobInstanceId = JobRegistry.getInstance().getJobInstance(jobName).getJobInstanceId();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertThat(regCenter.getDirectly(leaderPath), is(jobInstanceId)));
        assertTrue(serverService.isEnableServer(SERVER_IP));
        assertTrue(serverService.isAvailableServer(SERVER_IP));
        assertThat(findJobBriefInfoOnServer(jobStatisticsAPI, jobName).getStatus(), is(JobStatus.OK));
        int taskCountWhenEnabled = ((E2EFixtureTaskIdJobImpl) getElasticJob()).getTaskIds().size();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertTrue(((E2EFixtureTaskIdJobImpl) getElasticJob()).getTaskIds().size() > taskCountWhenEnabled));
    }
    
    @Test
    void assertDumpMasksIpv6() {
        awaitJobCompleted();
        String jobName = getJobName();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertTrue(getRegistryCenter().isExisted("/" + jobName + "/leader/election/instance")));
        String actual = new SnapshotService(getRegistryCenter(), 0).dumpJobDirectly(jobName);
        assertThat(actual, containsString("/" + jobName + "/servers/ip1 | " + ServerStatus.ENABLED.name()));
        assertThat(actual, containsString("serverIp: ip1\n"));
        assertThat(actual, not(containsString(SERVER_IP)));
        assertThat(actual, not(containsString(":db8")));
    }
    
    private void awaitJobCompleted() {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertThat(((E2EFixtureTaskIdJobImpl) getElasticJob()).isCompleted(), is(true)));
    }
    
    private JobBriefInfo findJobBriefInfoOnServer(final JobStatisticsAPI jobStatisticsAPI, final String jobName) {
        Optional<JobBriefInfo> result = jobStatisticsAPI.getJobsBriefInfo(SERVER_IP).stream().filter(each -> jobName.equals(each.getJobName())).findFirst();
        assertTrue(result.isPresent());
        return result.get();
    }
}
