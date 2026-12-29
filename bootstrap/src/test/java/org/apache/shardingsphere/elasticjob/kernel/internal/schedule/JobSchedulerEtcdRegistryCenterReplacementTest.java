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
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.etcd.EtcdConfiguration;
import org.apache.shardingsphere.elasticjob.reg.etcd.EtcdRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.any;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

// It is skipped if there is no Docker, or Docker does not run Linux containers, for example on the Windows and macOS runners of GitHub Actions.
@EnabledIf("isLinuxContainerAvailable")
class JobSchedulerEtcdRegistryCenterReplacementTest {
    
    private static final int CLIENT_PORT = 2379;
    
    private static GenericContainer<?> etcdContainer;
    
    static boolean isLinuxContainerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable() && "linux".equalsIgnoreCase(DockerClientFactory.instance().getInfo().getOsType());
    }
    
    @BeforeAll
    static void startEtcd() {
        etcdContainer = createEtcd();
        etcdContainer.start();
    }
    
    @AfterAll
    static void stopEtcd() {
        if (null != etcdContainer) {
            etcdContainer.stop();
        }
    }
    
    // Two client objects of one etcd, and the application closes the old one before it creates the newer scheduler.
    @Test
    @Timeout(120)
    void assertExecutionIsNotInterruptedWhenClosedClientSharesStore() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        SimpleJob job = shardingContext -> {
            started.countDown();
            try {
                release.await(60L, TimeUnit.SECONDS);
            } catch (final InterruptedException ex) {
                interrupted.countDown();
            }
        };
        JobConfiguration jobConfig = JobConfiguration.newBuilder("closed_client_job", 1).cron("0 0 0 1 1 ? 2099").overwrite(true).build();
        EtcdRegistryCenter oldCenter = createRegistryCenter();
        EtcdRegistryCenter newCenter = createRegistryCenter();
        try {
            JobScheduler oldScheduler = new JobScheduler(oldCenter, job, jobConfig);
            oldScheduler.getJobScheduleController().scheduleJob(jobConfig);
            triggerOnceShardingIsNecessary(oldCenter, oldScheduler, jobConfig.getJobName());
            assertTrue(started.await(30L, TimeUnit.SECONDS));
            oldCenter.close();
            JobScheduler newScheduler = new JobScheduler(newCenter, job, jobConfig);
            assertFalse(interrupted.await(5L, TimeUnit.SECONDS));
            release.countDown();
            newScheduler.shutdown();
        } finally {
            release.countDown();
            oldCenter.close();
            newCenter.close();
        }
    }
    
    // The etcd of the old scheduler stops answering after the cleanup has found it answering.
    @Test
    @Timeout(120)
    void assertNewSchedulerIsShutDownWhileOldEtcdStopsAnsweringDuringCleanup() throws InterruptedException {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("unanswering_etcd_job", 1).cron("0 0 0 1 1 ? 2099").overwrite(true).build();
        SimpleJob job = shardingContext -> {
        };
        try (GenericContainer<?> otherContainer = createEtcd()) {
            otherContainer.start();
            EtcdRegistryCenter realOldCenter = createRegistryCenter();
            CoordinatorRegistryCenter oldCenter = spy(realOldCenter);
            EtcdRegistryCenter newCenter = createRegistryCenter(otherContainer);
            CountDownLatch paused = new CountDownLatch(1);
            AtomicBoolean pausing = new AtomicBoolean();
            doAnswer(invocation -> {
                Object result = invocation.callRealMethod();
                if (Thread.currentThread().getName().startsWith("elasticjob-left-registry-center-") && pausing.compareAndSet(false, true)) {
                    etcdContainer.getDockerClient().pauseContainerCmd(etcdContainer.getContainerId()).exec();
                    paused.countDown();
                }
                return result;
            }).when(oldCenter).getChildrenKeys("/");
            try {
                new JobScheduler(oldCenter, job, jobConfig);
                JobScheduler newScheduler = new JobScheduler(newCenter, job, jobConfig);
                assertTrue(paused.await(30L, TimeUnit.SECONDS));
                // Let the cleanup call the etcd which does not answer.
                Thread.sleep(1000L);
                CompletableFuture.runAsync(newScheduler::shutdown).get(15L, TimeUnit.SECONDS);
            } catch (final ExecutionException | TimeoutException ex) {
                throw new AssertionError("The newer scheduler is not shut down.", ex);
            } finally {
                if (0L == paused.getCount()) {
                    etcdContainer.getDockerClient().unpauseContainerCmd(etcdContainer.getContainerId()).exec();
                }
                realOldCenter.close();
                newCenter.close();
            }
        }
    }
    
    // The only job of the registry center is removed from it, so that it lists none, as one which does not answer.
    @Test
    @Timeout(120)
    void assertExecutionIsInterruptedWhenOnlyJobIsRemovedFromOldRegistryCenter() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        SimpleJob longJob = shardingContext -> {
            started.countDown();
            try {
                Thread.sleep(60000L);
            } catch (final InterruptedException ex) {
                interrupted.countDown();
            }
        };
        JobConfiguration jobConfig = JobConfiguration.newBuilder("only_removed_job", 1).cron("0 0 0 1 1 ? 2099").overwrite(true).build();
        // The provider does not separate namespaces, so another etcd is needed for data which is apart.
        try (GenericContainer<?> otherContainer = createEtcd()) {
            otherContainer.start();
            EtcdRegistryCenter oldCenter = createRegistryCenter();
            EtcdRegistryCenter newCenter = createRegistryCenter(otherContainer);
            try {
                // The other tests leave their jobs behind.
                oldCenter.getChildrenKeys("/").forEach(each -> oldCenter.remove("/" + each));
                JobScheduler oldScheduler = new JobScheduler(oldCenter, longJob, jobConfig);
                oldScheduler.getJobScheduleController().scheduleJob(jobConfig);
                triggerOnceShardingIsNecessary(oldCenter, oldScheduler, jobConfig.getJobName());
                assertTrue(started.await(30L, TimeUnit.SECONDS));
                // The listeners of the old scheduler react to the removal too, which is not what is tested here.
                oldCenter.removeDataListeners("/only_removed_job");
                oldCenter.remove("/only_removed_job");
                SimpleJob job = shardingContext -> {
                };
                final JobScheduler newScheduler = new JobScheduler(newCenter, job, jobConfig);
                assertTrue(interrupted.await(30L, TimeUnit.SECONDS));
                // The cleanup writes a node at the root for a moment, to tell an empty registry center from an unreachable one.
                Awaitility.await().atMost(30L, TimeUnit.SECONDS)
                        .until(() -> Thread.getAllStackTraces().keySet().stream().noneMatch(each -> each.getName().equals("elasticjob-left-registry-center-only_removed_job")));
                // The finishing execution may write to the removed job, which it removes again at once.
                Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> oldCenter.getChildrenKeys("/").isEmpty());
                newScheduler.shutdown();
            } finally {
                oldCenter.close();
                newCenter.close();
            }
        }
    }
    
    // The write of the graceful shutdown list fails with an unknown outcome, and etcd applies it after a newer scheduler of the same data has registered.
    @Test
    @Timeout(120)
    void assertLateWriteOfGracefulShutdownListDoesNotListItemsForNewerScheduler() throws InterruptedException {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("late_write_job", 1).cron("0 0 0 1 1 ? 2099").overwrite(true).failover(false).monitorExecution(false).build();
        CountDownLatch started = new CountDownLatch(1);
        SimpleJob longJob = shardingContext -> {
            started.countDown();
            try {
                Thread.sleep(60000L);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        };
        SimpleJob job = shardingContext -> {
        };
        try (GenericContainer<?> otherContainer = createEtcd()) {
            otherContainer.start();
            EtcdRegistryCenter realOldCenter = createRegistryCenter();
            CoordinatorRegistryCenter oldCenter = spy(realOldCenter);
            EtcdRegistryCenter newCenter = createRegistryCenter(otherContainer);
            EtcdRegistryCenter sameData = createRegistryCenter();
            AtomicReference<Object[]> lost = new AtomicReference<>();
            CountDownLatch losing = new CountDownLatch(1);
            CountDownLatch registered = new CountDownLatch(1);
            doAnswer(invocation -> {
                if (!"0,".equals(invocation.getArgument(2)) || !lost.compareAndSet(null, invocation.getArguments().clone())) {
                    return invocation.callRealMethod();
                }
                losing.countDown();
                registered.await(30L, TimeUnit.SECONDS);
                throw new IllegalStateException("Timed out.");
            }).when(oldCenter).compareAndSet(contains("/graceful-shutdown/"), any(), anyString(), anyBoolean());
            try {
                JobScheduler oldScheduler = new JobScheduler(oldCenter, longJob, jobConfig);
                oldScheduler.getJobScheduleController().scheduleJob(jobConfig);
                triggerOnceShardingIsNecessary(oldCenter, oldScheduler, jobConfig.getJobName());
                assertTrue(started.await(30L, TimeUnit.SECONDS));
                new JobScheduler(newCenter, job, jobConfig);
                assertTrue(losing.await(30L, TimeUnit.SECONDS));
                final JobScheduler returned = new JobScheduler(sameData, job, jobConfig);
                registered.countDown();
                Awaitility.await().atMost(30L, TimeUnit.SECONDS)
                        .until(() -> Thread.getAllStackTraces().keySet().stream().noneMatch(each -> each.getName().equals("elasticjob-left-registry-center-late_write_job")));
                Object[] write = lost.get();
                assertFalse(sameData.compareAndSet((String) write[0], (String) write[1], (String) write[2], (Boolean) write[3]));
                assertFalse(sameData.isExisted((String) write[0]));
                returned.shutdown();
            } finally {
                registered.countDown();
                realOldCenter.close();
                newCenter.close();
                sameData.close();
            }
        }
    }
    
    private static GenericContainer<?> createEtcd() {
        return new GenericContainer<>(DockerImageName.parse("quay.io/coreos/etcd:v3.5.18"))
                .withExposedPorts(CLIENT_PORT)
                .withCommand("etcd", "--advertise-client-urls", "http://0.0.0.0:2379", "--listen-client-urls", "http://0.0.0.0:2379")
                .waitingFor(Wait.forLogMessage(".*ready to serve client requests.*", 1));
    }
    
    // The job is marked to be sharded by a listener, which is notified asynchronously. An execution which is triggered before that has no sharding item to run.
    private void triggerOnceShardingIsNecessary(final CoordinatorRegistryCenter registryCenter, final JobScheduler scheduler, final String jobName) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> registryCenter.isExisted("/" + jobName + "/leader/sharding/necessary"));
        scheduler.getJobScheduleController().triggerJob();
    }
    
    private EtcdRegistryCenter createRegistryCenter() {
        return createRegistryCenter(etcdContainer);
    }
    
    private EtcdRegistryCenter createRegistryCenter(final GenericContainer<?> container) {
        EtcdRegistryCenter result = new EtcdRegistryCenter(new EtcdConfiguration("http://127.0.0.1:" + container.getMappedPort(CLIENT_PORT), "replacement"));
        result.init();
        return result;
    }
}
