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

import lombok.Getter;
import lombok.Setter;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;

import java.util.Collection;
import java.util.LinkedList;
import java.util.Properties;

/**
 * ElasticJob configuration properties.
 */
@Getter
@Setter
public final class ElasticJobConfigurationProperties {
    
    private Class<? extends ElasticJob> elasticJobClass;
    
    private String elasticJobType;
    
    private String cron;
    
    private String timeZone;
    
    private long fixedRateMillis;
    
    private String jobBootstrapBeanName;
    
    private int shardingTotalCount;
    
    private String shardingItemParameters;
    
    private String jobParameter;
    
    private boolean monitorExecution = true;
    
    private boolean failover;
    
    private boolean misfire = true;
    
    private int maxTimeDiffSeconds = -1;
    
    private int reconcileIntervalMinutes = 10;
    
    private String jobShardingStrategyType;
    
    private String jobExecutorThreadPoolSizeProviderType;
    
    private String jobErrorHandlerType;
    
    private Collection<String> jobListenerTypes = new LinkedList<>();
    
    private String description;
    
    private Properties props = new Properties();
    
    private boolean disabled;
    
    private boolean overwrite;
    
    private String label;
    
    private boolean staticSharding;
    
    private long maxWaitMillis = 60_000L;
    
    private boolean shutdownAfterLastFire;
    
    private long executionTimeoutMillis;
    
    private Collection<String> dependsOn = new LinkedList<>();
    
    private JobDependencyMode dependencyMode = JobDependencyMode.JOB;
    
    /**
     * Convert to job configuration.
     *
     * @param jobName job name
     * @return job configuration
     */
    public JobConfiguration toJobConfiguration(final String jobName) {
        JobConfiguration result = JobConfiguration.newBuilder(jobName, shardingTotalCount)
                .cron(cron).timeZone(timeZone).fixedRateMillis(fixedRateMillis).shardingItemParameters(shardingItemParameters).jobParameter(jobParameter)
                .monitorExecution(monitorExecution).failover(failover).misfire(misfire)
                .maxTimeDiffSeconds(maxTimeDiffSeconds).reconcileIntervalMinutes(reconcileIntervalMinutes)
                .jobShardingStrategyType(jobShardingStrategyType).jobExecutorThreadPoolSizeProviderType(jobExecutorThreadPoolSizeProviderType).jobErrorHandlerType(jobErrorHandlerType)
                .jobListenerTypes(jobListenerTypes.toArray(new String[0])).description(description).disabled(disabled).overwrite(overwrite).label(label).staticSharding(staticSharding)
                .maxWaitMillis(maxWaitMillis).shutdownAfterLastFire(shutdownAfterLastFire).executionTimeoutMillis(executionTimeoutMillis)
                .dependsOn(dependsOn.toArray(new String[0])).dependencyMode(dependencyMode).build();
        props.stringPropertyNames().forEach(each -> result.getProps().setProperty(each, props.getProperty(each)));
        return result;
    }
}
