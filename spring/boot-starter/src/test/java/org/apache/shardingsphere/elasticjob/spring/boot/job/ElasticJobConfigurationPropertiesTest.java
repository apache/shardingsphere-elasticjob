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

import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

class ElasticJobConfigurationPropertiesTest {
    
    @Test
    void assertBindTimeZoneWithRegionId() {
        Map<String, Object> source = new HashMap<>();
        source.put("elasticjob.jobs.regionJob.sharding-total-count", "1");
        source.put("elasticjob.jobs.regionJob.cron", "0 0 2 * * ?");
        source.put("elasticjob.jobs.regionJob.time-zone", "America/New_York");
        ElasticJobProperties actual = new Binder(new MapConfigurationPropertySource(source)).bind("elasticjob", ElasticJobProperties.class).get();
        assertThat(actual.getJobs().get("regionJob").toJobConfiguration("regionJob").getTimeZone(), is("America/New_York"));
    }
    
    @Test
    void assertToJobConfiguration() {
        ElasticJobConfigurationProperties properties = new ElasticJobConfigurationProperties();
        properties.setElasticJobClass(ElasticJob.class);
        properties.setElasticJobType("jobType");
        properties.setCron("cron");
        properties.setTimeZone("timeZone");
        properties.setJobBootstrapBeanName("beanName");
        properties.setShardingTotalCount(3);
        properties.setShardingItemParameters("a=1,b=2");
        properties.setJobParameter("testParam");
        properties.setMonitorExecution(true);
        properties.setFailover(true);
        properties.setMisfire(true);
        properties.setMaxTimeDiffSeconds(1);
        properties.setReconcileIntervalMinutes(2);
        properties.setJobShardingStrategyType("strategyType");
        properties.setJobExecutorThreadPoolSizeProviderType("executorType");
        properties.setJobErrorHandlerType("errorHandlerType");
        properties.setJobListenerTypes(Collections.singleton("listenerType"));
        properties.setDescription("test desc");
        properties.setDisabled(true);
        properties.setOverwrite(true);
        properties.setLabel("test-label");
        properties.setStaticSharding(true);
        properties.getProps().setProperty("test", "test");
        JobConfiguration actual = properties.toJobConfiguration("testJob");
        assertThat(actual.getJobName(), is("testJob"));
        assertThat(actual.getShardingTotalCount(), is(properties.getShardingTotalCount()));
        assertThat(actual.getCron(), is(properties.getCron()));
        assertThat(actual.getTimeZone(), is(properties.getTimeZone()));
        assertThat(actual.getShardingItemParameters(), is(properties.getShardingItemParameters()));
        assertThat(actual.getJobParameter(), is(properties.getJobParameter()));
        assertThat(actual.getMaxTimeDiffSeconds(), is(properties.getMaxTimeDiffSeconds()));
        assertThat(actual.getReconcileIntervalMinutes(), is(properties.getReconcileIntervalMinutes()));
        assertThat(actual.getJobShardingStrategyType(), is(properties.getJobShardingStrategyType()));
        assertThat(actual.getJobExecutorThreadPoolSizeProviderType(), is(properties.getJobExecutorThreadPoolSizeProviderType()));
        assertThat(actual.getJobErrorHandlerType(), is(properties.getJobErrorHandlerType()));
        assertThat(actual.getJobListenerTypes().toArray(), is(properties.getJobListenerTypes().toArray()));
        assertThat(actual.getDescription(), is(properties.getDescription()));
        assertThat(actual.isDisabled(), is(properties.isDisabled()));
        assertThat(actual.isOverwrite(), is(properties.isOverwrite()));
        assertThat(actual.getLabel(), is(properties.getLabel()));
        assertThat(actual.isStaticSharding(), is(properties.isStaticSharding()));
        assertThat(actual.isMisfire(), is(properties.isMisfire()));
        assertThat(actual.isFailover(), is(properties.isFailover()));
        assertThat(actual.isMonitorExecution(), is(properties.isMonitorExecution()));
        assertThat(actual.getProps().size(), is(properties.getProps().size()));
        assertThat(actual.getProps().getProperty("test"), is(properties.getProps().getProperty("test")));
    }
    
    @Test
    void assertToJobConfigurationWithDefaultValues() {
        ElasticJobConfigurationProperties properties = new ElasticJobConfigurationProperties();
        properties.setShardingTotalCount(3);
        JobConfiguration actual = properties.toJobConfiguration("testJob");
        JobConfiguration expected = JobConfiguration.newBuilder("testJob", 3).build();
        assertThat(actual.getJobName(), is(expected.getJobName()));
        assertThat(actual.getShardingTotalCount(), is(expected.getShardingTotalCount()));
        assertThat(actual.getCron(), is(expected.getCron()));
        assertThat(actual.getTimeZone(), is(expected.getTimeZone()));
        assertThat(actual.getShardingItemParameters(), is(expected.getShardingItemParameters()));
        assertThat(actual.getJobParameter(), is(expected.getJobParameter()));
        assertThat(actual.isMonitorExecution(), is(expected.isMonitorExecution()));
        assertThat(actual.isFailover(), is(expected.isFailover()));
        assertThat(actual.isMisfire(), is(expected.isMisfire()));
        assertThat(actual.getMaxTimeDiffSeconds(), is(expected.getMaxTimeDiffSeconds()));
        assertThat(actual.getReconcileIntervalMinutes(), is(expected.getReconcileIntervalMinutes()));
        assertThat(actual.getJobShardingStrategyType(), is(expected.getJobShardingStrategyType()));
        assertThat(actual.getJobExecutorThreadPoolSizeProviderType(), is(expected.getJobExecutorThreadPoolSizeProviderType()));
        assertThat(actual.getJobErrorHandlerType(), is(expected.getJobErrorHandlerType()));
        assertThat(actual.getJobListenerTypes(), is(expected.getJobListenerTypes()));
        assertThat(actual.getExtraConfigurations(), is(expected.getExtraConfigurations()));
        assertThat(actual.getDescription(), is(expected.getDescription()));
        assertThat(actual.getProps(), is(expected.getProps()));
        assertThat(actual.isDisabled(), is(expected.isDisabled()));
        assertThat(actual.isOverwrite(), is(expected.isOverwrite()));
        assertThat(actual.getLabel(), is(expected.getLabel()));
        assertThat(actual.isStaticSharding(), is(expected.isStaticSharding()));
        assertThat(actual.getMaxWaitMillis(), is(expected.getMaxWaitMillis()));
    }
}
