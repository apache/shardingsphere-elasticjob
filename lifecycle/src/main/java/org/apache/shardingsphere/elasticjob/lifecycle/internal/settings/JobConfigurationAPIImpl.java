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
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.JobErrorHandlerFactory;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.dependency.DependencyService;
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
        // Building the job configuration checks cron against fixedRateMillis and the names of upstream jobs, then validation checks the cycles among the jobs
        // and the sharding total counts in item mode against the stored upstream jobs.
        DependencyService.validate(regCenter, jobConfig.toJobConfiguration());
        JobConfigurationPOJO previous = getJobConfiguration(jobConfig.getJobName());
        JobNodePath jobNodePath = new JobNodePath(jobConfig.getJobName());
        regCenter.update(jobNodePath.getConfigNodePath(), YamlEngine.marshal(jobConfig));
        // The upstream jobs which the job no longer depends on are removed from its marker now, so that adding them back later is a new registration, which renews the
        // consumed rounds. The configuration is updated first, so that the job is not registered with them again.
        if (null != previous && null != previous.getDependsOn()) {
            List<String> removed = previous.getDependsOn().stream().filter(each -> null == jobConfig.getDependsOn() || !jobConfig.getDependsOn().contains(each))
                    .collect(Collectors.toList());
            if (!removed.isEmpty()) {
                new DependencyService(regCenter, jobConfig.getJobName()).unregisterFromUpstreamJobs(removed);
            }
        }
    }
    
    @Override
    public void removeJobConfiguration(final String jobName) {
        JobConfigurationPOJO jobConfig = getJobConfiguration(jobName);
        regCenter.remove("/" + jobName);
        if (null != jobConfig && null != jobConfig.getDependsOn() && !jobConfig.getDependsOn().isEmpty()) {
            // Removed from the downstream jobs of its upstream jobs after its data, so that they do not keep the marker of a job which no longer exists, and a listener
            // of an upstream job does not register the job again while its data exists.
            new DependencyService(regCenter, jobName).unregisterFromUpstreamJobs(jobConfig.getDependsOn());
        }
    }
}
