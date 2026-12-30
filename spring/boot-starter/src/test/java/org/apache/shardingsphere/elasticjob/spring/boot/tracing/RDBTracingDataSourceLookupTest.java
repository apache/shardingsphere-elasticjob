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
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class RDBTracingDataSourceLookupTest {
    
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner().withUserConfiguration(ElasticJobTracingConfiguration.class)
            .withPropertyValues("elasticjob.tracing.type=RDB");
    
    @Test
    void assertOnlyDataSourceIsUsedWhateverItsName() {
        contextRunner.withBean("appDataSource", DataSource.class, () -> createDataSource("lookup_only"))
                .run(context -> assertTracingDataSource(context.getBean("appDataSource"), context.getBean(TracingConfiguration.class)));
    }
    
    @Test
    void assertPrimaryDataSourceIsUsed() {
        contextRunner.withBean("firstDataSource", DataSource.class, () -> createDataSource("lookup_first"))
                .withBean("secondDataSource", DataSource.class, () -> createDataSource("lookup_second"), definition -> definition.setPrimary(true))
                .run(context -> assertTracingDataSource(context.getBean("secondDataSource"), context.getBean(TracingConfiguration.class)));
    }
    
    @Test
    void assertDataSourceNamedDataSourceIsPreferredToPrimaryOne() {
        contextRunner.withBean("dataSource", DataSource.class, () -> createDataSource("lookup_named"))
                .withBean("otherDataSource", DataSource.class, () -> createDataSource("lookup_other"), definition -> definition.setPrimary(true))
                .run(context -> assertTracingDataSource(context.getBean("dataSource"), context.getBean(TracingConfiguration.class)));
    }
    
    @Test
    void assertFailureWithoutDataSource() {
        contextRunner.run(context -> {
            Throwable actual = context.getStartupFailure();
            assertNotNull(actual);
            assertThat(actual.getMessage(), containsString("RDB tracing needs elasticjob.tracing.data-source"));
        });
    }
    
    private void assertTracingDataSource(final Object expected, final TracingConfiguration<?> actual) {
        assertSame(expected, actual.getTracingStorageConfiguration().getStorage());
    }
    
    private DataSource createDataSource(final String database) {
        HikariDataSource result = new HikariDataSource();
        result.setJdbcUrl("jdbc:h2:mem:" + database);
        result.setUsername("sa");
        return result;
    }
}
