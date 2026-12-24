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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.lastfire;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.setup.SetUpFacade;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureJobImpl;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

class ShutdownAfterLastFireE2ETest extends BaseLastFireE2ETest {
    
    private final SetUpFacade setUpFacade;
    
    ShutdownAfterLastFireE2ETest() {
        super(new E2EFixtureJobImpl());
        // The job is scheduled in setUp, so the spy is installed before the job can fire, however long the setup takes.
        Object jobScheduler = ReflectionUtils.getFieldValue(getJobBootstrap(), "jobScheduler");
        setUpFacade = spy((SetUpFacade) ReflectionUtils.getFieldValue(jobScheduler, "setUpFacade"));
        ReflectionUtils.setFieldValue(jobScheduler, "setUpFacade", setUpFacade);
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron(OneShotCron.NEVER_FIRING).shutdownAfterLastFire(true).overwrite(true).build();
    }
    
    @Test
    void assertJobIsShutdownAfterLastFire() throws InterruptedException {
        setOneShotFireTime(5);
        assertFalse(JobRegistry.getInstance().isShutdown(getJobName()));
        assertTrue(hasLiveThreadOfJob());
        String instanceId = JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(getJobName()));
        assertTrue(((E2EFixtureJobImpl) getElasticJob()).isCompleted(), "The job should be shut down after, not instead of, its last fire");
        assertFalse(getRegistryCenter().isExisted("/" + getJobName() + "/instances/" + instanceId));
        assertTrue(getRegistryCenter().isExisted("/" + getJobName() + "/config"));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !hasLiveThreadOfJob());
    }
    
    @Test
    void assertJobIsShutdownWhenLastFireIsMissed() throws InterruptedException {
        ((ScheduleJobBootstrap) getJobBootstrap()).pause();
        setOneShotFireTime(5);
        long lastFireTimePassed = System.currentTimeMillis() + 7000L;
        Awaitility.await().atMost(15L, TimeUnit.SECONDS).until(() -> System.currentTimeMillis() > lastFireTimePassed);
        assertFalse(JobRegistry.getInstance().isShutdown(getJobName()));
        assertFalse(((E2EFixtureJobImpl) getElasticJob()).isCompleted(), "A paused job should not fire");
        ((ScheduleJobBootstrap) getJobBootstrap()).resume();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(getJobName()));
    }
    
    @Test
    void assertShutdownAgainAfterShutdownAfterLastFire() throws InterruptedException {
        setOneShotFireTime(5);
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(getJobName()));
        assertDoesNotThrow(() -> getJobBootstrap().shutdown());
        assertDoesNotThrow(() -> getJobBootstrap().shutdown());
        assertTrue(JobRegistry.getInstance().isShutdown(getJobName()));
    }
    
    @Test
    void assertReleaseResourcesOnceWhenShutDownAfterLastFire() throws InterruptedException {
        setOneShotFireTime(5);
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(getJobName()));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !hasLiveThreadOfJob());
        // The scheduler is the current one of the job, so it releases the listeners of the job.
        verify(setUpFacade).tearDown(true);
    }
    
    private boolean hasLiveThreadOfJob() {
        return Thread.getAllStackTraces().keySet().stream().anyMatch(each -> each.isAlive() && each.getName().contains(getJobName()));
    }
}
