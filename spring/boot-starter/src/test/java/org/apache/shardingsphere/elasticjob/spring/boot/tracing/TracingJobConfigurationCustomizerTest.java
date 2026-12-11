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

package org.apache.shardingsphere.elasticjob.spring.boot.tracing;

import com.zaxxer.hikari.HikariDataSource;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import javax.sql.DataSource;
import java.util.Collections;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TracingJobConfigurationCustomizerTest {
    
    private final TracingProperties tracingProperties = new TracingProperties();
    
    private final DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
    
    @Test
    void assertCustomizeWithoutTracingConfigurationBean() {
        JobConfiguration jobConfig = createJobConfiguration();
        createCustomizer().customize(jobConfig);
        assertTrue(jobConfig.getExtraConfigurations().isEmpty());
    }
    
    @Test
    void assertCustomizeWithTracingConfigurationBean() {
        TracingConfiguration<DataSource> tracingConfig = registerTracingConfiguration("tracingConfiguration");
        JobConfiguration jobConfig = createJobConfiguration();
        createCustomizer().customize(jobConfig);
        assertThat(jobConfig.getExtraConfigurations().size(), is(1));
        assertThat(jobConfig.getExtraConfigurations().iterator().next(), sameInstance(tracingConfig));
    }
    
    @Test
    void assertCustomizeWithExcludedJob() {
        registerTracingConfiguration("tracingConfiguration");
        tracingProperties.setExcludeJobNames(Collections.singleton("fooJob"));
        JobConfiguration excludedJobConfig = createJobConfiguration();
        createCustomizer().customize(excludedJobConfig);
        assertTrue(excludedJobConfig.getExtraConfigurations().isEmpty());
        JobConfiguration otherJobConfig = JobConfiguration.newBuilder("barJob", 1).build();
        createCustomizer().customize(otherJobConfig);
        assertThat(otherJobConfig.getExtraConfigurations().size(), is(1));
    }
    
    @Test
    void assertCustomizeWithIncludedJob() {
        registerTracingConfiguration("tracingConfiguration");
        tracingProperties.setIncludeJobNames(Collections.singleton("fooJob"));
        JobConfiguration includedJobConfig = createJobConfiguration();
        createCustomizer().customize(includedJobConfig);
        assertThat(includedJobConfig.getExtraConfigurations().size(), is(1));
        JobConfiguration otherJobConfig = JobConfiguration.newBuilder("barJob", 1).build();
        createCustomizer().customize(otherJobConfig);
        assertTrue(otherJobConfig.getExtraConfigurations().isEmpty());
    }
    
    @Test
    void assertCustomizeWithIncludeAndExcludeJobNames() {
        registerTracingConfiguration("tracingConfiguration");
        tracingProperties.setIncludeJobNames(Collections.singleton("fooJob"));
        tracingProperties.setExcludeJobNames(Collections.singleton("barJob"));
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> createCustomizer().customize(createJobConfiguration()));
        assertThat(actual.getMessage(), is("[tracing.includeJobNames] and [tracing.excludeJobNames] are mutually exclusive."));
    }
    
    @Test
    void assertCustomizeWithTracingConfigurationOfJob() {
        registerTracingConfiguration("tracingConfiguration");
        TracingConfiguration<DataSource> jobTracingConfig = createTracingConfiguration();
        JobConfiguration jobConfig = createJobConfiguration();
        jobConfig.getExtraConfigurations().add(jobTracingConfig);
        createCustomizer().customize(jobConfig);
        assertThat(jobConfig.getExtraConfigurations().size(), is(1));
        assertThat(jobConfig.getExtraConfigurations().iterator().next(), sameInstance(jobTracingConfig));
    }
    
    @Test
    void assertCustomizeWithMoreThanOneTracingConfigurationBean() {
        registerTracingConfiguration("tracingConfiguration");
        registerTracingConfiguration("extraTracingConfiguration");
        BeanCreationException actual = assertThrows(BeanCreationException.class, () -> createCustomizer().customize(createJobConfiguration()));
        assertThat(actual.getMessage(), containsString("More than one [org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration] beans found"));
        assertThat(actual.getMessage(), containsString("[elasticjob.tracing.type]"));
    }
    
    @Test
    void assertAfterSingletonsInstantiatedWithMoreThanOneTracingConfigurationBean() {
        registerTracingConfiguration("tracingConfiguration");
        registerTracingConfiguration("extraTracingConfiguration");
        assertThrows(BeanCreationException.class, () -> createCustomizer().afterSingletonsInstantiated());
    }
    
    @Test
    void assertAfterSingletonsInstantiatedWithoutTracingConfigurationBean() {
        assertDoesNotThrow(() -> createCustomizer().afterSingletonsInstantiated());
    }
    
    @Test
    void assertAfterSingletonsInstantiatedWithTracingConfigurationBean() {
        registerTracingConfiguration("tracingConfiguration");
        assertDoesNotThrow(() -> createCustomizer().afterSingletonsInstantiated());
    }
    
    private TracingJobConfigurationCustomizer createCustomizer() {
        return new TracingJobConfigurationCustomizer(beanFactory, tracingProperties);
    }
    
    private JobConfiguration createJobConfiguration() {
        return JobConfiguration.newBuilder("fooJob", 1).build();
    }
    
    private TracingConfiguration<DataSource> registerTracingConfiguration(final String beanName) {
        TracingConfiguration<DataSource> result = createTracingConfiguration();
        beanFactory.registerSingleton(beanName, result);
        return result;
    }
    
    private TracingConfiguration<DataSource> createTracingConfiguration() {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setJdbcUrl("jdbc:h2:mem:tracing_job_configuration_customizer");
        return new TracingConfiguration<>("RDB", dataSource);
    }
}
