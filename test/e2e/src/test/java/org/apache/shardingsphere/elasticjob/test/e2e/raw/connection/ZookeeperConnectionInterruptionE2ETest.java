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
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A running sharding item is not interrupted by an interruption of the connection which the session survives, and it is interrupted before the session expires
 * otherwise, so before another job instance can take it over.
 */
class ZookeeperConnectionInterruptionE2ETest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    // The session counts as lost a quarter of this after the connection is found interrupted.
    private static final int SESSION_TIMEOUT_MILLISECONDS = 24000;
    
    private final String jobName = System.nanoTime() + "_test_job";
    
    private final BlockingJob job = new BlockingJob();
    
    private ZookeeperTcpProxy proxy;
    
    private CoordinatorRegistryCenter registryCenter;
    
    // Not through the proxy, so it sees the registry center as the other job instances do.
    private CoordinatorRegistryCenter directRegistryCenter;
    
    private OneOffJobBootstrap jobBootstrap;
    
    @BeforeEach
    void setUp() throws IOException {
        EMBED_TESTING_SERVER.start();
        proxy = new ZookeeperTcpProxy(EMBED_TESTING_SERVER.getConnectionString());
        registryCenter = createRegistryCenter(proxy.getConnectString());
        directRegistryCenter = createRegistryCenter(EMBED_TESTING_SERVER.getConnectionString());
        jobBootstrap = new OneOffJobBootstrap(registryCenter, job, JobConfiguration.newBuilder(jobName, 1).failover(true).overwrite(true).build());
        jobBootstrap.execute();
        Uninterruptibles.awaitUninterruptibly(job.started, 10L, TimeUnit.SECONDS);
    }
    
    private CoordinatorRegistryCenter createRegistryCenter(final String connectString) {
        ZookeeperConfiguration zookeeperConfig = new ZookeeperConfiguration(connectString, "zkConnectionInterruptionTestCenter");
        zookeeperConfig.setSessionTimeoutMilliseconds(SESSION_TIMEOUT_MILLISECONDS);
        zookeeperConfig.setConnectionTimeoutMilliseconds(30000);
        CoordinatorRegistryCenter result = new ZookeeperRegistryCenter(zookeeperConfig);
        result.init();
        return result;
    }
    
    @AfterEach
    void tearDown() throws IOException {
        // The connection is allowed again, so that the job can be shut down through the registry center.
        proxy.allowConnections();
        job.released.countDown();
        jobBootstrap.shutdown();
        ReflectionUtils.setFieldValue(JobRegistry.getInstance(), "instance", null);
        registryCenter.close();
        directRegistryCenter.close();
        proxy.close();
    }
    
    @Test
    void assertRunningShardingItemIsNotInterruptedByShortInterruption() {
        proxy.dropConnections();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !isConnectionAvailable());
        proxy.allowConnections();
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(this::isConnectionAvailable);
        // Past the time at which the session would have counted as lost.
        Uninterruptibles.sleepUninterruptibly(SESSION_TIMEOUT_MILLISECONDS / 4 + 1000L, TimeUnit.MILLISECONDS);
        assertFalse(job.interrupted, "The running sharding item is interrupted, although the session is kept.");
        job.released.countDown();
        assertTrue(Uninterruptibles.awaitUninterruptibly(job.completed, 10L, TimeUnit.SECONDS));
    }
    
    @Test
    void assertRunningShardingItemIsInterruptedBeforeSessionExpires() {
        String instancePath = "/" + jobName + "/instances/" + JobRegistry.getInstance().getJobInstance(jobName).getJobInstanceId();
        assertTrue(directRegistryCenter.isExisted(instancePath));
        proxy.dropConnections();
        Awaitility.await().atMost(SESSION_TIMEOUT_MILLISECONDS / 2, TimeUnit.MILLISECONDS).until(() -> job.interrupted);
        // The other job instances still see this one, so none of them has taken the sharding item over.
        assertTrue(directRegistryCenter.isExisted(instancePath), "The session has expired before the running sharding item is interrupted.");
    }
    
    @Test
    void assertFailoverInterruptedWhileSessionIsKeptRunsAgain() {
        // The sharding item which another job instance, which has crashed, was executing. It is taken over once the current execution has ended.
        directRegistryCenter.persist("/" + jobName + "/leader/failover/items/0", "");
        job.released.countDown();
        assertTrue(Uninterruptibles.awaitUninterruptibly(job.failoverStarted, 10L, TimeUnit.SECONDS));
        proxy.dropConnections();
        Awaitility.await().atMost(SESSION_TIMEOUT_MILLISECONDS / 2, TimeUnit.MILLISECONDS).until(() -> job.failoverInterrupted);
        proxy.allowConnections();
        // Nobody else runs the sharding item, as the session is kept, so this instance runs it again.
        assertTrue(Uninterruptibles.awaitUninterruptibly(job.failoverCompleted, 20L, TimeUnit.SECONDS));
    }
    
    private boolean isConnectionAvailable() {
        return JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent();
    }
    
    static final class BlockingJob implements SimpleJob {
        
        private final CountDownLatch started = new CountDownLatch(1);
        
        private final CountDownLatch released = new CountDownLatch(1);
        
        private final CountDownLatch completed = new CountDownLatch(1);
        
        private volatile boolean interrupted;
        
        private final CountDownLatch failoverStarted = new CountDownLatch(1);
        
        private final CountDownLatch failoverCompleted = new CountDownLatch(1);
        
        private volatile boolean failoverInterrupted;
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            if (shardingContext.getTaskId().contains("@-@FAILOVER@-@")) {
                executeFailover();
                return;
            }
            started.countDown();
            try {
                released.await();
            } catch (final InterruptedException ex) {
                interrupted = true;
                Thread.currentThread().interrupt();
                return;
            }
            completed.countDown();
        }
        
        // The first failover runs until it is interrupted, and the next one completes.
        private void executeFailover() {
            if (0L == failoverStarted.getCount()) {
                failoverCompleted.countDown();
                return;
            }
            failoverStarted.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (final InterruptedException ex) {
                failoverInterrupted = true;
                Thread.currentThread().interrupt();
            }
        }
    }
}
