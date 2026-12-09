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

import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ElasticJobBootstrapConfigurationFixedRateMillisTest {
    
    @Test
    void assertTypedJobWithFixedRateMillisIsRegisteredAsScheduleJobBootstrap() {
        createContextRunner("typed-fixed-rate-test")
                .withPropertyValues(
                        "elasticjob.jobs.typedFixedRateJob.elastic-job-type=PRINT",
                        "elasticjob.jobs.typedFixedRateJob.fixed-rate-millis=90000",
                        "elasticjob.jobs.typedFixedRateJob.sharding-total-count=1",
                        "elasticjob.jobs.typedFixedRateJob.props.print.content=fixed rate")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    ScheduleJobBootstrap actual = context.getBean("typedFixedRateJobScheduleJobBootstrap", ScheduleJobBootstrap.class);
                    assertEquals(90_000L, ((JobScheduler) ReflectionUtils.getFieldValue(actual, "jobScheduler")).getJobConfig().getFixedRateMillis());
                    assertTrue(context.getBeansOfType(OneOffJobBootstrap.class).isEmpty());
                });
    }
    
    @Test
    void assertJobWithFixedRateMillisAndBootstrapBeanNameIsRegisteredWithTheBeanName() {
        createContextRunner("named-fixed-rate-test")
                .withPropertyValues(
                        "elasticjob.jobs.namedFixedRateJob.elastic-job-type=PRINT",
                        "elasticjob.jobs.namedFixedRateJob.fixed-rate-millis=500",
                        "elasticjob.jobs.namedFixedRateJob.job-bootstrap-bean-name=namedFixedRateBootstrap",
                        "elasticjob.jobs.namedFixedRateJob.sharding-total-count=1",
                        "elasticjob.jobs.namedFixedRateJob.props.print.content=fixed rate")
                .run(context -> {
                    assertNotNull(context.getBean("namedFixedRateBootstrap", ScheduleJobBootstrap.class));
                    assertTrue(context.getBeansOfType(OneOffJobBootstrap.class).isEmpty());
                });
    }
    
    @Test
    void assertJobWithoutCronAndFixedRateMillisIsRegisteredAsOneOffJobBootstrap() {
        createContextRunner("one-off-test")
                .withPropertyValues(
                        "elasticjob.jobs.oneOffJob.elastic-job-type=PRINT",
                        "elasticjob.jobs.oneOffJob.job-bootstrap-bean-name=oneOffBootstrap",
                        "elasticjob.jobs.oneOffJob.sharding-total-count=1",
                        "elasticjob.jobs.oneOffJob.props.print.content=one off")
                .run(context -> {
                    OneOffJobBootstrap actual = context.getBean("oneOffBootstrap", OneOffJobBootstrap.class);
                    assertTrue(context.getBeansOfType(ScheduleJobBootstrap.class).isEmpty());
                    actual.shutdown();
                });
    }
    
    @Test
    void assertJobWithoutCronAndFixedRateMillisRequiresBootstrapBeanName() {
        createContextRunner("one-off-without-bean-name-test")
                .withPropertyValues(
                        "elasticjob.jobs.oneOffJobWithoutBeanName.elastic-job-type=PRINT",
                        "elasticjob.jobs.oneOffJobWithoutBeanName.sharding-total-count=1",
                        "elasticjob.jobs.oneOffJobWithoutBeanName.props.print.content=one off")
                .run(context -> {
                    assertNotNull(context.getStartupFailure());
                    assertThat(rootMessage(context.getStartupFailure()), containsString("jobBootstrapBeanName"));
                });
    }
    
    @Test
    void assertJobWithCronAndFixedRateMillisFailsToStart() {
        createContextRunner("cron-and-fixed-rate-test")
                .withPropertyValues(
                        "elasticjob.jobs.bothJob.elastic-job-type=PRINT",
                        "elasticjob.jobs.bothJob.cron=0/5 * * * * ?",
                        "elasticjob.jobs.bothJob.fixed-rate-millis=500",
                        "elasticjob.jobs.bothJob.sharding-total-count=1",
                        "elasticjob.jobs.bothJob.props.print.content=both")
                .run(context -> {
                    assertNotNull(context.getStartupFailure());
                    assertThat(rootMessage(context.getStartupFailure()), containsString("mutually exclusive"));
                });
    }
    
    private ApplicationContextRunner createContextRunner(final String namespace) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ElasticJobAutoConfiguration.class))
                .withPropertyValues("elasticjob.reg-center.type=memory", "elasticjob.reg-center.namespace=" + namespace);
    }
    
    private String rootMessage(final Throwable throwable) {
        Throwable result = throwable;
        while (null != result.getCause()) {
            result = result.getCause();
        }
        return String.valueOf(result.getMessage());
    }
}
