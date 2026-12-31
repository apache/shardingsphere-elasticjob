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
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.tracing.micrometer.config.MicrometerTracingStorageConfiguration;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.lang.Nullable;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;

/**
 * ElasticJob tracing auto configuration.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TracingProperties.class)
public class ElasticJobTracingConfiguration {
    
    /**
     * Create a bean of job configuration customizer, which adds the tracing configuration bean to jobs.
     *
     * @param beanFactory bean factory to find the tracing configuration bean
     * @param tracingProperties tracing properties
     * @return job configuration customizer
     */
    @Bean
    public TracingJobConfigurationCustomizer tracingJobConfigurationCustomizer(final ListableBeanFactory beanFactory, final TracingProperties tracingProperties) {
        return new TracingJobConfigurationCustomizer(beanFactory, tracingProperties);
    }
    
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "elasticjob.tracing.type", havingValue = "RDB")
    static class RDBTracingConfiguration implements DisposableBean {
        
        // Not a bean, as a second DataSource bean makes the auto configurations of Spring Boot which need a single one back off.
        private HikariDataSource tracingDataSource;
        
        /**
         * Create a bean of tracing configuration.
         *
         * <p>Without a tracing data source, the {@code DataSource} bean named {@code dataSource} is used, otherwise the only or primary one.</p>
         *
         * @param namedDataSource provider of the bean named dataSource
         * @param dataSources provider of all data source beans
         * @param applicationTracingDataSource bean named tracingDataSource which the application defines itself, preferred to everything else
         * @param tracingProperties tracing properties
         * @return a bean of tracing configuration
         */
        @Bean
        public TracingConfiguration<DataSource> tracingConfiguration(@Qualifier("dataSource") final ObjectProvider<DataSource> namedDataSource,
                                                                     final ObjectProvider<DataSource> dataSources,
                                                                     @Qualifier("tracingDataSource") @Nullable final DataSource applicationTracingDataSource,
                                                                     final TracingProperties tracingProperties) {
            if (null != applicationTracingDataSource) {
                return new TracingConfiguration<>("RDB", applicationTracingDataSource);
            }
            if (null != tracingProperties.getDataSource()) {
                tracingDataSource = createTracingDataSource(tracingProperties.getDataSource());
                return new TracingConfiguration<>("RDB", tracingDataSource);
            }
            DataSource dataSource = namedDataSource.getIfAvailable();
            if (null == dataSource) {
                dataSource = dataSources.getIfUnique();
            }
            if (null == dataSource) {
                throw new IllegalArgumentException("RDB tracing needs elasticjob.tracing.data-source, or a DataSource bean which is named `dataSource`, the only one or the primary one");
            }
            return new TracingConfiguration<>("RDB", dataSource);
        }
        
        private HikariDataSource createTracingDataSource(final TracingDataSourceProperties properties) {
            HikariDataSource result = new HikariDataSource();
            result.setJdbcUrl(properties.getUrl());
            result.setUsername(properties.getUsername());
            result.setPassword(properties.getPassword());
            if (StringUtils.hasText(properties.getDriverClassName())) {
                result.setDriverClassName(properties.getDriverClassName());
            }
            return result;
        }
        
        @Override
        public void destroy() {
            if (null != tracingDataSource) {
                tracingDataSource.close();
            }
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({MeterRegistry.class, MicrometerTracingStorageConfiguration.class})
    @ConditionalOnBean(MeterRegistry.class)
    static class MicrometerTracingConfiguration {
        
        @Bean
        public TracingConfiguration<MeterRegistry> micrometerTracingConfiguration(final ConfigurableListableBeanFactory beanFactory) {
            MeterRegistry meterRegistry = resolveMeterRegistry(beanFactory);
            return TracingConfiguration.fromStorageConfiguration("MICROMETER", new MicrometerTracingStorageConfiguration(meterRegistry));
        }
        
        static MeterRegistry resolveMeterRegistry(final ConfigurableListableBeanFactory beanFactory) {
            String[] meterRegistryNames = beanFactory.getBeanNamesForType(MeterRegistry.class);
            if (1 == meterRegistryNames.length) {
                return beanFactory.getBean(meterRegistryNames[0], MeterRegistry.class);
            }
            String primaryName = null;
            for (String each : meterRegistryNames) {
                if (beanFactory.getBeanDefinition(each).isPrimary()) {
                    if (null != primaryName) {
                        throw new IllegalArgumentException("More than one primary MeterRegistry bean is available for Micrometer tracing");
                    }
                    primaryName = each;
                }
            }
            if (null == primaryName) {
                throw new IllegalArgumentException("More than one MeterRegistry bean is available for Micrometer tracing; mark exactly one as primary");
            }
            return beanFactory.getBean(primaryName, MeterRegistry.class);
        }
    }
}
