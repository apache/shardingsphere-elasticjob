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

import java.util.ArrayList;
import java.util.Arrays;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobConfigurationDependsOnTest {
    
    @Test
    void assertNotDependentByDefault() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build();
        assertFalse(actual.isDependent());
        assertTrue(actual.getDependsOn().isEmpty());
        assertThat(actual.getDependencyMode(), is(JobDependencyMode.JOB));
    }
    
    @Test
    void assertKeepUpstreamJobNamesInOrderWithoutDuplicates() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 1).dependsOn("upstream_b", "upstream_a").dependsOn("upstream_b").build();
        assertTrue(actual.isDependent());
        assertThat(new ArrayList<>(actual.getDependsOn()), is(Arrays.asList("upstream_b", "upstream_a")));
    }
    
    @Test
    void assertDependentJobHasNoSchedule() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 1).dependsOn("upstream_job").build();
        assertFalse(actual.isSchedule());
    }
    
    @Test
    void assertSetDependencyMode() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 2).dependsOn("upstream_job").dependencyMode(JobDependencyMode.ITEM).build();
        assertThat(actual.getDependencyMode(), is(JobDependencyMode.ITEM));
    }
    
    @Test
    void assertDependencyModeIsJobWhenNull() {
        JobConfiguration actual = JobConfiguration.newBuilder("test_job", 1).dependsOn("upstream_job").dependencyMode(null).build();
        assertThat(actual.getDependencyMode(), is(JobDependencyMode.JOB));
    }
    
    @Test
    void assertRejectDependsOnItself() {
        assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("test_job", 1).dependsOn("test_job").build());
    }
    
    @Test
    void assertRejectCronOfDependentJob() {
        assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").dependsOn("upstream_job").build());
    }
    
    @Test
    void assertRejectFixedRateOfDependentJob() {
        assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("test_job", 1).fixedRateMillis(1000L).dependsOn("upstream_job").build());
    }
    
    @Test
    void assertRejectEmptyUpstreamJobName() {
        assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("test_job", 1).dependsOn("").build());
    }
}
