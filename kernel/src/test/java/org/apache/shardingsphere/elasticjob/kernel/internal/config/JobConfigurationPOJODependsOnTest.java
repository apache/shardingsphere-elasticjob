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
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class JobConfigurationPOJODependsOnTest {
    
    @Test
    void assertDependsOnSurvivesRoundTrip() {
        JobConfiguration original = JobConfiguration.newBuilder("test_job", 2).dependsOn("upstream_a", "upstream_b").dependencyMode(JobDependencyMode.ITEM).build();
        JobConfiguration actual = JobConfigurationPOJO.fromJobConfiguration(original).toJobConfiguration();
        assertThat(new ArrayList<>(actual.getDependsOn()), is(Arrays.asList("upstream_a", "upstream_b")));
        assertThat(actual.getDependencyMode(), is(JobDependencyMode.ITEM));
    }
    
    @Test
    void assertDependsOnSurvivesYamlRoundTrip() {
        JobConfiguration original = JobConfiguration.newBuilder("test_job", 2).dependsOn("upstream_a").dependencyMode(JobDependencyMode.ITEM).build();
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(original));
        assertThat(yaml, containsString("dependencyMode: ITEM"));
        JobConfiguration actual = YamlEngine.unmarshal(yaml, JobConfigurationPOJO.class).toJobConfiguration();
        assertThat(new ArrayList<>(actual.getDependsOn()), is(Arrays.asList("upstream_a")));
        assertThat(actual.getDependencyMode(), is(JobDependencyMode.ITEM));
    }
    
    @Test
    void assertDependsOnIsNullWhenNotSet() {
        JobConfigurationPOJO actual = JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build());
        assertNull(actual.getDependsOn());
        assertNull(actual.getDependencyMode());
    }
    
    @Test
    void assertMarshalOmitsDependsOnWhenNotSet() {
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build()));
        assertThat(yaml, not(containsString("dependsOn")));
        assertThat(yaml, not(containsString("dependencyMode")));
    }
    
    @Test
    void assertUnmarshalWithoutDependsOnIsNotDependent() {
        JobConfiguration actual = YamlEngine.unmarshal("jobName: test_job\nshardingTotalCount: 1\n", JobConfigurationPOJO.class).toJobConfiguration();
        assertFalse(actual.isDependent());
        assertThat(actual.getDependencyMode(), is(JobDependencyMode.JOB));
    }
}
