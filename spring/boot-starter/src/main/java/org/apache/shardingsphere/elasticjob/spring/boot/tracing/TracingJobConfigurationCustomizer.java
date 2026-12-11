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

import com.google.common.base.Preconditions;
import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.spring.core.scanner.JobConfigurationCustomizer;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;

import java.util.Map;
import java.util.Optional;

/**
 * Job configuration customizer that adds the {@link TracingConfiguration} bean to jobs.
 *
 * <p>
 * It is shared by the jobs configured by {@code elasticjob.jobs} and the jobs defined by {@code @ElasticJobConfiguration}.
 * If {@code elasticjob.tracing.includeJobNames} is not empty, only the listed jobs are traced.
 * The jobs listed in {@code elasticjob.tracing.excludeJobNames} are not traced.
 * A job that already has a tracing configuration, for example from the extra configurations of its annotation, keeps it.
 * </p>
 */
@RequiredArgsConstructor
public final class TracingJobConfigurationCustomizer implements JobConfigurationCustomizer, SmartInitializingSingleton {
    
    private final ListableBeanFactory beanFactory;
    
    private final TracingProperties tracingProperties;
    
    @Override
    public void afterSingletonsInstantiated() {
        // Fail fast if there is more than one tracing configuration bean, even if no job is customized.
        findTracingConfiguration();
    }
    
    @Override
    public void customize(final JobConfiguration jobConfig) {
        Optional<TracingConfiguration<?>> tracingConfig = findTracingConfiguration();
        if (!tracingConfig.isPresent()) {
            return;
        }
        Preconditions.checkArgument(tracingProperties.getIncludeJobNames().isEmpty() || tracingProperties.getExcludeJobNames().isEmpty(),
                "[tracing.includeJobNames] and [tracing.excludeJobNames] are mutually exclusive.");
        if (isTraced(jobConfig.getJobName()) && !hasTracingConfiguration(jobConfig)) {
            jobConfig.getExtraConfigurations().add(tracingConfig.get());
        }
    }
    
    @SuppressWarnings("rawtypes")
    private Optional<TracingConfiguration<?>> findTracingConfiguration() {
        Map<String, TracingConfiguration> tracingConfigurationBeans = beanFactory.getBeansOfType(TracingConfiguration.class);
        if (tracingConfigurationBeans.size() > 1) {
            throw new BeanCreationException("More than one [" + TracingConfiguration.class.getName() + "] beans found. "
                    + "Keep only one of them, for example by removing the extra bean or by not setting [elasticjob.tracing.type] to RDB.");
        }
        return tracingConfigurationBeans.values().stream().findFirst().map(each -> (TracingConfiguration<?>) each);
    }
    
    private boolean isTraced(final String jobName) {
        return (tracingProperties.getIncludeJobNames().isEmpty() || tracingProperties.getIncludeJobNames().contains(jobName)) && !tracingProperties.getExcludeJobNames().contains(jobName);
    }
    
    private boolean hasTracingConfiguration(final JobConfiguration jobConfig) {
        return jobConfig.getExtraConfigurations().stream().anyMatch(TracingConfiguration.class::isInstance);
    }
}
