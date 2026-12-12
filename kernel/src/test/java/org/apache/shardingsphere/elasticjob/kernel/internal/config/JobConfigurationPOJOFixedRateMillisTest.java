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

package org.apache.shardingsphere.elasticjob.kernel.internal.config;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobConfigurationPOJOFixedRateMillisTest {
    
    private static final String YAML_WITH_FIXED_RATE = "disabled: false\n"
            + "failover: false\n"
            + "fixedRateMillis: 500\n"
            + "jobName: test_job\n"
            + "maxTimeDiffSeconds: -1\n"
            + "maxWaitMillis: 60000\n"
            + "misfire: false\n"
            + "monitorExecution: false\n"
            + "overwrite: false\n"
            + "reconcileIntervalMinutes: 0\n"
            + "shardingTotalCount: 3\n"
            + "staticSharding: false\n";
    
    @Test
    void assertFixedRateMillisSurvivesRoundTrip() {
        JobConfiguration original = JobConfiguration.newBuilder("test_job", 1).fixedRateMillis(90_000L).build();
        JobConfigurationPOJO pojo = JobConfigurationPOJO.fromJobConfiguration(original);
        assertThat(pojo.getFixedRateMillis(), is(90_000L));
        JobConfiguration roundTripped = pojo.toJobConfiguration();
        assertThat(roundTripped.getFixedRateMillis(), is(90_000L));
        assertTrue(roundTripped.isSchedule());
    }
    
    @Test
    void assertFixedRateMillisSurvivesRoundTripThroughYaml() {
        JobConfiguration original = JobConfiguration.newBuilder("test_job", 1).fixedRateMillis(500L).build();
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(original));
        JobConfiguration actual = YamlEngine.unmarshal(yaml, JobConfigurationPOJO.class).toJobConfiguration();
        assertThat(actual.getFixedRateMillis(), is(500L));
        assertNull(actual.getCron());
    }
    
    @Test
    void assertFromJobConfigurationWithoutFixedRateMillis() {
        JobConfigurationPOJO actual = JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        assertNull(actual.getFixedRateMillis());
    }
    
    @Test
    void assertToJobConfigurationWithoutFixedRateMillis() {
        JobConfigurationPOJO pojo = new JobConfigurationPOJO();
        pojo.setJobName("test_job");
        pojo.setShardingTotalCount(1);
        pojo.setCron("0/1 * * * * ?");
        JobConfiguration actual = pojo.toJobConfiguration();
        assertThat(actual.getFixedRateMillis(), is(0L));
        assertThat(actual.getCron(), is("0/1 * * * * ?"));
    }
    
    @Test
    void assertMarshalWithFixedRateMillis() {
        JobConfigurationPOJO actual = new JobConfigurationPOJO();
        actual.setJobName("test_job");
        actual.setFixedRateMillis(500L);
        actual.setShardingTotalCount(3);
        actual.setMaxTimeDiffSeconds(-1);
        assertThat(YamlEngine.marshal(actual), is(YAML_WITH_FIXED_RATE));
    }
    
    @Test
    void assertMarshalWithoutFixedRateMillisOmitsTheField() {
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build()));
        assertThat(yaml, not(containsString("fixedRateMillis")));
    }
    
    @Test
    void assertMarshalWithZeroFixedRateMillisOmitsTheField() {
        JobConfigurationPOJO actual = new JobConfigurationPOJO();
        actual.setJobName("test_job");
        actual.setFixedRateMillis(0L);
        actual.setShardingTotalCount(3);
        assertNull(actual.getFixedRateMillis());
        assertThat(YamlEngine.marshal(actual), not(containsString("fixedRateMillis")));
    }
    
    @Test
    void assertUnmarshalWithFixedRateMillis() {
        JobConfigurationPOJO actual = YamlEngine.unmarshal(YAML_WITH_FIXED_RATE, JobConfigurationPOJO.class);
        assertThat(actual.getFixedRateMillis(), is(500L));
        assertNull(actual.getCron());
    }
    
    @Test
    void assertUnmarshalWithoutFixedRateMillis() {
        JobConfigurationPOJO actual = YamlEngine.unmarshal("jobName: test_job\ncron: 0/1 * * * * ?\nshardingTotalCount: 3\n", JobConfigurationPOJO.class);
        assertNull(actual.getFixedRateMillis());
        assertThat(actual.toJobConfiguration().getFixedRateMillis(), is(0L));
        assertThat(actual.toJobConfiguration().getCron(), is("0/1 * * * * ?"));
    }
    
    @Test
    void assertToJobConfigurationWithCronAndFixedRateMillis() {
        JobConfigurationPOJO pojo = new JobConfigurationPOJO();
        pojo.setJobName("test_job");
        pojo.setShardingTotalCount(1);
        pojo.setCron("0/1 * * * * ?");
        pojo.setFixedRateMillis(500L);
        assertThrows(IllegalArgumentException.class, pojo::toJobConfiguration);
    }
}
