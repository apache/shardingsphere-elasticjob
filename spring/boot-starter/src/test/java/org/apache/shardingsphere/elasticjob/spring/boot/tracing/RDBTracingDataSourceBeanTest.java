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
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RDBTracingDataSourceBeanTest {
    
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner().withUserConfiguration(AutoConfig.class)
            .withPropertyValues("elasticjob.reg-center.type=memory", "elasticjob.reg-center.namespace=rdb-tracing-bean", "elasticjob.tracing.type=RDB",
                    "spring.datasource.url=jdbc:h2:mem:rdb_tracing_application;DB_CLOSE_DELAY=-1", "spring.datasource.username=sa");
    
    @Test
    void assertTracingUsesApplicationDataSourceWithoutHidingItFromSpringBoot() {
        contextRunner.run(context -> {
            DataSource dataSource = context.getBean(DataSource.class);
            assertSame(dataSource, context.getBean(JdbcTemplate.class).getDataSource());
            assertEquals(1, context.getBeansOfType(PlatformTransactionManager.class).size());
            assertSame(dataSource, context.getBean(TracingConfiguration.class).getTracingStorageConfiguration().getStorage());
        });
    }
    
    @Test
    void assertDedicatedTracingDataSourceIsNotABeanAndIsClosedWithTheContext() {
        AtomicReference<HikariDataSource> actual = new AtomicReference<>();
        contextRunner.withPropertyValues("elasticjob.tracing.data-source.url=jdbc:h2:mem:rdb_tracing_dedicated;DB_CLOSE_DELAY=-1",
                "elasticjob.tracing.data-source.username=sa", "elasticjob.tracing.data-source.driver-class-name=org.h2.Driver")
                .run(context -> {
                    DataSource dataSource = context.getBean(DataSource.class);
                    assertSame(dataSource, context.getBean(JdbcTemplate.class).getDataSource());
                    assertEquals(1, context.getBeansOfType(PlatformTransactionManager.class).size());
                    actual.set((HikariDataSource) context.getBean(TracingConfiguration.class).getTracingStorageConfiguration().getStorage());
                    assertNotSame(dataSource, actual.get());
                });
        assertTrue(actual.get().isClosed());
    }
    
    @Test
    void assertTracingDataSourceBeanOfTheApplicationIsUsed() {
        DataSource expected = createDataSource("rdb_tracing_own_bean");
        contextRunner.withAllowBeanDefinitionOverriding(true)
                .withBean("dataSource", DataSource.class, () -> createDataSource("rdb_tracing_own_application"))
                .withBean("tracingDataSource", DataSource.class, () -> expected)
                .run(context -> assertSame(expected, context.getBean(TracingConfiguration.class).getTracingStorageConfiguration().getStorage()));
    }
    
    private DataSource createDataSource(final String database) {
        HikariDataSource result = new HikariDataSource();
        result.setJdbcUrl("jdbc:h2:mem:" + database);
        result.setUsername("sa");
        return result;
    }
    
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class AutoConfig {
    }
}
