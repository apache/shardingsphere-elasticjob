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

package org.apache.shardingsphere.elasticjob.spring.boot.job;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ElasticJobConfigurationPropertiesDependsOnTest {
    
    @Test
    void assertDependsOnAndDependencyModePropagateToJobConfiguration() {
        ElasticJobConfigurationProperties properties = new ElasticJobConfigurationProperties();
        properties.setShardingTotalCount(3);
        properties.setDependsOn(Collections.singletonList("upstream_job"));
        properties.setDependencyMode(JobDependencyMode.ITEM);
        JobConfiguration actual = properties.toJobConfiguration("test_job");
        assertThat(new ArrayList<>(actual.getDependsOn()), is(Collections.singletonList("upstream_job")));
        assertThat(actual.getDependencyMode(), is(JobDependencyMode.ITEM));
    }
    
    @Test
    void assertDependencyModeDefaultsToJobWhenNotSet() {
        ElasticJobConfigurationProperties properties = new ElasticJobConfigurationProperties();
        properties.setShardingTotalCount(3);
        JobConfiguration actual = properties.toJobConfiguration("test_job");
        assertTrue(actual.getDependsOn().isEmpty());
        assertThat(actual.getDependencyMode(), is(JobDependencyMode.JOB));
    }
    
    @Test
    void assertBindDependsOnAndDependencyModeFromProperties() {
        Map<String, String> source = new HashMap<>(4, 1F);
        source.put("elasticjob.jobs.testJob.sharding-total-count", "3");
        source.put("elasticjob.jobs.testJob.depends-on", "upstream_a,upstream_b");
        source.put("elasticjob.jobs.testJob.dependency-mode", "ITEM");
        ElasticJobProperties actual = new Binder(new MapConfigurationPropertySource(source)).bind("elasticjob", ElasticJobProperties.class).get();
        JobConfiguration jobConfig = actual.getJobs().get("testJob").toJobConfiguration("test_job");
        assertThat(new ArrayList<>(jobConfig.getDependsOn()), is(Arrays.asList("upstream_a", "upstream_b")));
        assertThat(jobConfig.getDependencyMode(), is(JobDependencyMode.ITEM));
    }
}
