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

import com.google.common.base.Preconditions;
import org.apache.commons.lang3.StringUtils;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.JobErrorHandlerFactory;
import org.apache.shardingsphere.elasticjob.kernel.executor.threadpool.JobExecutorThreadPoolSizeProvider;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionEnvironmentException;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.strategy.JobShardingStrategy;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.kernel.infra.time.TimeService;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.dependency.DependencyService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingItemParameters;

import java.util.Optional;
import java.util.stream.Stream;

/**
 * Configuration service.
 */
public final class ConfigurationService {
    
    private static final String LAMBDA_CHARACTERISTICS = "$$Lambda";
    
    private final TimeService timeService;
    
    private final CoordinatorRegistryCenter regCenter;
    
    private final JobNodeStorage jobNodeStorage;
    
    public ConfigurationService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.regCenter = regCenter;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        timeService = new TimeService();
    }
    
    /**
     * Load job configuration.
     * 
     * @param fromCache load from cache or not
     * @return job configuration
     */
    public JobConfiguration load(final boolean fromCache) {
        String result;
        if (fromCache) {
            result = jobNodeStorage.getJobNodeData(ConfigurationNode.ROOT);
            if (null == result) {
                result = jobNodeStorage.getJobNodeDataDirectly(ConfigurationNode.ROOT);
            }
        } else {
            result = jobNodeStorage.getJobNodeDataDirectly(ConfigurationNode.ROOT);
        }
        if (result != null) {
            return YamlEngine.unmarshal(result, JobConfigurationPOJO.class).toJobConfiguration();
        } else {
            throw new JobConfigurationException("JobConfiguration was not found. It maybe has been removed or has not been configured correctly.");
        }
    }
    
    /**
     * Find job configuration from registry center directly, without throwing when there is none.
     *
     * <p>
     * Unlike {@link #load(boolean)}, the configuration is absent rather than thrown when the registry center has no data for the job, which a disconnected
     * registry center reports too.
     * </p>
     *
     * @return job configuration, absent if the registry center has no data for it
     */
    public Optional<JobConfiguration> findDirectly() {
        String result = jobNodeStorage.getJobNodeDataDirectly(ConfigurationNode.ROOT);
        return null == result ? Optional.empty() : Optional.of(YamlEngine.unmarshal(result, JobConfigurationPOJO.class).toJobConfiguration());
    }
    
    /**
     * Set up job configuration.
     * 
     * @param jobClassName job class name
     * @param jobConfig job configuration to be updated
     * @return accepted job configuration
     */
    public JobConfiguration setUpJobConfiguration(final String jobClassName, final JobConfiguration jobConfig) {
        return setUpJobConfiguration(jobClassName, jobConfig, () -> {
        });
    }
    
    /**
     * Set up job configuration, with a check which only runs if the job configuration is going to be stored.
     * 
     * @param jobClassName job class name
     * @param jobConfig job configuration to be updated
     * @param checkBeforeStore check of the job configuration, which throws to keep it from being stored
     * @return accepted job configuration
     */
    public JobConfiguration setUpJobConfiguration(final String jobClassName, final JobConfiguration jobConfig, final Runnable checkBeforeStore) {
        checkConflictJob(jobClassName, jobConfig);
        if (!jobNodeStorage.isJobNodeExisted(ConfigurationNode.ROOT) || jobConfig.isOverwrite()) {
            // An unknown sharding strategy type would fail the sharding of every instance, so it is looked up before it is stored.
            TypedSPILoader.getService(JobShardingStrategy.class, jobConfig.getJobShardingStrategyType());
            // Every instance reads the stored job configuration, so an unknown thread pool size provider type would keep all of them from starting.
            TypedSPILoader.getService(JobExecutorThreadPoolSizeProvider.class, jobConfig.getJobExecutorThreadPoolSizeProviderType());
            checkBeforeStore.run();
            checkNamesWithSlash(regCenter, jobConfig);
            // Reject invalid job error handler types before they are stored, as every instance reads the stored job configuration.
            JobErrorHandlerFactory.parseTypes(jobConfig.getJobErrorHandlerType());
            JobScheduleValidator.validate(jobConfig);
            // Sharding item parameters which cannot be parsed would keep every execution from running.
            new ShardingItemParameters(jobConfig.getShardingItemParameters());
            // Dependencies are validated where the configuration is stored, so that the configuration which is used is the one validated, even if it is not overwritten.
            DependencyService.validate(regCenter, jobConfig);
            String previousConfig = jobNodeStorage.getJobNodeDataDirectly(ConfigurationNode.ROOT);
            boolean rootExisted = jobNodeStorage.isJobRootNodeExisted();
            jobNodeStorage.replaceJobNode(ConfigurationNode.ROOT, YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
            try {
                // The configuration is validated again once it is stored, as a job which depends on this one and is set up at the same time may not have been stored
                // when this one was validated. Both jobs may be refused then, which is preferred to a cycle which is accepted.
                DependencyService.validate(regCenter, jobConfig);
            } catch (final JobConfigurationException ex) {
                restoreJobConfiguration(previousConfig, rootExisted);
                throw ex;
            }
            if (StringUtils.isBlank(jobNodeStorage.getJobRootNodeData())) {
                jobNodeStorage.replaceJobRootNode(jobClassName);
            }
            return jobConfig;
        }
        JobConfiguration result = load(false);
        // The root node is missing if the job configuration has been stored without setting the job up, and the job does not run without it.
        if (StringUtils.isBlank(jobNodeStorage.getJobRootNodeData())) {
            jobNodeStorage.replaceJobRootNode(jobClassName);
        }
        return result;
    }
    
    /**
     * Reject a job name, or the name of an upstream job, which contains a slash, unless a job is stored under it already.
     *
     * <p>
     * The data of a job is stored under a node which has its name, so such a name puts the job inside the node of another one.
     * Earlier versions have accepted such names, so a job which is stored under one of them keeps it.
     * </p>
     *
     * @param regCenter registry center
     * @param jobConfig job configuration
     * @throws IllegalArgumentException if no job is stored under a name which contains a slash
     */
    public static void checkNamesWithSlash(final CoordinatorRegistryCenter regCenter, final JobConfiguration jobConfig) {
        Stream.concat(Stream.of(jobConfig.getJobName()), jobConfig.getDependsOn().stream()).filter(each -> each.indexOf('/') >= 0)
                .forEach(each -> Preconditions.checkArgument(regCenter.isExisted(new JobNodePath(each).getConfigNodePath()), "Job name can not contain '/', but was '%s'.", each));
    }
    
    // The configuration which was stored before is restored, or the one which was written is removed with the root node it has created.
    private void restoreJobConfiguration(final String previousConfig, final boolean rootExisted) {
        if (null != previousConfig) {
            jobNodeStorage.replaceJobNode(ConfigurationNode.ROOT, previousConfig);
        } else if (rootExisted) {
            jobNodeStorage.removeJobNode(ConfigurationNode.ROOT);
        } else {
            jobNodeStorage.removeJobRootNode();
        }
    }
    
    private void checkConflictJob(final String newJobClassName, final JobConfiguration jobConfig) {
        if (!jobNodeStorage.isJobRootNodeExisted()) {
            return;
        }
        String originalJobClassName = jobNodeStorage.getJobRootNodeData();
        if (StringUtils.isNotBlank(originalJobClassName) && !isSameJobClassName(originalJobClassName, newJobClassName)) {
            throw new JobConfigurationException(
                    "Job conflict with register center. The job '%s' in register center's class is '%s', your job class is '%s'", jobConfig.getJobName(), originalJobClassName, newJobClassName);
        }
    }
    
    private boolean isSameJobClassName(final String originalJobClassName, final String newJobClassName) {
        if (originalJobClassName.equals(newJobClassName)) {
            return true;
        }
        if (null == newJobClassName || !newJobClassName.endsWith(LAMBDA_CHARACTERISTICS)) {
            return false;
        }
        // Earlier versions cut a lambda class name after "$$Lambda$", and on JDK 21 or later did not cut the "/0x..." suffix.
        return originalJobClassName.startsWith(newJobClassName + "$") || originalJobClassName.startsWith(newJobClassName + "/");
    }
    
    /**
     * Check max time different seconds tolerable between job server and registry center.
     * 
     * @throws JobExecutionEnvironmentException throe JobExecutionEnvironmentException if exceed max time different seconds
     */
    public void checkMaxTimeDiffSecondsTolerable() throws JobExecutionEnvironmentException {
        int maxTimeDiffSeconds = load(true).getMaxTimeDiffSeconds();
        if (0 > maxTimeDiffSeconds) {
            return;
        }
        long timeDiff = Math.abs(timeService.getCurrentMillis() - jobNodeStorage.getRegistryCenterTime());
        if (timeDiff > maxTimeDiffSeconds * 1000L) {
            throw new JobExecutionEnvironmentException(
                    "Time different between job server and register center exceed '%s' seconds, max time different is '%s' seconds.", timeDiff / 1000, maxTimeDiffSeconds);
        }
    }
}
