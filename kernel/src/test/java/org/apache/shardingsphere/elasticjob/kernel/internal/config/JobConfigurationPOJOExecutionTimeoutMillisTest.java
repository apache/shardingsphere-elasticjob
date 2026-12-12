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

class JobConfigurationPOJOExecutionTimeoutMillisTest {
    
    @Test
    void assertExecutionTimeoutMillisSurvivesRoundTrip() {
        JobConfiguration original = JobConfiguration.newBuilder("test_job", 1).executionTimeoutMillis(5000L).build();
        JobConfigurationPOJO pojo = JobConfigurationPOJO.fromJobConfiguration(original);
        assertThat(pojo.getExecutionTimeoutMillis(), is(5000L));
        assertThat(pojo.toJobConfiguration().getExecutionTimeoutMillis(), is(5000L));
    }
    
    @Test
    void assertExecutionTimeoutMillisSurvivesYamlRoundTrip() {
        JobConfiguration original = JobConfiguration.newBuilder("test_job", 1).executionTimeoutMillis(5000L).build();
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(original));
        assertThat(yaml, containsString("executionTimeoutMillis: 5000\n"));
        assertThat(YamlEngine.unmarshal(yaml, JobConfigurationPOJO.class).toJobConfiguration().getExecutionTimeoutMillis(), is(5000L));
    }
    
    @Test
    void assertExecutionTimeoutMillisIsNullWhenNotSet() {
        JobConfigurationPOJO pojo = JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 1).build());
        assertNull(pojo.getExecutionTimeoutMillis());
    }
    
    @Test
    void assertMarshalOmitsExecutionTimeoutMillisWhenNotSet() {
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 1).build()));
        assertThat(yaml, not(containsString("executionTimeoutMillis")));
    }
    
    @Test
    void assertUnmarshalWithoutExecutionTimeoutMillis() {
        JobConfigurationPOJO actual = YamlEngine.unmarshal("jobName: test_job\nshardingTotalCount: 1\n", JobConfigurationPOJO.class);
        assertNull(actual.getExecutionTimeoutMillis());
        assertThat(actual.toJobConfiguration().getExecutionTimeoutMillis(), is(0L));
    }
}
