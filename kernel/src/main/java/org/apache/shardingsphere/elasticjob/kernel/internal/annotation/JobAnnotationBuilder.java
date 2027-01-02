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

package org.apache.shardingsphere.elasticjob.kernel.internal.annotation;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.apache.shardingsphere.elasticjob.annotation.ElasticJobProp;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobExtraConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobExtraConfigurationFactory;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;

import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * Job Builder from @ElasticJobConfiguration.
 */
public final class JobAnnotationBuilder {
    
    /**
     * Generate job configuration from @ElasticJobConfiguration.
     * 
     * @param type The job of @ElasticJobConfiguration annotation class
     * @return job configuration
     */
    public static JobConfiguration generateJobConfiguration(final Class<?> type) {
        return generateJobConfiguration(type, UnaryOperator.identity());
    }
    
    /**
     * Generate job configuration from @ElasticJobConfiguration, resolving the {@code String} attributes with the given resolver.
     *
     * <p>
     * The resolver is applied to {@code cron}, {@code timeZone}, {@code shardingItemParameters}, {@code jobParameter}, {@code jobShardingStrategyType},
     * {@code jobExecutorThreadPoolSizeProviderType}, {@code jobErrorHandlerType}, each element of {@code jobListenerTypes} and {@code dependsOn},
     * {@code description}, {@code label} and the {@code value} of each {@code @ElasticJobProp}.
     * It is not applied to {@code jobName}, which is a bean name used at scan time.
     * </p>
     *
     * @param type The job of @ElasticJobConfiguration annotation class
     * @param embeddedValueResolver resolver of embedded values, such as the {@code ${...}} placeholders of Spring
     * @return job configuration
     */
    public static JobConfiguration generateJobConfiguration(final Class<?> type, final UnaryOperator<String> embeddedValueResolver) {
        ElasticJobConfiguration annotation = findAnnotation(type);
        Preconditions.checkArgument(null != annotation, "@ElasticJobConfiguration not found by class '%s'.", type);
        Preconditions.checkArgument(!Strings.isNullOrEmpty(annotation.jobName()), "@ElasticJobConfiguration jobName could not be empty by class '%s'.", type);
        String cron = resolve(embeddedValueResolver, annotation.cron());
        String timeZone = resolve(embeddedValueResolver, annotation.timeZone());
        String jobShardingStrategyType = resolve(embeddedValueResolver, annotation.jobShardingStrategyType());
        String jobExecutorThreadPoolSizeProviderType = resolve(embeddedValueResolver, annotation.jobExecutorThreadPoolSizeProviderType());
        String jobErrorHandlerType = resolve(embeddedValueResolver, annotation.jobErrorHandlerType());
        String label = resolve(embeddedValueResolver, annotation.label());
        JobConfiguration.Builder jobConfigurationBuilder = JobConfiguration.newBuilder(annotation.jobName(), annotation.shardingTotalCount())
                .shardingItemParameters(resolve(embeddedValueResolver, annotation.shardingItemParameters()))
                .cron(Strings.isNullOrEmpty(cron) ? null : cron)
                .timeZone(Strings.isNullOrEmpty(timeZone) ? null : timeZone)
                .fixedRateMillis(annotation.fixedRateMillis())
                .jobParameter(resolve(embeddedValueResolver, annotation.jobParameter()))
                .monitorExecution(annotation.monitorExecution())
                .failover(annotation.failover())
                .misfire(annotation.misfire())
                .maxTimeDiffSeconds(annotation.maxTimeDiffSeconds())
                .reconcileIntervalMinutes(annotation.reconcileIntervalMinutes())
                .jobShardingStrategyType(Strings.isNullOrEmpty(jobShardingStrategyType) ? null : jobShardingStrategyType)
                .jobExecutorThreadPoolSizeProviderType(Strings.isNullOrEmpty(jobExecutorThreadPoolSizeProviderType) ? null : jobExecutorThreadPoolSizeProviderType)
                .jobErrorHandlerType(Strings.isNullOrEmpty(jobErrorHandlerType) ? null : jobErrorHandlerType)
                .jobListenerTypes(resolve(embeddedValueResolver, annotation.jobListenerTypes()))
                .description(resolve(embeddedValueResolver, annotation.description()))
                .disabled(annotation.disabled())
                .overwrite(annotation.overwrite())
                .label(Strings.isNullOrEmpty(label) ? null : label)
                .staticSharding(annotation.staticSharding())
                .maxWaitMillis(annotation.maxWaitMillis())
                .shutdownAfterLastFire(annotation.shutdownAfterLastFire())
                .executionTimeoutMillis(annotation.executionTimeoutMillis())
                .dependsOn(resolve(embeddedValueResolver, annotation.dependsOn())).dependencyMode(annotation.dependencyMode());
        for (Class<? extends JobExtraConfigurationFactory> clazz : annotation.extraConfigurations()) {
            try {
                Optional<JobExtraConfiguration> jobExtraConfig = clazz.newInstance().getJobExtraConfiguration();
                jobExtraConfig.ifPresent(jobConfigurationBuilder::addExtraConfigurations);
            } catch (IllegalAccessException | InstantiationException exception) {
                throw (JobConfigurationException) new JobConfigurationException("new JobExtraConfigurationFactory instance by class '%s' failure", clazz).initCause(exception);
            }
        }
        for (ElasticJobProp prop : annotation.props()) {
            jobConfigurationBuilder.setProperty(prop.key(), resolve(embeddedValueResolver, prop.value()));
        }
        return jobConfigurationBuilder.build();
    }
    
    private static String resolve(final UnaryOperator<String> embeddedValueResolver, final String value) {
        return null == value ? null : embeddedValueResolver.apply(value);
    }
    
    private static String[] resolve(final UnaryOperator<String> embeddedValueResolver, final String[] values) {
        String[] result = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            result[i] = resolve(embeddedValueResolver, values[i]);
        }
        return result;
    }
    
    private static ElasticJobConfiguration findAnnotation(final Class<?> type) {
        ElasticJobConfiguration result = type.getAnnotation(ElasticJobConfiguration.class);
        if (null != result) {
            return result;
        }
        Class<?> current = type.getSuperclass();
        while (null != current && Object.class != current) {
            result = current.getAnnotation(ElasticJobConfiguration.class);
            if (null != result) {
                return result;
            }
            current = current.getSuperclass();
        }
        return null;
    }
}
