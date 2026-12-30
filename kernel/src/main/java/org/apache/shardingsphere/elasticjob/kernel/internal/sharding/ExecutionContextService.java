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

package org.apache.shardingsphere.elasticjob.kernel.internal.sharding;

import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.context.TaskContext.MetaInfo;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Execution context service.
 */
@Slf4j
public final class ExecutionContextService {
    
    private final String jobName;
    
    private final JobNodeStorage jobNodeStorage;
    
    private final ConfigurationService configService;
    
    public ExecutionContextService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        configService = new ConfigurationService(regCenter, jobName);
    }
    
    /**
     * Get job sharding context.
     * 
     * @param shardingItems sharding items
     * @return job sharding context
     */
    public ShardingContexts getJobShardingContext(final List<Integer> shardingItems) {
        return getJobShardingContext(shardingItems, ExecutionType.READY);
    }
    
    /**
     * Get job sharding context.
     * 
     * @param shardingItems sharding items
     * @param executionType execution type
     * @return job sharding context
     */
    public ShardingContexts getJobShardingContext(final List<Integer> shardingItems, final ExecutionType executionType) {
        JobConfiguration jobConfig = configService.load(false);
        removeRunningIfMonitorExecution(jobConfig.isMonitorExecution(), shardingItems);
        ShardingContexts result;
        if (shardingItems.isEmpty()) {
            result = new ShardingContexts(buildTaskId(jobConfig, shardingItems, executionType), jobConfig.getJobName(), jobConfig.getShardingTotalCount(),
                    jobConfig.getJobParameter(), Collections.emptyMap());
        } else {
            Map<Integer, String> shardingItemParameterMap = parseShardingItemParameters(jobConfig);
            result = new ShardingContexts(buildTaskId(jobConfig, shardingItems, executionType), jobConfig.getJobName(), jobConfig.getShardingTotalCount(),
                    jobConfig.getJobParameter(), getAssignedShardingItemParameterMap(shardingItems, shardingItemParameterMap));
        }
        result.setFencingTokens(readFencingTokens(shardingItems));
        return result;
    }
    
    // A trigger takes a JobConfigurationException as the removal of the job and ignores it, so a stored value which cannot be parsed is logged here.
    private Map<Integer, String> parseShardingItemParameters(final JobConfiguration jobConfig) {
        try {
            return new ShardingItemParameters(jobConfig.getShardingItemParameters()).getMap();
        } catch (final JobConfigurationException ex) {
            log.error("Job '{}' cannot run: {}", jobConfig.getJobName(), ex.getMessage());
            throw ex;
        }
    }
    
    // The token of a sharding item is read from its fence, which holds the token together with the job instance of the assignment, as the assignment writes them in one step.
    // The token of the job is not read, as it is increased before the assignment is written, so an execution which read it in between would carry the token of an assignment
    // which does not have its sharding item yet.
    private Map<Integer, Long> readFencingTokens(final List<Integer> shardingItems) {
        Map<Integer, Long> result = new HashMap<>(shardingItems.size(), 1);
        for (int each : shardingItems) {
            result.put(each, ItemFence.read(jobNodeStorage, each).getFencingToken());
        }
        return result;
    }
    
    private String buildTaskId(final JobConfiguration jobConfig, final List<Integer> shardingItems, final ExecutionType executionType) {
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        String shardingItemsString = MetaInfo.formatShardingItems(shardingItems);
        String jobInstanceId = null == jobInstance || null == jobInstance.getJobInstanceId() ? "127.0.0.1@-@1" : jobInstance.getJobInstanceId();
        return String.join("@-@", jobConfig.getJobName(), shardingItemsString, executionType.name(), jobInstanceId);
    }
    
    private void removeRunningIfMonitorExecution(final boolean monitorExecution, final List<Integer> shardingItems) {
        if (!monitorExecution) {
            return;
        }
        List<Integer> runningShardingItems = new ArrayList<>(shardingItems.size());
        for (int each : shardingItems) {
            if (isRunning(each)) {
                runningShardingItems.add(each);
            }
        }
        shardingItems.removeAll(runningShardingItems);
    }
    
    private boolean isRunning(final int shardingItem) {
        return jobNodeStorage.isJobNodeExisted(ShardingNode.getRunningNode(shardingItem));
    }
    
    private Map<Integer, String> getAssignedShardingItemParameterMap(final List<Integer> shardingItems, final Map<Integer, String> shardingItemParameterMap) {
        Map<Integer, String> result = new HashMap<>(shardingItems.size(), 1);
        for (int each : shardingItems) {
            result.put(each, shardingItemParameterMap.get(each));
        }
        return result;
    }
}
