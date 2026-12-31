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
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;

import java.sql.Connection;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ElasticJobTracingConfigurationTest {
    
    @Test
    void assertMicrometerTracingUsesUniqueMeterRegistry() {
        new ApplicationContextRunner()
                .withUserConfiguration(ElasticJobTracingConfiguration.class)
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .run(context -> {
                    TracingConfiguration<?> actual = context.getBean(TracingConfiguration.class);
                    assertEquals("MICROMETER", actual.getType());
                });
    }
    
    @Test
    void assertPrimaryMeterRegistryIsUsed() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        SimpleMeterRegistry primary = new SimpleMeterRegistry();
        RootBeanDefinition primaryDefinition = new RootBeanDefinition(SimpleMeterRegistry.class);
        primaryDefinition.setPrimary(true);
        primaryDefinition.setInstanceSupplier(() -> primary);
        beanFactory.registerBeanDefinition("primaryMeterRegistry", primaryDefinition);
        SimpleMeterRegistry secondary = new SimpleMeterRegistry();
        RootBeanDefinition secondaryDefinition = new RootBeanDefinition(SimpleMeterRegistry.class);
        secondaryDefinition.setInstanceSupplier(() -> secondary);
        beanFactory.registerBeanDefinition("secondaryMeterRegistry", secondaryDefinition);
        MeterRegistry actual = ElasticJobTracingConfiguration.MicrometerTracingConfiguration.resolveMeterRegistry(beanFactory);
        assertSame(primary, actual);
    }
    
    @Test
    void assertMultipleMeterRegistriesFailFast() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        RootBeanDefinition first = new RootBeanDefinition(SimpleMeterRegistry.class);
        RootBeanDefinition second = new RootBeanDefinition(SimpleMeterRegistry.class);
        beanFactory.registerBeanDefinition("meterRegistry1", first);
        beanFactory.registerBeanDefinition("meterRegistry2", second);
        assertThrows(IllegalArgumentException.class,
                () -> ElasticJobTracingConfiguration.MicrometerTracingConfiguration.resolveMeterRegistry(beanFactory));
    }
    
    @Test
    void assertMicrometerTracingRequiresTheMicrometerStorageConfigurationClass() {
        // With an actuator MeterRegistry but without elasticjob-tracing-micrometer on the classpath the bean must not be created.
        org.springframework.boot.autoconfigure.condition.ConditionalOnClass annotation =
                ElasticJobTracingConfiguration.MicrometerTracingConfiguration.class.getAnnotation(org.springframework.boot.autoconfigure.condition.ConditionalOnClass.class);
        assertThat(java.util.Arrays.asList(annotation.value()), containsInAnyOrder(MeterRegistry.class,
                org.apache.shardingsphere.elasticjob.tracing.micrometer.config.MicrometerTracingStorageConfiguration.class));
    }
    
    @Test
    void assertTracingDataSourceBoundFromProperties() {
        new ApplicationContextRunner()
                .withUserConfiguration(ElasticJobTracingConfiguration.class)
                .withPropertyValues(
                        "elasticjob.tracing.type=RDB",
                        "elasticjob.tracing.data-source.url=jdbc:h2:mem:tracing_binding;DB_CLOSE_DELAY=-1",
                        "elasticjob.tracing.data-source.username=sa",
                        "elasticjob.tracing.data-source.password=password",
                        "elasticjob.tracing.data-source.driver-class-name=org.h2.Driver")
                .run(context -> {
                    HikariDataSource tracingDataSource = (HikariDataSource) context.getBean(TracingConfiguration.class).getTracingStorageConfiguration().getStorage();
                    assertEquals("jdbc:h2:mem:tracing_binding;DB_CLOSE_DELAY=-1", tracingDataSource.getJdbcUrl());
                    assertEquals("sa", tracingDataSource.getUsername());
                    assertEquals("password", tracingDataSource.getPassword());
                    assertEquals("org.h2.Driver", tracingDataSource.getDriverClassName());
                    assertInstanceOf(TracingConfiguration.class, context.getBean(TracingConfiguration.class));
                });
    }
    
    @Test
    void assertTracingDataSourceWithoutDriverClassName() {
        new ApplicationContextRunner()
                .withUserConfiguration(ElasticJobTracingConfiguration.class)
                .withPropertyValues("elasticjob.tracing.type=RDB", "elasticjob.tracing.data-source.url=jdbc:h2:mem:no_driver", "elasticjob.tracing.data-source.username=sa")
                .run(context -> {
                    HikariDataSource tracingDataSource = (HikariDataSource) context.getBean(TracingConfiguration.class).getTracingStorageConfiguration().getStorage();
                    try (Connection connection = tracingDataSource.getConnection()) {
                        assertEquals("jdbc:h2:mem:no_driver", connection.getMetaData().getURL());
                    }
                });
    }
}
