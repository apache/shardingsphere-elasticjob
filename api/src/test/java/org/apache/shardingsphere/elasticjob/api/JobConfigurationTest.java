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

package org.apache.shardingsphere.elasticjob.api;

import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobConfigurationTest {
    
    @Test
    void assertBuildAllProperties() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?")
                .timeZone("GMT+8")
                .shardingItemParameters("0=a,1=b,2=c").jobParameter("param")
                .monitorExecution(false).failover(true).misfire(false)
                .maxTimeDiffSeconds(1000).reconcileIntervalMinutes(60)
                .jobShardingStrategyType("AVG_ALLOCATION").jobExecutorThreadPoolSizeProviderType("SINGLE_THREAD").jobErrorHandlerType("IGNORE")
                .description("desc").setProperty("key", "value")
                .disabled(true).overwrite(true).build();
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getCron(), is("0/1 * * * * ?"));
        assertThat(actual.getTimeZone(), is("GMT+8"));
        assertThat(actual.getShardingTotalCount(), is(3));
        assertThat(actual.getShardingItemParameters(), is("0=a,1=b,2=c"));
        assertThat(actual.getJobParameter(), is("param"));
        assertFalse(actual.isMonitorExecution());
        assertTrue(actual.isFailover());
        assertFalse(actual.isMisfire());
        assertThat(actual.getMaxTimeDiffSeconds(), is(1000));
        assertThat(actual.getReconcileIntervalMinutes(), is(60));
        assertThat(actual.getJobShardingStrategyType(), is("AVG_ALLOCATION"));
        assertThat(actual.getJobExecutorThreadPoolSizeProviderType(), is("SINGLE_THREAD"));
        assertThat(actual.getJobErrorHandlerType(), is("IGNORE"));
        assertThat(actual.getDescription(), is("desc"));
        assertThat(actual.getProps().getProperty("key"), is("value"));
        assertTrue(actual.isDisabled());
        assertTrue(actual.isOverwrite());
    }
    
    @Test
    public void assertBuildRequiredProperties() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").timeZone("GMT+8").build();
        assertThat(actual.getJobName(), is("test_job"));
        assertThat(actual.getCron(), is("0/1 * * * * ?"));
        assertThat(actual.getTimeZone(), is("GMT+8"));
        assertThat(actual.getShardingTotalCount(), is(3));
        assertThat(actual.getShardingItemParameters(), is(""));
        assertThat(actual.getJobParameter(), is(""));
        assertTrue(actual.isMonitorExecution());
        assertFalse(actual.isFailover());
        assertTrue(actual.isMisfire());
        assertThat(actual.getMaxTimeDiffSeconds(), is(-1));
        assertThat(actual.getReconcileIntervalMinutes(), is(10));
        assertNull(actual.getJobShardingStrategyType());
        assertNull(actual.getJobExecutorThreadPoolSizeProviderType());
        assertNull(actual.getJobErrorHandlerType());
        assertThat(actual.getDescription(), is(""));
        assertTrue(actual.getProps().isEmpty());
        assertFalse(actual.isDisabled());
        assertFalse(actual.isOverwrite());
    }
    
    @Test
    void assertBuildWithFixedRate() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 3).fixedRateMillis(500L).timeZone("GMT+8").build();
        assertThat(actual.getFixedRateMillis(), is(500L));
        assertNull(actual.getCron());
        assertThat(actual.getTimeZone(), is("GMT+8"));
        assertTrue(actual.isSchedule());
    }
    
    @Test
    void assertBuildWithoutFixedRate() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build();
        assertThat(actual.getFixedRateMillis(), is(0L));
        assertTrue(actual.isSchedule());
    }
    
    @Test
    void assertBuildWithEmptyCronAndFixedRate() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 3).cron("").fixedRateMillis(500L).build();
        assertThat(actual.getFixedRateMillis(), is(500L));
        assertTrue(actual.isSchedule());
    }
    
    @Test
    void assertBuildWithCronAndZeroFixedRate() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").fixedRateMillis(0L).build();
        assertThat(actual.getCron(), is("0/1 * * * * ?"));
        assertThat(actual.getFixedRateMillis(), is(0L));
        assertTrue(actual.isSchedule());
    }
    
    @Test
    void assertBuildWithCronAndFixedRate() {
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class,
                () -> JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").fixedRateMillis(500L).build());
        assertThat(actual.getMessage(), is("cron and fixedRateMillis are mutually exclusive, but cron was '0/1 * * * * ?' and fixedRateMillis was 500."));
    }
    
    @Test
    void assertBuildWithNegativeFixedRate() {
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("test_job", 3).fixedRateMillis(-1L).build());
        assertThat(actual.getMessage(), is("fixedRateMillis should not be negative, but was -1."));
    }
    
    @Test
    void assertBuildWithNegativeFixedRateAndCron() {
        assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").fixedRateMillis(-1L).build());
    }
    
    @Test
    void assertIsScheduleForOneOffJob() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 3).build();
        assertThat(actual.getFixedRateMillis(), is(0L));
        assertFalse(actual.isSchedule());
    }
    
    @Test
    void assertIsScheduleForEmptyCron() {
        assertFalse(JobConfiguration.newBuilder("test_job", 3).cron("").build().isSchedule());
    }
    
    @Test
    void assertBuildWithTaskIdDelimiterInJobName() {
        assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("test@-@job", 3).build());
        assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("test_job@-", 3).build());
        assertThat(JobConfiguration.newBuilder("@-test@job", 3).build().getJobName(), is("@-test@job"));
    }
    
    @Test
    void assertBuildWithEmptyJobName() {
        assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("", 3).cron("0/1 * * * * ?").build());
    }
    
    @Test
    void assertBuildWithInvalidShardingTotalCount() {
        assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("test_job", -1).cron("0/1 * * * * ?").build());
    }
}
