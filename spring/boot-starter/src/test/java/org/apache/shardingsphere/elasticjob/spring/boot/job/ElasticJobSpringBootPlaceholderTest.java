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
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.spring.core.scanner.ElasticJobScan;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ElasticJobSpringBootPlaceholderTest {
    
    private static final String FIXTURE_PACKAGE = "org.apache.shardingsphere.elasticjob.spring.boot.job.fixture.placeholder.";
    
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ElasticJobAutoConfiguration.class))
            .withPropertyValues("elasticjob.reg-center.type=memory", "elasticjob.reg-center.namespace=placeholder-annotation-job");
    
    @Test
    void assertPlaceholderInCronIsResolvedAndJobIsScheduled() {
        contextRunner.withUserConfiguration(ResolvedPlaceholderJobScanConfiguration.class)
                .withPropertyValues("placeholder.cron=0 0 0 1 1 ?", "placeholder.timeZone=GMT+08:00", "placeholder.jobParameter=param")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    ScheduleJobBootstrap jobBootstrap = context.getBean("placeholderCronBootstrap", ScheduleJobBootstrap.class);
                    JobConfiguration jobConfig = ((JobScheduler) ReflectionUtils.getFieldValue(jobBootstrap, "jobScheduler")).getJobConfig();
                    assertThat(jobConfig.getCron(), is("0 0 0 1 1 ?"));
                    assertThat(jobConfig.getTimeZone(), is("GMT+08:00"));
                    assertThat(jobConfig.getJobParameter(), is("param"));
                });
    }
    
    @Test
    void assertCronPlaceholderWithEmptyDefaultAndNoPropertyGivesOneOffJob() {
        contextRunner.withUserConfiguration(DefaultEmptyPlaceholderJobScanConfiguration.class).run(context -> {
            assertNull(context.getStartupFailure());
            assertNotNull(context.getBean("placeholderDefaultEmptyCronBootstrap", OneOffJobBootstrap.class));
        });
    }
    
    @Test
    void assertUnresolvablePlaceholderFailsContextStart() {
        contextRunner.withUserConfiguration(MissingPlaceholderJobScanConfiguration.class).run(context -> {
            assertNotNull(context.getStartupFailure());
            assertThat(stackTraceOf(context.getStartupFailure()), containsString("placeholder.absent"));
        });
    }
    
    private String stackTraceOf(final Throwable throwable) {
        StringBuilder result = new StringBuilder();
        for (Throwable each = throwable; null != each; each = each.getCause()) {
            result.append(each).append('\n');
        }
        return result.toString();
    }
    
    @Configuration(proxyBeanMethods = false)
    @ElasticJobScan(basePackages = FIXTURE_PACKAGE + "resolved")
    static class ResolvedPlaceholderJobScanConfiguration {
    }
    
    @Configuration(proxyBeanMethods = false)
    @ElasticJobScan(basePackages = FIXTURE_PACKAGE + "oneoff")
    static class DefaultEmptyPlaceholderJobScanConfiguration {
    }
    
    @Configuration(proxyBeanMethods = false)
    @ElasticJobScan(basePackages = FIXTURE_PACKAGE + "missing")
    static class MissingPlaceholderJobScanConfiguration {
    }
}
