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

import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;

class ElasticJobSpringBootMultipleRegistryCentersTest {
    
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ElasticJobAutoConfiguration.class)).withUserConfiguration(TwoRegistryCenters.class);
    
    @Test
    void assertStartWithoutJobsOfProperties() {
        contextRunner.run(context -> assertNull(context.getStartupFailure()));
    }
    
    @Test
    void assertFailWithJobsOfProperties() {
        contextRunner.withPropertyValues("elasticjob.jobs.scriptJob.elasticJobType=SCRIPT", "elasticjob.jobs.scriptJob.shardingTotalCount=1")
                .run(context -> assertThat(context.getStartupFailure().getMessage(), containsString("The jobs of [elasticjob.jobs] need a single or a primary CoordinatorRegistryCenter bean")));
    }
    
    @Configuration(proxyBeanMethods = false)
    static class TwoRegistryCenters {
        
        @Bean(initMethod = "init", destroyMethod = "close")
        MemoryRegistryCenter first() {
            return new MemoryRegistryCenter(new MemoryConfiguration("multiple-first"));
        }
        
        @Bean(initMethod = "init", destroyMethod = "close")
        MemoryRegistryCenter second() {
            return new MemoryRegistryCenter(new MemoryConfiguration("multiple-second"));
        }
    }
}
