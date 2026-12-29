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

package org.apache.shardingsphere.elasticjob.bootstrap.type;

import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerKey;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class JobBootstrapShutdownTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static ZookeeperRegistryCenter zkRegCenter;
    
    @BeforeAll
    static void init() {
        EMBED_TESTING_SERVER.start();
        zkRegCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), JobBootstrapShutdownTest.class.getSimpleName()));
        zkRegCenter.init();
    }
    
    @AfterAll
    static void tearDown() {
        zkRegCenter.close();
    }
    
    @Test
    void assertShutdownScheduleJobTwice() {
        String jobName = "test_schedule_job_shutdown_twice";
        CoordinatorRegistryCenter regCenter = spy(zkRegCenter);
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").build());
        bootstrap.schedule();
        // Creating the scheduler also removes the listeners of the job, so only the removals of the shutdown are counted.
        clearInvocations(regCenter);
        assertFalse(JobRegistry.getInstance().isShutdown(jobName));
        bootstrap.shutdown();
        bootstrap.shutdown();
        assertTrue(JobRegistry.getInstance().isShutdown(jobName));
        verify(regCenter, times(1)).removeDataListeners("/" + jobName);
    }
    
    @Test
    void assertShutdownOneOffJobTwice() {
        String jobName = "test_one_off_job_shutdown_twice";
        CoordinatorRegistryCenter regCenter = spy(zkRegCenter);
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).build());
        // Creating the scheduler also removes the listeners of the job, so only the removals of the shutdown are counted.
        clearInvocations(regCenter);
        assertFalse(JobRegistry.getInstance().isShutdown(jobName));
        bootstrap.shutdown();
        bootstrap.shutdown();
        assertTrue(JobRegistry.getInstance().isShutdown(jobName));
        verify(regCenter, times(1)).removeDataListeners("/" + jobName);
    }
    
    @Test
    void assertShutdownIsNotRepeatedAfterFailure() {
        String jobName = "test_schedule_job_shutdown_not_repeated_after_failure";
        CoordinatorRegistryCenter regCenter = spy(zkRegCenter);
        AtomicBoolean unavailable = new AtomicBoolean();
        // The stub is set up before the bootstrap starts its reconcile thread, which calls the registry center concurrently. Stubbing the spy while another thread
        // calls it loses the stub, and the removal then runs for real, which made this test flaky.
        doAnswer(invocation -> {
            if (unavailable.get()) {
                throw new RegException(new IllegalStateException("Registry center is unavailable"));
            }
            return null;
        }).when(regCenter).removeDataListeners("/" + jobName);
        // The cron never fires during the test, so no execution runs while the shutdown is checked.
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").build());
        bootstrap.schedule();
        try {
            // The failure below is only raised if the shutdown removes the listeners, which needs the scheduler of the bootstrap to be the current one of the job.
            assertSame(((JobScheduler) ReflectionUtils.getFieldValue(bootstrap, "jobScheduler")).getJobScheduleController(),
                    JobRegistry.getInstance().getJobScheduleController(jobName));
            clearInvocations(regCenter);
            unavailable.set(true);
            assertThrows(RegException.class, bootstrap::shutdown);
            assertDoesNotThrow(bootstrap::shutdown);
            verify(regCenter, times(1)).removeDataListeners("/" + jobName);
        } finally {
            JobRegistry.getInstance().shutdown(jobName);
        }
    }
    
    @Test
    void assertShutdownOfOldSchedulerKeepsInstanceOfNewScheduler() throws SchedulerException {
        String jobName = "test_schedule_job_shutdown_old_keeps_new";
        ScheduleJobBootstrap oldBootstrap = new ScheduleJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").build());
        oldBootstrap.schedule();
        Scheduler oldQuartzScheduler = findQuartzScheduler(jobName);
        ScheduleJobBootstrap newBootstrap = new ScheduleJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").build());
        newBootstrap.schedule();
        Scheduler newQuartzScheduler = findQuartzScheduler(jobName);
        try {
            oldBootstrap.shutdown();
            // The Quartz scheduler of the new scheduler must keep running, as it is not the one of the old scheduler, which shares nothing with it.
            assertNotSame(oldQuartzScheduler, newQuartzScheduler);
            assertFalse(newQuartzScheduler.isShutdown());
            // The new scheduler is the current one of the job, so the instance it registered must stay in the registry center.
            assertFalse(JobRegistry.getInstance().isShutdown(jobName));
            assertFalse(zkRegCenter.getChildrenKeys("/" + jobName + "/instances").isEmpty());
        } finally {
            newBootstrap.shutdown();
        }
    }
    
    @Test
    void assertScheduleBootstrapsOfSameJobWhichAreCreatedBeforeEitherIsScheduled() throws SchedulerException {
        String jobName = "test_schedule_job_two_bootstraps_created_first";
        JobConfiguration jobConfig = JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").build();
        // The order of issue #2012: the second bootstrap is created before the first one is scheduled, so it has replaced the first one by then.
        ScheduleJobBootstrap firstBootstrap = new ScheduleJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
        }, jobConfig);
        ScheduleJobBootstrap secondBootstrap = new ScheduleJobBootstrap(zkRegCenter, (SimpleJob) shardingContext -> {
        }, jobConfig);
        Scheduler currentQuartzScheduler = findQuartzScheduler(jobName);
        try {
            // The replaced bootstrap does not schedule the job, and the one which replaced it does.
            assertDoesNotThrow(() -> {
                firstBootstrap.schedule();
                secondBootstrap.schedule();
            });
            assertTrue(currentQuartzScheduler.isStarted());
            assertTrue(currentQuartzScheduler.checkExists(TriggerKey.triggerKey(jobName)));
            // The shutdown of the replaced bootstrap leaves the one which replaced it running.
            assertDoesNotThrow(firstBootstrap::shutdown);
            assertFalse(currentQuartzScheduler.isShutdown());
            assertFalse(JobRegistry.getInstance().isShutdown(jobName));
            assertFalse(zkRegCenter.getChildrenKeys("/" + jobName + "/instances").isEmpty());
        } finally {
            secondBootstrap.shutdown();
        }
        assertTrue(currentQuartzScheduler.isShutdown());
        assertTrue(JobRegistry.getInstance().isShutdown(jobName));
    }
    
    @Test
    void assertShutdownAfterRegistryCenterClosed() {
        String jobName = "test_schedule_job_shutdown_after_registry_center_closed";
        ZookeeperRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), JobBootstrapShutdownTest.class.getSimpleName()));
        regCenter.init();
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").build());
        bootstrap.schedule();
        regCenter.close();
        assertDoesNotThrow(bootstrap::shutdown);
        assertTrue(JobRegistry.getInstance().isShutdown(jobName));
    }
    
    private Scheduler findQuartzScheduler(final String jobName) {
        return (Scheduler) ReflectionUtils.getFieldValue(JobRegistry.getInstance().getJobScheduleController(jobName), "scheduler");
    }
}
