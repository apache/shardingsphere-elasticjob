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

package org.apache.shardingsphere.elasticjob.kernel.internal.config;

import lombok.Getter;
import lombok.Setter;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.apache.shardingsphere.elasticjob.api.JobExtraConfiguration;
import org.apache.shardingsphere.elasticjob.spi.yaml.YamlConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.spi.yaml.YamlConfigurationConverter;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedList;
import java.util.Properties;

/**
 * Job configuration POJO.
 */
@Getter
@Setter
public final class JobConfigurationPOJO {
    
    private static final long DEFAULT_MAX_WAIT_MILLIS = 60_000L;
    
    private String jobName;
    
    private String cron;
    
    private String timeZone;
    
    /**
     * Fixed rate in milliseconds, null means not set.
     * 
     * <p>
     * It is nullable on purpose. A null value is omitted from YAML, so the configuration of a job without fixed rate stays readable for the clients which do not know this field.
     * </p>
     */
    private Long fixedRateMillis;
    
    private int shardingTotalCount;
    
    private String shardingItemParameters;
    
    private String jobParameter;
    
    private boolean monitorExecution;
    
    private boolean failover;
    
    private boolean misfire;
    
    private int maxTimeDiffSeconds = -1;
    
    private int reconcileIntervalMinutes;
    
    private String jobShardingStrategyType;
    
    private String jobExecutorThreadPoolSizeProviderType;
    
    private String jobErrorHandlerType;
    
    private Collection<String> jobListenerTypes = new ArrayList<>();
    
    private Collection<YamlConfiguration<JobExtraConfiguration>> jobExtraConfigurations = new LinkedList<>();
    
    private String description;
    
    private Properties props = new Properties();
    
    private boolean disabled;
    
    private boolean overwrite;
    
    private String label;
    
    private boolean staticSharding;
    
    /**
     * Max milliseconds which the wait loops block, {@code null} while it is the default.
     *
     * <p>Nullable so that the default is left out of the YAML stored in the registry center,
     * which keeps the configuration readable by versions that do not know this field.</p>
     */
    private Long maxWaitMillis;
    
    /**
     * Whether to shut down the job after its cron expression has fired for the last time.
     *
     * <p>
     * It is {@code null} instead of {@code false} while unset, so the field is left out of the YAML in the registry center,
     * and the clients and consoles of earlier versions, which do not know the field, can still read the job configuration.
     * </p>
     */
    private Boolean shutdownAfterLastFire;
    
    /**
     * Execution timeout milliseconds, {@code null} when no timeout is set.
     *
     * <p>Nullable so that a job without timeout leaves it out of the YAML stored in the registry center,
     * which keeps the configuration readable by versions that do not know this field.</p>
     */
    private Long executionTimeoutMillis;
    
    /**
     * Names of the upstream jobs, {@code null} when none is set, so that the field is left out of the YAML stored in the registry center,
     * and the clients and consoles of earlier versions, which do not know the field, can still read the job configuration.
     */
    private Collection<String> dependsOn;
    
    /**
     * Dependency mode name, {@code null} unless upstream jobs are set, so that the field is left out of the YAML too.
     */
    private String dependencyMode;
    
    /**
     * Get fixed rate in milliseconds.
     *
     * <p>
     * 0 means not set like in {@link JobConfiguration}, so it is returned as null and left out of the YAML too.
     * </p>
     *
     * @return fixed rate in milliseconds, null if not set
     */
    public Long getFixedRateMillis() {
        return Long.valueOf(0L).equals(fixedRateMillis) ? null : fixedRateMillis;
    }
    
    /**
     * Get max wait milliseconds.
     *
     * @return max wait milliseconds, null if it is the default, so that it is not written to the registry center
     */
    public Long getMaxWaitMillis() {
        return Long.valueOf(DEFAULT_MAX_WAIT_MILLIS).equals(maxWaitMillis) ? null : maxWaitMillis;
    }
    
    /**
     * Convert to job configuration.
     *
     * @return job configuration
     */
    public JobConfiguration toJobConfiguration() {
        JobConfiguration result = JobConfiguration.newBuilder(jobName, shardingTotalCount)
                .cron(cron).timeZone(timeZone).fixedRateMillis(null == fixedRateMillis ? 0L : fixedRateMillis)
                .shardingItemParameters(shardingItemParameters).jobParameter(jobParameter)
                .monitorExecution(monitorExecution).failover(failover).misfire(misfire)
                .maxTimeDiffSeconds(maxTimeDiffSeconds).reconcileIntervalMinutes(reconcileIntervalMinutes)
                .jobShardingStrategyType(jobShardingStrategyType).jobExecutorThreadPoolSizeProviderType(jobExecutorThreadPoolSizeProviderType)
                .jobErrorHandlerType(jobErrorHandlerType).jobListenerTypes(jobListenerTypes.toArray(new String[]{})).description(description)
                .disabled(disabled).overwrite(overwrite).label(label).staticSharding(staticSharding).maxWaitMillis(null == maxWaitMillis ? DEFAULT_MAX_WAIT_MILLIS : maxWaitMillis)
                .shutdownAfterLastFire(Boolean.TRUE.equals(shutdownAfterLastFire))
                .executionTimeoutMillis(null == executionTimeoutMillis ? 0L : executionTimeoutMillis)
                .dependsOn(null == dependsOn ? new String[]{} : dependsOn.toArray(new String[]{}))
                .dependencyMode(null == dependencyMode ? JobDependencyMode.JOB : JobDependencyMode.valueOf(dependencyMode)).build();
        jobExtraConfigurations.stream().map(YamlConfiguration::toConfiguration).forEach(result.getExtraConfigurations()::add);
        for (Object each : props.keySet()) {
            result.getProps().setProperty(each.toString(), props.get(each.toString()).toString());
        }
        return result;
    }
    
    /**
     * Get whether to shut down the job after its cron expression has fired for the last time.
     *
     * @return {@code true} if enabled, otherwise {@code null} even if the option was set to {@code false}, so that it is not written to the registry center
     */
    public Boolean getShutdownAfterLastFire() {
        return Boolean.TRUE.equals(shutdownAfterLastFire) ? Boolean.TRUE : null;
    }
    
    /**
     * Convert from job configuration.
     *
     * @param jobConfig job configuration
     * @return job configuration POJO
     */
    @SuppressWarnings("unchecked")
    public static JobConfigurationPOJO fromJobConfiguration(final JobConfiguration jobConfig) {
        JobConfigurationPOJO result = new JobConfigurationPOJO();
        result.setJobName(jobConfig.getJobName());
        result.setCron(jobConfig.getCron());
        result.setTimeZone(jobConfig.getTimeZone());
        result.setFixedRateMillis(0L == jobConfig.getFixedRateMillis() ? null : jobConfig.getFixedRateMillis());
        result.setShardingTotalCount(jobConfig.getShardingTotalCount());
        result.setShardingItemParameters(jobConfig.getShardingItemParameters());
        result.setJobParameter(jobConfig.getJobParameter());
        result.setMonitorExecution(jobConfig.isMonitorExecution());
        result.setFailover(jobConfig.isFailover());
        result.setMisfire(jobConfig.isMisfire());
        result.setMaxTimeDiffSeconds(jobConfig.getMaxTimeDiffSeconds());
        result.setReconcileIntervalMinutes(jobConfig.getReconcileIntervalMinutes());
        result.setJobShardingStrategyType(jobConfig.getJobShardingStrategyType());
        result.setJobExecutorThreadPoolSizeProviderType(jobConfig.getJobExecutorThreadPoolSizeProviderType());
        result.setJobErrorHandlerType(jobConfig.getJobErrorHandlerType());
        result.setJobListenerTypes(jobConfig.getJobListenerTypes());
        jobConfig.getExtraConfigurations().stream().filter(each -> !(each instanceof TracingConfiguration)
                || null != ((TracingConfiguration<?>) each).getTracingStorageConfiguration()
                        && ((TracingConfiguration<?>) each).getTracingStorageConfiguration().isPersistent())
                .map(each -> TypedSPILoader.getService(YamlConfigurationConverter.class, each.getClass()).convertToYamlConfiguration(each)).forEach(result.getJobExtraConfigurations()::add);
        result.setDescription(jobConfig.getDescription());
        result.setProps(jobConfig.getProps());
        result.setDisabled(jobConfig.isDisabled());
        result.setOverwrite(jobConfig.isOverwrite());
        result.setLabel(jobConfig.getLabel());
        result.setStaticSharding(jobConfig.isStaticSharding());
        result.setMaxWaitMillis(jobConfig.getMaxWaitMillis());
        result.setShutdownAfterLastFire(jobConfig.isShutdownAfterLastFire() ? Boolean.TRUE : null);
        result.setExecutionTimeoutMillis(0L == jobConfig.getExecutionTimeoutMillis() ? null : jobConfig.getExecutionTimeoutMillis());
        result.setDependsOn(jobConfig.isDependent() ? new ArrayList<>(jobConfig.getDependsOn()) : null);
        result.setDependencyMode(jobConfig.isDependent() ? jobConfig.getDependencyMode().name() : null);
        return result;
    }
}
