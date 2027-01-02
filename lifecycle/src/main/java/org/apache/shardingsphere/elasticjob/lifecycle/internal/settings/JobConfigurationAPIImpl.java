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

package org.apache.shardingsphere.elasticjob.lifecycle.internal.settings;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.JobErrorHandlerFactory;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobScheduleValidator;
import org.apache.shardingsphere.elasticjob.kernel.internal.dependency.DependencyService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingItemParameters;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.lifecycle.api.JobConfigurationAPI;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Job Configuration API implementation class.
 */
@RequiredArgsConstructor
@Slf4j
public final class JobConfigurationAPIImpl implements JobConfigurationAPI {
    
    private final CoordinatorRegistryCenter regCenter;
    
    @Override
    public JobConfigurationPOJO getJobConfiguration(final String jobName) {
        String yamlContent = regCenter.getDirectly(new JobNodePath(jobName).getConfigNodePath());
        if (null == yamlContent) {
            return null;
        }
        return YamlEngine.unmarshal(yamlContent, JobConfigurationPOJO.class);
    }
    
    @Override
    public void updateJobConfiguration(final JobConfigurationPOJO jobConfig) {
        Preconditions.checkArgument(!Strings.isNullOrEmpty(jobConfig.getJobName()), "jobName can not be empty.");
        Preconditions.checkArgument(jobConfig.getShardingTotalCount() > 0, "shardingTotalCount should larger than zero.");
        Long executionTimeoutMillis = jobConfig.getExecutionTimeoutMillis();
        Preconditions.checkArgument(null == executionTimeoutMillis || executionTimeoutMillis >= 0L, "executionTimeoutMillis can not be negative.");
        // 0 means no timeout, leave it out of the YAML like the job instances do, so that versions which do not know the field can read the configuration.
        if (Long.valueOf(0L).equals(executionTimeoutMillis)) {
            jobConfig.setExecutionTimeoutMillis(null);
        }
        long fixedRateMillis = null == jobConfig.getFixedRateMillis() ? 0L : jobConfig.getFixedRateMillis();
        Preconditions.checkArgument(fixedRateMillis >= 0, "fixedRateMillis should not be negative, but was %s.", fixedRateMillis);
        Preconditions.checkArgument(0 == fixedRateMillis || Strings.isNullOrEmpty(jobConfig.getCron()),
                "cron and fixedRateMillis are mutually exclusive, but cron was '%s' and fixedRateMillis was %s.", jobConfig.getCron(), fixedRateMillis);
        // Like the job instances do, leave out the dependency fields of a job without upstream jobs, so that versions which do not know them can read the configuration.
        if (null == jobConfig.getDependsOn() || jobConfig.getDependsOn().isEmpty()) {
            jobConfig.setDependsOn(null);
            jobConfig.setDependencyMode(null);
        }
        // Rejects a job error handler type listed more than once, which would stop every instance of the job from executing. It is checked before the registry center
        // is read, so that an invalid configuration is rejected without any access to it.
        JobErrorHandlerFactory.parseTypes(jobConfig.getJobErrorHandlerType());
        JobScheduleValidator.validate(jobConfig.toJobConfiguration());
        new ShardingItemParameters(jobConfig.getShardingItemParameters());
        // Building the job configuration checks cron against fixedRateMillis and the names of upstream jobs, then validation checks the cycles among the jobs
        // and the sharding total counts in item mode against the stored upstream jobs.
        DependencyService.validate(regCenter, jobConfig.toJobConfiguration());
        ConfigurationService.checkNamesWithSlash(regCenter, jobConfig.toJobConfiguration());
        JobConfigurationPOJO previous = getReadableJobConfiguration(jobConfig.getJobName());
        JobNodePath jobNodePath = new JobNodePath(jobConfig.getJobName());
        String previousYamlContent = regCenter.getDirectly(jobNodePath.getConfigNodePath());
        boolean rootExisted = regCenter.isExisted("/" + jobConfig.getJobName());
        String yamlContent = YamlEngine.marshal(jobConfig);
        regCenter.update(jobNodePath.getConfigNodePath(), yamlContent);
        try {
            // The stored configuration is validated again, as a job which depends on this one may have been set up at the same time, and both are refused then.
            DependencyService.validate(regCenter, jobConfig.toJobConfiguration());
        } catch (final JobConfigurationException ex) {
            restoreJobConfiguration(jobConfig.getJobName(), previousYamlContent, rootExisted);
            throw ex;
        }
        // The upstream jobs which the job no longer depends on are removed from its marker now, so that adding them back later is a new registration, which renews the
        // consumed rounds. The configuration is updated first, so that the job is not registered with them again. An update which the registry center drops while it
        // is disconnected leaves the stored configuration as it was, so its upstream jobs are kept.
        if (null == previous || null == previous.getDependsOn()) {
            return;
        }
        if (!yamlContent.equals(regCenter.getDirectly(jobNodePath.getConfigNodePath()))) {
            // The registry center drops an update made while it is disconnected, so the stored configuration still depends on the upstream jobs.
            log.warn("Elastic job: the update of job {} is not stored, so it is still registered with its upstream jobs.", jobConfig.getJobName());
            return;
        }
        List<String> removed = previous.getDependsOn().stream().filter(each -> null == jobConfig.getDependsOn() || !jobConfig.getDependsOn().contains(each))
                .collect(Collectors.toList());
        if (!removed.isEmpty()) {
            new DependencyService(regCenter, jobConfig.getJobName()).unregisterFromUpstreamJobs(removed);
        }
    }
    
    // The configuration which was stored before is restored, or the one which was written is removed with the root node it has created.
    private void restoreJobConfiguration(final String jobName, final String previousYamlContent, final boolean rootExisted) {
        String configPath = new JobNodePath(jobName).getConfigNodePath();
        if (null != previousYamlContent) {
            regCenter.update(configPath, previousYamlContent);
        } else if (rootExisted) {
            regCenter.remove(configPath);
        } else {
            regCenter.remove("/" + jobName);
        }
    }
    
    // A stored configuration which cannot be parsed is taken as none, so that it can be replaced, as it could be before the upstream jobs were added to it. A failure
    // of the registry center is thrown, so that the update is not made at all.
    private JobConfigurationPOJO getReadableJobConfiguration(final String jobName) {
        String yamlContent = regCenter.getDirectly(new JobNodePath(jobName).getConfigNodePath());
        if (null == yamlContent) {
            return null;
        }
        try {
            return YamlEngine.unmarshal(yamlContent, JobConfigurationPOJO.class);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Elastic job: the stored configuration of job {} cannot be parsed, so it is replaced without removing the job from its upstream jobs.", jobName, ex);
            return null;
        }
    }
    
    @Override
    public void removeJobConfiguration(final String jobName) {
        // The path of an empty name is the root of the namespace, so removing it would remove every job. The Nacos registry center trims paths, so a blank name is the root too.
        Preconditions.checkArgument(!Strings.isNullOrEmpty(jobName) && !jobName.trim().isEmpty(), "jobName can not be empty.");
        JobConfigurationPOJO jobConfig = getJobConfiguration(jobName);
        // A name with '/' is a node inside another job, unless a job has been stored under it.
        Preconditions.checkArgument(jobName.indexOf('/') < 0 || null != jobConfig, "jobName '%s' contains '/' and no job is stored under it.", jobName);
        regCenter.remove("/" + jobName);
        if (null != jobConfig && null != jobConfig.getDependsOn() && !jobConfig.getDependsOn().isEmpty()) {
            // Removed from the downstream jobs of its upstream jobs after its data, so that they do not keep the marker of a job which no longer exists, and a listener
            // of an upstream job does not register the job again while its data exists.
            new DependencyService(regCenter, jobName).unregisterFromUpstreamJobs(jobConfig.getDependsOn());
        }
    }
}
