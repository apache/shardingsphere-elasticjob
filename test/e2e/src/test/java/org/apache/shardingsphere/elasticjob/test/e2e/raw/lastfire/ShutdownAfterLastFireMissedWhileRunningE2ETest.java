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
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShutdownAfterLastFireMissedWhileRunningE2ETest extends BaseE2ETest {
    
    ShutdownAfterLastFireMissedWhileRunningE2ETest() {
        super(TestType.SCHEDULE, new BlockingFirstExecutionJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron(createFiringTwice()).shutdownAfterLastFire(true).overwrite(true).build();
    }
    
    @Test
    void assertDoNotInterruptRunningExecutionWhenLastFireIsMissed() throws InterruptedException {
        BlockingFirstExecutionJob job = (BlockingFirstExecutionJob) getElasticJob();
        assertTrue(job.awaitFirstExecutionStarted());
        final String instanceId = JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
        // The second fire time is the fire which is missed, so the pause has to begin before it and last past it.
        long secondFireTimeMillis = OneShotCron.getFireTimeMillis(getJobConfiguration().getCron());
        long pauseStartMillis = System.currentTimeMillis();
        assertTrue(pauseStartMillis < secondFireTimeMillis,
                () -> String.format("The first execution started too late: the job is paused at %d, after the second fire time %d, so the second fire is not missed.",
                        pauseStartMillis, secondFireTimeMillis));
        ((ScheduleJobBootstrap) getJobBootstrap()).pause();
        long lastFireTimePassed = secondFireTimeMillis + 2000L;
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> System.currentTimeMillis() > lastFireTimePassed);
        ((ScheduleJobBootstrap) getJobBootstrap()).resume();
        Awaitility.await().during(2L, TimeUnit.SECONDS).atMost(5L, TimeUnit.SECONDS).until(() -> !job.isInterrupted() && !JobRegistry.getInstance().isShutdown(getJobName()));
        job.releaseFirstExecution();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(getJobName()));
        assertFalse(job.isInterrupted());
        assertThat("The missed fire time should be executed after the running execution", job.getExecutedItems().size(), is(2));
        assertFalse(getRegistryCenter().isExisted("/" + getJobName() + "/leader/sharding/finished/" + instanceId), "The last fire is missed");
    }
    
    private static String createFiringTwice() {
        // Both fire times have to be within the same minute.
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> LocalDateTime.now().getSecond() < 50);
        LocalDateTime now = LocalDateTime.now();
        return String.format("%d,%d %d %d %d %d ? %d",
                now.getSecond() + 5, now.getSecond() + 7, now.getMinute(), now.getHour(), now.getDayOfMonth(), now.getMonthValue(), now.getYear());
    }
}
