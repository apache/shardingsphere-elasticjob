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
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScheduleJobBootstrapLazyShutdownTest {
    
    private static final AtomicInteger CREATED = new AtomicInteger();
    
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(ElasticJobAutoConfiguration.class));
    
    @Test
    void assertLazyBootstrapIsNotCreatedWhenTheContextCloses() {
        CREATED.set(0);
        contextRunner.withUserConfiguration(CountingLazyBootstrapConfiguration.class)
                .withPropertyValues("elasticjob.reg-center.type=memory", "elasticjob.reg-center.namespace=lazy-bootstrap")
                .run(context -> assertTrue(context.isRunning()));
        assertEquals(0, CREATED.get());
    }
    
    @Test
    void assertExistingBootstrapsAreShutDownWithALazyBootstrapWhichCannotBeCreated() {
        contextRunner.withUserConfiguration(FailingLazyBootstrapConfiguration.class)
                .withPropertyValues("elasticjob.reg-center.type=memory", "elasticjob.reg-center.namespace=failing-lazy-bootstrap",
                        "elasticjob.jobs.failingLazyShutdownJob.elasticJobType=SCRIPT",
                        "elasticjob.jobs.failingLazyShutdownJob.cron=0 0 0 1 1 ? 2099",
                        "elasticjob.jobs.failingLazyShutdownJob.shardingTotalCount=1",
                        "elasticjob.jobs.failingLazyShutdownJob.props.script.command.line=echo")
                .run(context -> assertFalse(JobRegistry.getInstance().isShutdown("failingLazyShutdownJob")));
        assertTrue(JobRegistry.getInstance().isShutdown("failingLazyShutdownJob"));
    }
    
    @Configuration(proxyBeanMethods = false)
    static class CountingLazyBootstrapConfiguration {
        
        @Bean
        @Lazy
        OneOffJobBootstrap lazyOneOffJobBootstrap(final CoordinatorRegistryCenter registryCenter) {
            CREATED.incrementAndGet();
            SimpleJob job = shardingContext -> {
            };
            return new OneOffJobBootstrap(registryCenter, job, JobConfiguration.newBuilder("lazyShutdownJob", 1).build());
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class FailingLazyBootstrapConfiguration {
        
        @Bean
        @Lazy
        OneOffJobBootstrap failingLazyOneOffJobBootstrap() {
            throw new IllegalStateException("The registry center is not available.");
        }
    }
}
