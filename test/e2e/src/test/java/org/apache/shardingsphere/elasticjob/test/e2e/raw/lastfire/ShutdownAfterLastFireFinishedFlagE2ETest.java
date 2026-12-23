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
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureJobImpl;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ShutdownAfterLastFireFinishedFlagE2ETest extends BaseLastFireE2ETest {
    
    ShutdownAfterLastFireFinishedFlagE2ETest() {
        super(new E2EFixtureJobImpl());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron(OneShotCron.NEVER_FIRING).shutdownAfterLastFire(true).overwrite(true).build();
    }
    
    @Test
    void assertLeaveFinishedFlagAfterExecutingLastFire() throws InterruptedException {
        String instanceId = JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
        setOneShotFireTime(5);
        String cron = getOneShotCron();
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(getJobName()));
        assertThat(getRegistryCenter().getDirectly(getFinishedFlagPath(instanceId)), is(cron));
    }
    
    @Test
    void assertNoFinishedFlagWhenLastFireIsMissed() throws InterruptedException {
        final String instanceId = JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
        ((ScheduleJobBootstrap) getJobBootstrap()).pause();
        setOneShotFireTime(5);
        long lastFireTimePassed = System.currentTimeMillis() + 7000L;
        Awaitility.await().atMost(15L, TimeUnit.SECONDS).until(() -> System.currentTimeMillis() > lastFireTimePassed);
        ((ScheduleJobBootstrap) getJobBootstrap()).resume();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(getJobName()));
        assertFalse(getRegistryCenter().isExisted(getFinishedFlagPath(instanceId)));
    }
    
    @Test
    void assertNoFinishedFlagWhenShutDownBeforeLastFire() {
        String instanceId = JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
        getJobBootstrap().shutdown();
        assertFalse(getRegistryCenter().isExisted(getFinishedFlagPath(instanceId)));
    }
    
    private String getFinishedFlagPath(final String instanceId) {
        return "/" + getJobName() + "/leader/sharding/finished/" + instanceId;
    }
}
