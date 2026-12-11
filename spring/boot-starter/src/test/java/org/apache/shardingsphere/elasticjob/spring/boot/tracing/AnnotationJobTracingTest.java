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
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spring.boot.job.ElasticJobAutoConfiguration;
import org.apache.shardingsphere.elasticjob.spring.boot.tracing.fixture.OwnTracingConfigurationFactory;
import org.apache.shardingsphere.elasticjob.spring.core.scanner.ElasticJobScan;
import org.apache.shardingsphere.elasticjob.spring.core.scanner.JobConfigurationCustomizer;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.stream.Collectors;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Verifies that the jobs defined by {@code @ElasticJobConfiguration} get the tracing configuration in the same way as the jobs configured by {@code elasticjob.jobs}.
 */
class AnnotationJobTracingTest {
    
    private static final String FOO_JOB = "annotationTracingFoo";
    
    private static final String BAR_JOB = "annotationTracingBar";
    
    private static final String OVERWRITE_JOB = "annotationTracingOverwrite";
    
    private static final String OWN_TRACING_JOB = "annotationTracingOwn";
    
    private static final String YAML_JOB = "yamlTracingJob";
    
    private static final String YAML_JOB_BOOTSTRAP = YAML_JOB + "ScheduleJobBootstrap";
    
    @Test
    void assertAnnotationJobsAreTraced() {
        createContextRunner("annotation-job-tracing-all").run(context -> {
            TracingConfiguration<?> tracingConfig = context.getBean(TracingConfiguration.class);
            assertTracingConfiguration(context, FOO_JOB, tracingConfig);
            assertTracingConfiguration(context, BAR_JOB, tracingConfig);
            assertTracingConfiguration(context, OVERWRITE_JOB, tracingConfig);
        });
    }
    
    @Test
    void assertExcludedAnnotationJobIsNotTraced() {
        createContextRunner("annotation-job-tracing-exclude", "elasticjob.tracing.exclude-job-names=" + FOO_JOB).run(context -> {
            assertThat(getTracingConfigurations(context, FOO_JOB).size(), is(0));
            assertThat(getTracingConfigurations(context, BAR_JOB).size(), is(1));
            assertThat(getTracingConfigurations(context, OVERWRITE_JOB).size(), is(1));
        });
    }
    
    @Test
    void assertAnnotationJobNotIncludedIsNotTraced() {
        createContextRunner("annotation-job-tracing-include", "elasticjob.tracing.include-job-names=" + FOO_JOB).run(context -> {
            assertThat(getTracingConfigurations(context, FOO_JOB).size(), is(1));
            assertThat(getTracingConfigurations(context, BAR_JOB).size(), is(0));
            assertThat(getTracingConfigurations(context, OVERWRITE_JOB).size(), is(0));
        });
    }
    
    @Test
    void assertIncludeAndExcludeJobNamesApplyToAnnotationJobsAndYamlJobsInTheSameWay() {
        createContextRunner("annotation-job-tracing-with-yaml-excluded", "elasticjob.tracing.exclude-job-names=" + FOO_JOB + "," + YAML_JOB)
                .withUserConfiguration(YamlJobConfiguration.class).withPropertyValues(getYamlJobProperties()).run(context -> {
                    assertThat(getTracingConfigurations(context, FOO_JOB).size(), is(0));
                    assertThat(getTracingConfigurations(context, BAR_JOB).size(), is(1));
                    assertThat(getTracingConfigurations(context, YAML_JOB_BOOTSTRAP).size(), is(0));
                });
        createContextRunner("annotation-job-tracing-with-yaml-traced").withUserConfiguration(YamlJobConfiguration.class).withPropertyValues(getYamlJobProperties()).run(context -> {
            assertThat(getTracingConfigurations(context, FOO_JOB).size(), is(1));
            assertThat(getTracingConfigurations(context, BAR_JOB).size(), is(1));
            assertThat(getTracingConfigurations(context, YAML_JOB_BOOTSTRAP).size(), is(1));
        });
    }
    
    @Test
    void assertTracingConfigurationOfAnnotationIsNotDuplicated() {
        createContextRunner("annotation-job-tracing-own").run(context -> {
            List<TracingConfiguration<?>> actual = getTracingConfigurations(context, OWN_TRACING_JOB);
            assertThat(actual.size(), is(1));
            assertThat(actual.get(0), not(sameInstance(context.getBean(TracingConfiguration.class))));
            Object storage = actual.get(0).getTracingStorageConfiguration().getStorage();
            assertInstanceOf(HikariDataSource.class, storage);
            assertThat(((HikariDataSource) storage).getJdbcUrl(), is(OwnTracingConfigurationFactory.JDBC_URL));
        });
    }
    
    @Test
    void assertTracingConfigurationIsNotAddedWithoutTracingConfigurationBean() {
        createBaseContextRunner("annotation-job-tracing-disabled").run(context -> {
            assertThat(context.getBeansOfType(TracingConfiguration.class).size(), is(0));
            assertThat(getTracingConfigurations(context, FOO_JOB).size(), is(0));
            assertThat(getTracingConfigurations(context, BAR_JOB).size(), is(0));
            assertThat(getTracingConfigurations(context, OVERWRITE_JOB).size(), is(0));
            assertThat(getTracingConfigurations(context, OWN_TRACING_JOB).size(), is(1));
        });
    }
    
    @Test
    void assertIncludeAndExcludeJobNamesAreMutuallyExclusive() {
        createContextRunner("annotation-job-tracing-mutually-exclusive", "elasticjob.tracing.include-job-names=" + FOO_JOB, "elasticjob.tracing.exclude-job-names=" + BAR_JOB).run(context -> {
            Throwable actual = context.getStartupFailure();
            assertNotNull(actual);
            while (null != actual.getCause()) {
                actual = actual.getCause();
            }
            assertThat(actual.getMessage(), containsString("[tracing.includeJobNames] and [tracing.excludeJobNames] are mutually exclusive."));
        });
    }
    
    @Test
    void assertJobConfigurationCustomizerOfApplicationIsAppliedToAnnotationJobs() {
        createContextRunner("annotation-job-tracing-customizer").withUserConfiguration(PropsCustomizerConfiguration.class).run(context -> {
            for (String each : new String[]{FOO_JOB, BAR_JOB, OVERWRITE_JOB, OWN_TRACING_JOB}) {
                assertThat(getJobConfiguration(context, each).getProps().getProperty("customized.job"), is(each));
            }
            assertThat(getTracingConfigurations(context, FOO_JOB).size(), is(1));
        });
    }
    
    @Test
    void assertTracingConfigurationInRegistryCenterIsUsedWhenJobIsNotOverwritten() {
        String namespace = "annotation-job-tracing-registry-center";
        createBaseContextRunner(namespace).run(context -> assertThat(getTracingConfigurations(context, FOO_JOB).size(), is(0)));
        createContextRunner(namespace).run(context -> {
            assertThat(getTracingConfigurations(context, FOO_JOB).size(), is(0));
            assertThat(getTracingConfigurations(context, BAR_JOB).size(), is(0));
            assertThat(getTracingConfigurations(context, OVERWRITE_JOB).size(), is(1));
        });
    }
    
    private ApplicationContextRunner createBaseContextRunner(final String namespace) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ElasticJobAutoConfiguration.class))
                .withUserConfiguration(AnnotationJobScanConfiguration.class)
                .withPropertyValues("elasticjob.reg-center.type=memory", "elasticjob.reg-center.namespace=" + namespace);
    }
    
    private ApplicationContextRunner createContextRunner(final String namespace, final String... propertyValues) {
        return createBaseContextRunner(namespace)
                .withPropertyValues(
                        "elasticjob.tracing.type=RDB",
                        "elasticjob.tracing.data-source.url=jdbc:h2:mem:annotation_job_tracing;DB_CLOSE_DELAY=-1",
                        "elasticjob.tracing.data-source.username=sa",
                        "elasticjob.tracing.data-source.password=password",
                        "elasticjob.tracing.data-source.driver-class-name=org.h2.Driver")
                .withPropertyValues(propertyValues);
    }
    
    private String[] getYamlJobProperties() {
        return new String[]{
                "elasticjob.jobs." + YAML_JOB + ".elasticJobClass=" + YamlJob.class.getName(),
                "elasticjob.jobs." + YAML_JOB + ".cron=0 0 0 1 1 ?",
                "elasticjob.jobs." + YAML_JOB + ".shardingTotalCount=1"};
    }
    
    private void assertTracingConfiguration(final ApplicationContext context, final String bootstrapBeanName, final TracingConfiguration<?> expected) {
        List<TracingConfiguration<?>> actual = getTracingConfigurations(context, bootstrapBeanName);
        assertThat(actual.size(), is(1));
        assertThat(actual.get(0), sameInstance(expected));
    }
    
    private List<TracingConfiguration<?>> getTracingConfigurations(final ApplicationContext context, final String bootstrapBeanName) {
        return getJobConfiguration(context, bootstrapBeanName).getExtraConfigurations().stream()
                .filter(TracingConfiguration.class::isInstance).map(each -> (TracingConfiguration<?>) each).collect(Collectors.toList());
    }
    
    private JobConfiguration getJobConfiguration(final ApplicationContext context, final String bootstrapBeanName) {
        ScheduleJobBootstrap jobBootstrap = context.getBean(bootstrapBeanName, ScheduleJobBootstrap.class);
        return ((JobScheduler) ReflectionUtils.getFieldValue(jobBootstrap, "jobScheduler")).getJobConfig();
    }
    
    @Configuration(proxyBeanMethods = false)
    @ElasticJobScan(basePackages = "org.apache.shardingsphere.elasticjob.spring.boot.tracing.fixture")
    static class AnnotationJobScanConfiguration {
    }
    
    @Configuration(proxyBeanMethods = false)
    static class YamlJobConfiguration {
        
        @Bean
        YamlJob yamlJob() {
            return new YamlJob();
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class PropsCustomizerConfiguration {
        
        @Bean
        JobConfigurationCustomizer propsCustomizer() {
            return jobConfig -> jobConfig.getProps().setProperty("customized.job", jobConfig.getJobName());
        }
    }
    
    public static final class YamlJob implements SimpleJob {
        
        @Override
        public void execute(final ShardingContext shardingContext) {
        }
    }
}
