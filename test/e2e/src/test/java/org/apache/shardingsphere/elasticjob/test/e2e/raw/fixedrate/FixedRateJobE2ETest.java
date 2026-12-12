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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.fixedrate;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureJob;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.quartz.CronTrigger;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerKey;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class FixedRateJobE2ETest extends BaseE2ETest {
    
    private static final long FIXED_RATE_MILLIS = 200L;
    
    FixedRateJobE2ETest() {
        super(TestType.SCHEDULE, new CountingJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).fixedRateMillis(FIXED_RATE_MILLIS).monitorExecution(false).misfire(false).overwrite(true).build();
    }
    
    @Test
    void assertJobIsExecutedRepeatedlyAtFixedRate() throws SchedulerException {
        CountingJob job = (CountingJob) getElasticJob();
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).untilAsserted(() -> assertThat(job.getExecutionCount(), greaterThanOrEqualTo(10)));
        SimpleTrigger actual = (SimpleTrigger) getTrigger();
        assertThat(actual.getRepeatInterval(), is(FIXED_RATE_MILLIS));
        assertNotNull(actual.getPreviousFireTime());
        assertThat(actual.getPreviousFireTime().getTime() % FIXED_RATE_MILLIS, is(0L));
        assertThat(actual.getNextFireTime().getTime() % FIXED_RATE_MILLIS, is(0L));
    }
    
    @Test
    void assertTriggerIsReplacedWhenConfigurationChanges() {
        updateConfiguration(JobConfiguration.newBuilder(getJobName(), 1).fixedRateMillis(100L).monitorExecution(false).misfire(false).build());
        awaitFixedRateTrigger(100L);
        updateConfiguration(JobConfiguration.newBuilder(getJobName(), 1).cron("0/1 * * * * ?").monitorExecution(false).misfire(false).build());
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).untilAsserted(() -> {
            Trigger actual = getTrigger();
            assertThat(actual, instanceOf(CronTrigger.class));
            assertThat(((CronTrigger) actual).getCronExpression(), is("0/1 * * * * ?"));
        });
        updateConfiguration(JobConfiguration.newBuilder(getJobName(), 1).fixedRateMillis(FIXED_RATE_MILLIS).monitorExecution(false).misfire(false).build());
        awaitFixedRateTrigger(FIXED_RATE_MILLIS);
    }
    
    private void awaitFixedRateTrigger(final long fixedRateMillis) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).untilAsserted(() -> {
            Trigger actual = getTrigger();
            assertThat(actual, instanceOf(SimpleTrigger.class));
            assertThat(((SimpleTrigger) actual).getRepeatInterval(), is(fixedRateMillis));
        });
    }
    
    private void updateConfiguration(final JobConfiguration jobConfig) {
        getRegistryCenter().update("/" + getJobName() + "/config", YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
    }
    
    private Trigger getTrigger() throws SchedulerException {
        Scheduler scheduler = (Scheduler) ReflectionUtils.getFieldValue(JobRegistry.getInstance().getJobScheduleController(getJobName()), "scheduler");
        return scheduler.getTrigger(TriggerKey.triggerKey(getJobName()));
    }
    
    private static final class CountingJob implements E2EFixtureJob {
        
        private final AtomicInteger executionCount = new AtomicInteger();
        
        @Override
        public void foo(final ShardingContext shardingContext) {
            executionCount.incrementAndGet();
        }
        
        int getExecutionCount() {
            return executionCount.get();
        }
    }
}
