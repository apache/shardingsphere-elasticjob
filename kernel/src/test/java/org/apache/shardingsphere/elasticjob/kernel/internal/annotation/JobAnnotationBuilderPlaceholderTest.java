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

package org.apache.shardingsphere.elasticjob.kernel.internal.annotation;

import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.apache.shardingsphere.elasticjob.annotation.ElasticJobProp;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobAnnotationBuilderPlaceholderTest {
    
    private static final Map<String, String> VALUES = new HashMap<>();
    
    static {
        VALUES.put("${job.cron}", "0/5 * * * * ?");
        VALUES.put("${job.timeZone}", "GMT+08:00");
        VALUES.put("${job.shardingItemParameters}", "0=a,1=b");
        VALUES.put("${job.jobParameter}", "param");
        VALUES.put("${job.shardingStrategy}", "AVG_ALLOCATION");
        VALUES.put("${job.threadPoolSizeProvider}", "CPU");
        VALUES.put("${job.errorHandler}", "LOG");
        VALUES.put("${job.listener}", "LOG");
        VALUES.put("${job.description}", "desc");
        VALUES.put("${job.label}", "label");
        VALUES.put("${job.dependsOn}", "upstreamJob");
        VALUES.put("${job.prop}", "propValue");
    }
    
    private static final UnaryOperator<String> RESOLVER = value -> {
        String result = value;
        for (Map.Entry<String, String> entry : VALUES.entrySet()) {
            result = result.replace(entry.getKey(), entry.getValue());
        }
        return result;
    };
    
    @Test
    void assertGenerateJobConfigurationResolvesStringAttributes() {
        JobConfiguration actual = JobAnnotationBuilder.generateJobConfiguration(PlaceholderJob.class, RESOLVER);
        assertThat(actual.getCron(), is("0/5 * * * * ?"));
        assertThat(actual.getTimeZone(), is("GMT+08:00"));
        assertThat(actual.getShardingItemParameters(), is("0=a,1=b"));
        assertThat(actual.getJobParameter(), is("param"));
        assertThat(actual.getJobShardingStrategyType(), is("AVG_ALLOCATION"));
        assertThat(actual.getJobExecutorThreadPoolSizeProviderType(), is("CPU"));
        assertThat(actual.getJobErrorHandlerType(), is("LOG"));
        assertThat(actual.getJobListenerTypes().size(), is(2));
        assertTrue(actual.getJobListenerTypes().contains("NOOP"));
        assertTrue(actual.getJobListenerTypes().contains("LOG"));
        assertThat(actual.getDescription(), is("desc"));
        assertThat(actual.getLabel(), is("label"));
        assertThat(actual.getProps().getProperty("key"), is("propValue"));
    }
    
    @Test
    void assertGenerateJobConfigurationDoesNotResolveJobName() {
        JobConfiguration actual = JobAnnotationBuilder.generateJobConfiguration(PlaceholderJob.class, RESOLVER);
        assertThat(actual.getJobName(), is("${job.name}"));
    }
    
    @Test
    void assertGenerateJobConfigurationWithoutResolverKeepsRawValues() {
        JobConfiguration actual = JobAnnotationBuilder.generateJobConfiguration(PlaceholderJob.class);
        assertThat(actual.getJobName(), is("${job.name}"));
        assertThat(actual.getCron(), is("${job.cron}"));
        assertThat(actual.getTimeZone(), is("${job.timeZone}"));
        assertThat(actual.getShardingItemParameters(), is("${job.shardingItemParameters}"));
        assertThat(actual.getJobParameter(), is("${job.jobParameter}"));
        assertThat(actual.getJobShardingStrategyType(), is("${job.shardingStrategy}"));
        assertThat(actual.getJobExecutorThreadPoolSizeProviderType(), is("${job.threadPoolSizeProvider}"));
        assertThat(actual.getJobErrorHandlerType(), is("${job.errorHandler}"));
        assertTrue(actual.getJobListenerTypes().contains("${job.listener}"));
        assertThat(actual.getDescription(), is("${job.description}"));
        assertThat(actual.getLabel(), is("${job.label}"));
        assertThat(actual.getProps().getProperty("key"), is("${job.prop}"));
    }
    
    @Test
    void assertGenerateJobConfigurationWithIdentityResolverKeepsRawValues() {
        assertThat(JobAnnotationBuilder.generateJobConfiguration(PlaceholderJob.class, UnaryOperator.identity()).getCron(), is("${job.cron}"));
    }
    
    @Test
    void assertGenerateJobConfigurationWithResolvedEmptyCronAndTimeZone() {
        JobConfiguration actual = JobAnnotationBuilder.generateJobConfiguration(EmptyDefaultPlaceholderJob.class, value -> value.replace("${job.cron:}", "").replace("${job.timeZone:}", ""));
        assertNull(actual.getCron());
        assertNull(actual.getTimeZone());
    }
    
    @Test
    void assertGenerateJobConfigurationResolvesDependsOn() {
        JobConfiguration actual = JobAnnotationBuilder.generateJobConfiguration(PlaceholderDependsOnJob.class, RESOLVER);
        assertThat(actual.getDependsOn().size(), is(1));
        assertTrue(actual.getDependsOn().contains("upstreamJob"));
        assertTrue(JobAnnotationBuilder.generateJobConfiguration(PlaceholderDependsOnJob.class).getDependsOn().contains("${job.dependsOn}"));
    }
    
    @ElasticJobConfiguration(
            jobName = "${job.name}",
            cron = "${job.cron}",
            timeZone = "${job.timeZone}",
            shardingTotalCount = 2,
            shardingItemParameters = "${job.shardingItemParameters}",
            jobParameter = "${job.jobParameter}",
            jobShardingStrategyType = "${job.shardingStrategy}",
            jobExecutorThreadPoolSizeProviderType = "${job.threadPoolSizeProvider}",
            jobErrorHandlerType = "${job.errorHandler}",
            jobListenerTypes = {"NOOP", "${job.listener}"},
            description = "${job.description}",
            props = @ElasticJobProp(key = "key", value = "${job.prop}"),
            label = "${job.label}")
    private static final class PlaceholderJob {
    }
    
    @ElasticJobConfiguration(jobName = "placeholderDependsOnJob", shardingTotalCount = 1, dependsOn = "${job.dependsOn}")
    private static final class PlaceholderDependsOnJob {
    }
    
    @ElasticJobConfiguration(jobName = "emptyDefaultPlaceholderJob", cron = "${job.cron:}", timeZone = "${job.timeZone:}", shardingTotalCount = 1)
    private static final class EmptyDefaultPlaceholderJob {
    }
}
