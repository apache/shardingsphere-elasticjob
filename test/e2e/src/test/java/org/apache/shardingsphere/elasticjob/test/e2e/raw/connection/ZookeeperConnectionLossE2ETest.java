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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.connection;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import com.google.common.util.concurrent.Uninterruptibles;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZookeeperConnectionLossE2ETest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private final String jobName = System.nanoTime() + "_test_job";
    
    private final ConnectionRecordingJob job = new ConnectionRecordingJob();
    
    private ZookeeperTcpProxy proxy;
    
    private CoordinatorRegistryCenter registryCenter;
    
    private ScheduleJobBootstrap jobBootstrap;
    
    @BeforeEach
    void setUp() throws IOException {
        EMBED_TESTING_SERVER.start();
        proxy = new ZookeeperTcpProxy(EMBED_TESTING_SERVER.getConnectionString());
        ZookeeperConfiguration zookeeperConfig = new ZookeeperConfiguration(proxy.getConnectString(), "zkConnectionLossTestCenter");
        zookeeperConfig.setConnectionTimeoutMilliseconds(30000);
        registryCenter = new ZookeeperRegistryCenter(zookeeperConfig);
        registryCenter.init();
        jobBootstrap = new ScheduleJobBootstrap(registryCenter, job, JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").overwrite(true).build());
        jobBootstrap.schedule();
    }
    
    @AfterEach
    void tearDown() throws IOException {
        // The connection is allowed again, so that the job can be shut down through the registry center.
        proxy.allowConnections();
        jobBootstrap.shutdown();
        ReflectionUtils.setFieldValue(JobRegistry.getInstance(), "instance", null);
        registryCenter.close();
        proxy.close();
    }
    
    @Test
    void assertJobPausesAndResumesAfterConnectionIsLost() {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> job.getFencingTokens().size() >= 2);
        final long connectionVersionBeforeLoss = getConnectionVersion();
        // The proxy drops the TCP connections of the registry center client, so the ZooKeeper connection of the job is lost for real.
        proxy.dropConnections();
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> !isConnectionAvailable());
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().getJobScheduleController(jobName).isPaused());
        // The job is paused while its connection is unavailable. An execution which was started before the pause has returned after one second.
        Uninterruptibles.sleepUninterruptibly(1L, TimeUnit.SECONDS);
        final int executionsDuringOutage = job.getFencingTokens().size();
        Uninterruptibles.sleepUninterruptibly(3L, TimeUnit.SECONDS);
        assertThat(job.getFencingTokens().size(), is(executionsDuringOutage));
        proxy.allowConnections();
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(this::isConnectionAvailable);
        assertTrue(getConnectionVersion() > connectionVersionBeforeLoss, "The registry center connection of the job is not re-established after the loss.");
        final int executionsAfterReconnect = job.getFencingTokens().size();
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> job.getFencingTokens().size() >= executionsAfterReconnect + 2);
        assertFalse(JobRegistry.getInstance().isShutdown(jobName), "The job is shut down by the connection loss.");
        // Reconnecting re-creates the instance node of the job, which the other job instances see as leaving and joining, so the job may be resharded after
        // the loss. The fencing tokens of the executions never decrease, whether or not the job has been resharded.
        assertFencingTokensNeverDecrease(job.getFencingTokens());
    }
    
    private boolean isConnectionAvailable() {
        return JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent();
    }
    
    private long getConnectionVersion() {
        return JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).getAsLong();
    }
    
    private void assertFencingTokensNeverDecrease(final List<Long> fencingTokens) {
        for (int i = 1; i < fencingTokens.size(); i++) {
            assertTrue(fencingTokens.get(i) >= fencingTokens.get(i - 1), String.format("The fencing token decreases from %d to %d.", fencingTokens.get(i - 1), fencingTokens.get(i)));
        }
    }
    
    static final class ConnectionRecordingJob implements SimpleJob {
        
        private final List<Long> fencingTokens = new CopyOnWriteArrayList<>();
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            fencingTokens.add(shardingContext.getFencingToken());
        }
        
        List<Long> getFencingTokens() {
            return fencingTokens;
        }
    }
}
