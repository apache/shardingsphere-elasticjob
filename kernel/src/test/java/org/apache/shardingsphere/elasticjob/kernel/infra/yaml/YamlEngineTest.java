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

package org.apache.shardingsphere.elasticjob.kernel.infra.yaml;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobExtraConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.fixture.FooYamlConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.fixture.config.TracingStorageConfigurationFixture;
import org.apache.shardingsphere.elasticjob.kernel.tracing.yaml.YamlJobEventCallerConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.yaml.YamlTracingConfiguration;
import org.apache.shardingsphere.elasticjob.spi.yaml.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.error.YAMLException;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YamlEngineTest {
    
    private static final String YAML = "bar: bar\n"
            + "foo: foo\n"
            + "nest:\n"
            + "  bar: nest_bar\n"
            + "  foo: nest_foo\n";
    
    private static final String YAML_WITH_NULL = "foo: foo\n";
    
    private static final String LEGACY_TRACING_CLASS_NAME = "org.apache.shardingsphere.elasticjob.tracing.yaml.YamlTracingConfiguration";
    
    private static final String JOB_WITH_TRACING_YAML_TEMPLATE = "cron: 0/5 * * * * ?\n"
            + "jobExtraConfigurations:\n"
            + "- !!%s\n"
            + "  tracingStorageConfiguration: !!" + YamlJobEventCallerConfiguration.class.getName() + " {}\n"
            + "  type: RDB\n"
            + "jobName: demoJob\n"
            + "shardingTotalCount: 3\n";
    
    private static final String JOB_WITH_LEGACY_EXECUTOR_HANDLER_TYPE_YAML = "cron: 0/2 * * * * ?\n"
            + "jobExecutorServiceHandlerType: SINGLE_THREAD\n"
            + "jobName: demoJob\n"
            + "maxTimeDiffSeconds: -1\n"
            + "shardingTotalCount: 1\n";
    
    @Test
    void assertMarshal() {
        FooYamlConfiguration actual = new FooYamlConfiguration();
        actual.setFoo("foo");
        actual.setBar("bar");
        FooYamlConfiguration nest = new FooYamlConfiguration();
        nest.setFoo("nest_foo");
        nest.setBar("nest_bar");
        actual.setNest(nest);
        assertThat(YamlEngine.marshal(actual), is(YAML));
    }
    
    @Test
    void assertMarshalWithNullValue() {
        FooYamlConfiguration actual = new FooYamlConfiguration();
        actual.setFoo("foo");
        assertThat(YamlEngine.marshal(actual), is(YAML_WITH_NULL));
    }
    
    @Test
    void assertUnmarshal() {
        FooYamlConfiguration actual = YamlEngine.unmarshal(YAML, FooYamlConfiguration.class);
        assertThat(actual.getFoo(), is("foo"));
        assertThat(actual.getBar(), is("bar"));
        assertThat(actual.getNest().getFoo(), is("nest_foo"));
        assertThat(actual.getNest().getBar(), is("nest_bar"));
    }
    
    @Test
    void assertUnmarshalWithNullValue() {
        FooYamlConfiguration actual = YamlEngine.unmarshal(YAML_WITH_NULL, FooYamlConfiguration.class);
        assertThat(actual.getFoo(), is("foo"));
        assertNull(actual.getBar());
        assertNull(actual.getNest());
    }
    
    @Test
    void assertUnmarshalLegacyTracingConfigurationTag() {
        JobConfigurationPOJO actual = YamlEngine.unmarshal(String.format(JOB_WITH_TRACING_YAML_TEMPLATE, LEGACY_TRACING_CLASS_NAME), JobConfigurationPOJO.class);
        assertThat(actual.getJobExtraConfigurations().size(), is(1));
        YamlConfiguration<?> extraConfig = actual.getJobExtraConfigurations().iterator().next();
        assertThat(extraConfig, instanceOf(YamlTracingConfiguration.class));
        YamlTracingConfiguration<?> yamlTracingConfig = (YamlTracingConfiguration<?>) extraConfig;
        assertThat(yamlTracingConfig.getType(), is("RDB"));
        assertThat(yamlTracingConfig.getTracingStorageConfiguration(), instanceOf(YamlJobEventCallerConfiguration.class));
        JobConfiguration jobConfig = actual.toJobConfiguration();
        assertThat(jobConfig.getExtraConfigurations().size(), is(1));
        JobExtraConfiguration converted = jobConfig.getExtraConfigurations().iterator().next();
        assertThat(converted, instanceOf(TracingConfiguration.class));
        TracingConfiguration<?> tracingConfig = (TracingConfiguration<?>) converted;
        assertThat(tracingConfig.getType(), is("RDB"));
        assertThat(tracingConfig.getTracingStorageConfiguration(), instanceOf(TracingStorageConfigurationFixture.class));
    }
    
    @Test
    void assertUnmarshalCurrentTracingConfigurationTag() {
        JobConfigurationPOJO actual = YamlEngine.unmarshal(String.format(JOB_WITH_TRACING_YAML_TEMPLATE, YamlTracingConfiguration.class.getName()), JobConfigurationPOJO.class);
        assertThat(actual.getJobExtraConfigurations().size(), is(1));
        YamlConfiguration<?> extraConfig = actual.getJobExtraConfigurations().iterator().next();
        assertThat(extraConfig, instanceOf(YamlTracingConfiguration.class));
        YamlTracingConfiguration<?> yamlTracingConfig = (YamlTracingConfiguration<?>) extraConfig;
        assertThat(yamlTracingConfig.getType(), is("RDB"));
        assertThat(yamlTracingConfig.getTracingStorageConfiguration(), instanceOf(YamlJobEventCallerConfiguration.class));
    }
    
    @Test
    void assertMarshalTracingConfigurationUsesCurrentTag() {
        JobConfigurationPOJO pojo = YamlEngine.unmarshal(String.format(JOB_WITH_TRACING_YAML_TEMPLATE, LEGACY_TRACING_CLASS_NAME), JobConfigurationPOJO.class);
        String actual = YamlEngine.marshal(pojo);
        assertTrue(actual.contains("!!" + YamlTracingConfiguration.class.getName()));
        assertFalse(actual.contains(LEGACY_TRACING_CLASS_NAME));
        JobConfigurationPOJO reparsed = YamlEngine.unmarshal(actual, JobConfigurationPOJO.class);
        assertThat(reparsed.getJobExtraConfigurations().size(), is(1));
        assertThat(reparsed.getJobExtraConfigurations().iterator().next(), instanceOf(YamlTracingConfiguration.class));
    }
    
    @Test
    void assertUnmarshalLegacyJobExecutorServiceHandlerType() {
        JobConfigurationPOJO actual = YamlEngine.unmarshal(JOB_WITH_LEGACY_EXECUTOR_HANDLER_TYPE_YAML, JobConfigurationPOJO.class);
        assertThat(actual.getJobExecutorThreadPoolSizeProviderType(), is("SINGLE_THREAD"));
        JobConfiguration jobConfig = actual.toJobConfiguration();
        assertThat(jobConfig.getJobExecutorThreadPoolSizeProviderType(), is("SINGLE_THREAD"));
    }
    
    @Test
    void assertUnmarshalPrefersCurrentJobExecutorThreadPoolSizeProviderType() {
        String legacyFirstYaml = JOB_WITH_LEGACY_EXECUTOR_HANDLER_TYPE_YAML + "jobExecutorThreadPoolSizeProviderType: CPU\n";
        assertThat(YamlEngine.unmarshal(legacyFirstYaml, JobConfigurationPOJO.class).getJobExecutorThreadPoolSizeProviderType(), is("CPU"));
        String currentFirstYaml = "cron: 0/2 * * * * ?\n"
                + "jobExecutorThreadPoolSizeProviderType: CPU\n"
                + "jobExecutorServiceHandlerType: SINGLE_THREAD\n"
                + "jobName: demoJob\n"
                + "shardingTotalCount: 1\n";
        assertThat(YamlEngine.unmarshal(currentFirstYaml, JobConfigurationPOJO.class).getJobExecutorThreadPoolSizeProviderType(), is("CPU"));
    }
    
    @Test
    void assertUnmarshalUsesLegacyWhenCurrentJobExecutorThreadPoolSizeProviderTypeIsNull() {
        String legacyFirstYaml = JOB_WITH_LEGACY_EXECUTOR_HANDLER_TYPE_YAML + "jobExecutorThreadPoolSizeProviderType: null\n";
        assertThat(YamlEngine.unmarshal(legacyFirstYaml, JobConfigurationPOJO.class).getJobExecutorThreadPoolSizeProviderType(), is("SINGLE_THREAD"));
        String currentFirstYaml = "cron: 0/2 * * * * ?\n"
                + "jobExecutorThreadPoolSizeProviderType: null\n"
                + "jobExecutorServiceHandlerType: SINGLE_THREAD\n"
                + "jobName: demoJob\n"
                + "shardingTotalCount: 1\n";
        assertThat(YamlEngine.unmarshal(currentFirstYaml, JobConfigurationPOJO.class).getJobExecutorThreadPoolSizeProviderType(), is("SINGLE_THREAD"));
        String currentNullOnlyYaml = "cron: 0/2 * * * * ?\n"
                + "jobExecutorThreadPoolSizeProviderType: null\n"
                + "jobName: demoJob\n"
                + "shardingTotalCount: 1\n";
        assertNull(YamlEngine.unmarshal(currentNullOnlyYaml, JobConfigurationPOJO.class).getJobExecutorThreadPoolSizeProviderType());
    }
    
    @Test
    void assertMarshalJobExecutorThreadPoolSizeProviderTypeUsesCurrentProperty() {
        JobConfigurationPOJO pojo = YamlEngine.unmarshal(JOB_WITH_LEGACY_EXECUTOR_HANDLER_TYPE_YAML, JobConfigurationPOJO.class);
        String actual = YamlEngine.marshal(pojo);
        assertTrue(actual.contains("jobExecutorThreadPoolSizeProviderType: SINGLE_THREAD"));
        assertFalse(actual.contains("jobExecutorServiceHandlerType"));
        JobConfigurationPOJO reparsed = YamlEngine.unmarshal(actual, JobConfigurationPOJO.class);
        assertThat(reparsed.getJobExecutorThreadPoolSizeProviderType(), is("SINGLE_THREAD"));
    }
    
    @Test
    void assertUnmarshalRejectsUnknownProperties() {
        assertThrows(YAMLException.class, () -> YamlEngine.unmarshal("jobName: demoJob\nunknownProperty: value\n", JobConfigurationPOJO.class));
        assertThrows(YAMLException.class, () -> YamlEngine.unmarshal("foo: foo\njobExecutorServiceHandlerType: SINGLE_THREAD\n", FooYamlConfiguration.class));
    }
}
