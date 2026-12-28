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

import org.apache.curator.test.TestingServer;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.listeners.SchedulerListenerSupport;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// A newer scheduler of a job which uses another registry center, while the older one has written to its own.
class JobSchedulerRegistryCenterReplacementTest {
    
    private final Collection<ZookeeperRegistryCenter> registryCenters = new ArrayList<>();
    
    private final SimpleJob job = shardingContext -> {
    };
    
    private TestingServer oldServer;
    
    private TestingServer newServer;
    
    @BeforeEach
    void setUp() throws Exception {
        oldServer = new TestingServer();
        newServer = new TestingServer();
    }
    
    @AfterEach
    void tearDown() throws IOException {
        registryCenters.forEach(ZookeeperRegistryCenter::close);
        oldServer.close();
        newServer.close();
    }
    
    @Test
    @Timeout(120)
    void assertNewSchedulerDoesNotWaitForUnreachableRegistryCenterOfOldOne() throws Exception {
        JobConfiguration jobConfig = createJobConfiguration("unreachable_center_job");
        ZookeeperRegistryCenter oldCenter = createRegistryCenter(oldServer, "old");
        new JobScheduler(oldCenter, job, jobConfig);
        ZookeeperRegistryCenter newCenter = createRegistryCenter(newServer, "new");
        oldServer.stop();
        long startedAt = System.nanoTime();
        final JobScheduler newScheduler = new JobScheduler(newCenter, job, jobConfig);
        // A call of the unreachable registry center blocks for longer than this.
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startedAt) < 15L);
        oldServer.restart();
        awaitNoInstanceAndLeader(oldCenter, "unreachable_center_job");
        newScheduler.shutdown();
    }
    
    // The application shuts the old scheduler down while it creates the new one.
    @Test
    @Timeout(120)
    void assertShutdownWhichOverlapsReplacementLeavesNothingInOldRegistryCenter() throws InterruptedException, ExecutionException, TimeoutException, SchedulerException {
        JobConfiguration jobConfig = createJobConfiguration("overlapping_shutdown_job");
        ZookeeperRegistryCenter oldCenter = createRegistryCenter(oldServer, "old");
        JobScheduler oldScheduler = new JobScheduler(oldCenter, job, jobConfig);
        CountDownLatch shuttingDown = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        Scheduler quartzScheduler = (Scheduler) ReflectionUtils.getFieldValue(oldScheduler.getJobScheduleController(), "scheduler");
        quartzScheduler.getListenerManager().addSchedulerListener(new SchedulerListenerSupport() {
            
            @Override
            public void schedulerShuttingdown() {
                shuttingDown.countDown();
                try {
                    proceed.await(30L, TimeUnit.SECONDS);
                } catch (final InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        final CompletableFuture<Void> oldShutdown = CompletableFuture.runAsync(oldScheduler::shutdown);
        assertTrue(shuttingDown.await(30L, TimeUnit.SECONDS));
        ZookeeperRegistryCenter newCenter = createRegistryCenter(newServer, "new");
        final CompletableFuture<JobScheduler> creation = CompletableFuture.supplyAsync(() -> new JobScheduler(newCenter, job, jobConfig));
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> newCenter.isExisted("/overlapping_shutdown_job/leader/election/instance"));
        proceed.countDown();
        oldShutdown.get(30L, TimeUnit.SECONDS);
        JobScheduler newScheduler = creation.get(30L, TimeUnit.SECONDS);
        awaitNoInstanceAndLeader(oldCenter, "overlapping_shutdown_job");
        newScheduler.shutdown();
    }
    
    @Test
    @Timeout(120)
    void assertJobRemovedFromOldRegistryCenterIsNotCreatedAgain() throws InterruptedException {
        JobConfiguration jobConfig = createJobConfiguration("removed_job");
        ZookeeperRegistryCenter oldCenter = createRegistryCenter(oldServer, "old");
        final JobScheduler oldScheduler = new JobScheduler(oldCenter, job, jobConfig);
        // The listeners of the old scheduler react to the removal too, which is not what is tested here.
        oldCenter.removeDataListeners("/removed_job");
        oldCenter.remove("/removed_job");
        final JobScheduler newScheduler = new JobScheduler(createRegistryCenter(newServer, "new"), job, jobConfig);
        oldScheduler.shutdown();
        awaitCleanup("removed_job");
        assertFalse(oldCenter.isExisted("/removed_job"));
        newScheduler.shutdown();
    }
    
    private void awaitCleanup(final String jobName) {
        Awaitility.await().atMost(60L, TimeUnit.SECONDS).pollDelay(1L, TimeUnit.SECONDS).until(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(each -> each.getName().equals("elasticjob-left-registry-center-" + jobName)));
    }
    
    private void awaitNoInstanceAndLeader(final ZookeeperRegistryCenter registryCenter, final String jobName) {
        Awaitility.await().atMost(60L, TimeUnit.SECONDS).ignoreExceptions().until(() -> registryCenter.isExisted("/" + jobName)
                && registryCenter.getChildrenKeys("/" + jobName + "/instances").isEmpty() && !registryCenter.isExisted("/" + jobName + "/leader/election/instance"));
    }
    
    private JobConfiguration createJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").overwrite(true).build();
    }
    
    private ZookeeperRegistryCenter createRegistryCenter(final TestingServer server, final String namespace) {
        ZookeeperConfiguration config = new ZookeeperConfiguration(server.getConnectString(), namespace);
        config.setSessionTimeoutMilliseconds(8000);
        config.setConnectionTimeoutMilliseconds(5000);
        ZookeeperRegistryCenter result = new ZookeeperRegistryCenter(config);
        result.init();
        registryCenters.add(result);
        return result;
    }
}
