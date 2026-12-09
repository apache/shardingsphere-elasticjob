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
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ElasticJobConfigurationPropertiesFixedRateMillisTest {
    
    @Test
    void assertFixedRateMillisPropagatesToJobConfiguration() {
        ElasticJobConfigurationProperties properties = new ElasticJobConfigurationProperties();
        properties.setShardingTotalCount(3);
        properties.setFixedRateMillis(90_000L);
        JobConfiguration actual = properties.toJobConfiguration("test_job");
        assertEquals(90_000L, actual.getFixedRateMillis(), "fixedRateMillis set via Spring Boot properties should propagate to the built JobConfiguration");
        assertNull(actual.getCron());
        assertTrue(actual.isSchedule());
    }
    
    @Test
    void assertFixedRateMillisDefaultsWhenNotSet() {
        ElasticJobConfigurationProperties properties = new ElasticJobConfigurationProperties();
        properties.setShardingTotalCount(3);
        JobConfiguration actual = properties.toJobConfiguration("test_job");
        assertEquals(0L, actual.getFixedRateMillis(), "fixedRateMillis should default to 0, which means not set");
        assertFalse(actual.isSchedule());
    }
    
    @Test
    void assertFixedRateMillisAndCronAreMutuallyExclusive() {
        ElasticJobConfigurationProperties properties = new ElasticJobConfigurationProperties();
        properties.setShardingTotalCount(3);
        properties.setCron("0/5 * * * * ?");
        properties.setFixedRateMillis(500L);
        assertThrows(IllegalArgumentException.class, () -> properties.toJobConfiguration("test_job"));
    }
    
    @Test
    void assertFixedRateMillisCanNotBeNegative() {
        ElasticJobConfigurationProperties properties = new ElasticJobConfigurationProperties();
        properties.setShardingTotalCount(3);
        properties.setFixedRateMillis(-1L);
        assertThrows(IllegalArgumentException.class, () -> properties.toJobConfiguration("test_job"));
    }
    
    @Test
    void assertBindFixedRateMillisFromKebabCaseProperty() {
        Map<String, Object> source = new HashMap<>();
        source.put("elasticjob.jobs.fixedRateJob.elastic-job-type", "PRINT");
        source.put("elasticjob.jobs.fixedRateJob.sharding-total-count", "1");
        source.put("elasticjob.jobs.fixedRateJob.fixed-rate-millis", "70000");
        ElasticJobProperties actual = new Binder(new MapConfigurationPropertySource(source)).bind("elasticjob", ElasticJobProperties.class).get();
        assertEquals(70_000L, actual.getJobs().get("fixedRateJob").getFixedRateMillis());
    }
    
    @Test
    void assertBindFixedRateMillisFromCamelCaseProperty() {
        Map<String, Object> source = new HashMap<>();
        source.put("elasticjob.jobs.fixedRateJob.elasticJobType", "PRINT");
        source.put("elasticjob.jobs.fixedRateJob.shardingTotalCount", "1");
        source.put("elasticjob.jobs.fixedRateJob.fixedRateMillis", "500");
        ElasticJobProperties actual = new Binder(new MapConfigurationPropertySource(source)).bind("elasticjob", ElasticJobProperties.class).get();
        assertEquals(500L, actual.getJobs().get("fixedRateJob").getFixedRateMillis());
    }
}
