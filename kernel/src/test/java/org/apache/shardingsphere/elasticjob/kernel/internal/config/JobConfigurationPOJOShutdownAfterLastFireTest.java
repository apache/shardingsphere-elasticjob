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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobConfigurationPOJOShutdownAfterLastFireTest {
    
    private static final String YAML_WITHOUT_SHUTDOWN_AFTER_LAST_FIRE = "cron: 0 0 6-23 24 10 ? 2099\n"
            + "disabled: false\n"
            + "failover: false\n"
            + "jobName: test_job\n"
            + "maxTimeDiffSeconds: -1\n"
            + "maxWaitMillis: 60000\n"
            + "misfire: false\n"
            + "monitorExecution: false\n"
            + "overwrite: false\n"
            + "reconcileIntervalMinutes: 0\n"
            + "shardingTotalCount: 3\n"
            + "staticSharding: false\n";
    
    private static final String YAML_WITH_SHUTDOWN_AFTER_LAST_FIRE = "cron: 0 0 6-23 24 10 ? 2099\n"
            + "disabled: false\n"
            + "failover: false\n"
            + "jobName: test_job\n"
            + "maxTimeDiffSeconds: -1\n"
            + "maxWaitMillis: 60000\n"
            + "misfire: false\n"
            + "monitorExecution: false\n"
            + "overwrite: false\n"
            + "reconcileIntervalMinutes: 0\n"
            + "shardingTotalCount: 3\n"
            + "shutdownAfterLastFire: true\n"
            + "staticSharding: false\n";
    
    @Test
    void assertShutdownAfterLastFireSurvivesRoundTrip() {
        JobConfiguration original = JobConfiguration.newBuilder("test_job", 3).cron("0 0 6-23 24 10 ? 2099").shutdownAfterLastFire(true).build();
        JobConfigurationPOJO pojo = JobConfigurationPOJO.fromJobConfiguration(original);
        assertTrue(pojo.getShutdownAfterLastFire());
        assertTrue(pojo.toJobConfiguration().isShutdownAfterLastFire());
    }
    
    @Test
    void assertShutdownAfterLastFireIsNullInPOJOWhenDisabled() {
        JobConfiguration original = JobConfiguration.newBuilder("test_job", 3).cron("0 0 6-23 24 10 ? 2099").build();
        JobConfigurationPOJO pojo = JobConfigurationPOJO.fromJobConfiguration(original);
        assertNull(pojo.getShutdownAfterLastFire());
        assertFalse(pojo.toJobConfiguration().isShutdownAfterLastFire());
    }
    
    @Test
    void assertMarshalLeavesOutShutdownAfterLastFireOfDisabledConfiguration() {
        JobConfiguration original = JobConfiguration.newBuilder("test_job", 3).cron("0 0 6-23 24 10 ? 2099").build();
        assertThat(YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(original)), not(containsString("shutdownAfterLastFire")));
    }
    
    @Test
    void assertMarshalLeavesOutUnsetShutdownAfterLastFire() {
        assertThat(YamlEngine.marshal(createPOJO()), is(YAML_WITHOUT_SHUTDOWN_AFTER_LAST_FIRE));
    }
    
    @Test
    void assertMarshalWithShutdownAfterLastFire() {
        JobConfigurationPOJO actual = createPOJO();
        actual.setShutdownAfterLastFire(true);
        assertThat(YamlEngine.marshal(actual), is(YAML_WITH_SHUTDOWN_AFTER_LAST_FIRE));
    }
    
    @Test
    void assertUnmarshalYamlWithoutShutdownAfterLastFire() {
        JobConfigurationPOJO actual = YamlEngine.unmarshal(YAML_WITHOUT_SHUTDOWN_AFTER_LAST_FIRE, JobConfigurationPOJO.class);
        assertNull(actual.getShutdownAfterLastFire());
        assertFalse(actual.toJobConfiguration().isShutdownAfterLastFire());
    }
    
    @Test
    void assertUnmarshalYamlWithShutdownAfterLastFire() {
        JobConfigurationPOJO actual = YamlEngine.unmarshal(YAML_WITH_SHUTDOWN_AFTER_LAST_FIRE, JobConfigurationPOJO.class);
        assertTrue(actual.getShutdownAfterLastFire());
        assertTrue(actual.toJobConfiguration().isShutdownAfterLastFire());
    }
    
    @Test
    void assertExplicitlyDisabledShutdownAfterLastFireIsNotMarshalled() {
        JobConfigurationPOJO actual = createPOJO();
        actual.setShutdownAfterLastFire(false);
        assertNull(actual.getShutdownAfterLastFire());
        assertThat(YamlEngine.marshal(actual), is(YAML_WITHOUT_SHUTDOWN_AFTER_LAST_FIRE));
    }
    
    @Test
    void assertDisabledShutdownAfterLastFireOfYamlIsNotMarshalledAgain() {
        JobConfigurationPOJO actual = YamlEngine.unmarshal(YAML_WITHOUT_SHUTDOWN_AFTER_LAST_FIRE + "shutdownAfterLastFire: false\n", JobConfigurationPOJO.class);
        assertFalse(actual.toJobConfiguration().isShutdownAfterLastFire());
        assertThat(YamlEngine.marshal(actual), is(YAML_WITHOUT_SHUTDOWN_AFTER_LAST_FIRE));
    }
    
    private JobConfigurationPOJO createPOJO() {
        JobConfigurationPOJO result = new JobConfigurationPOJO();
        result.setJobName("test_job");
        result.setCron("0 0 6-23 24 10 ? 2099");
        result.setShardingTotalCount(3);
        result.setMaxTimeDiffSeconds(-1);
        return result;
    }
}
