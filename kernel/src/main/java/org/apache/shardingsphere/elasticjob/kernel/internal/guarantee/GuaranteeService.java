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

package org.apache.shardingsphere.elasticjob.kernel.internal.guarantee;

import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Guarantee service.
 */
public final class GuaranteeService {
    
    private final JobNodeStorage jobNodeStorage;
    
    private final ConfigurationService configService;
    
    public GuaranteeService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        configService = new ConfigurationService(regCenter, jobName);
    }
    
    /**
     * Judge whether job root node is existed, which stays as long as the job is registered.
     *
     * @return job root node is existed or not
     */
    public boolean isJobRootNodeExisted() {
        return jobNodeStorage.isJobRootNodeExisted();
    }
    
    /**
     * Judge whether guarantee root node is existed, which clearing the started or completed info leaves in place.
     * Registry centers which do not create parent nodes never have it.
     *
     * @return guarantee root node is existed or not
     */
    public boolean isGuaranteeRootNodeExisted() {
        return jobNodeStorage.isJobNodeExisted(GuaranteeNode.ROOT);
    }
    
    /**
     * Register start.
     *
     * @param shardingItems to be registered sharding items
     * @return ID of this registration
     */
    public String registerStart(final Collection<Integer> shardingItems) {
        return register(shardingItems, GuaranteeNode::getStartedNode);
    }
    
    private String register(final Collection<Integer> shardingItems, final IntFunction<String> nodeProvider) {
        String result = UUID.randomUUID().toString();
        if (jobNodeStorage.isJobRootNodeExisted()) {
            shardingItems.forEach(each -> jobNodeStorage.fillJobNode(nodeProvider.apply(each), result));
        }
        return result;
    }
    
    /**
     * Judge whether the last started instance has cleared the registration.
     *
     * @param registrationId ID returned by {@link #registerStart(Collection)}
     * @return the registration is cleared by the last started instance or not
     */
    public boolean isStartedRegistrationCleared(final String registrationId) {
        return isRegistrationCleared(GuaranteeNode.STARTED_CLEARED, registrationId);
    }
    
    /**
     * Judge whether the last completed instance has cleared the registration.
     *
     * @param registrationId ID returned by {@link #registerComplete(Collection)}
     * @return the registration is cleared by the last completed instance or not
     */
    public boolean isCompletedRegistrationCleared(final String registrationId) {
        return isRegistrationCleared(GuaranteeNode.COMPLETED_CLEARED, registrationId);
    }
    
    private boolean isRegistrationCleared(final String clearedNode, final String registrationId) {
        String clearedIds = jobNodeStorage.getJobNodeDataDirectly(clearedNode);
        return null != clearedIds && clearedIds.contains(registrationId);
    }
    
    // Record the registrations which are about to be cleared. An instance which has not read its registration back yet finds it here,
    // while a registration whose write was ignored by an unavailable registry center is never recorded.
    // The leader latch of Nacos does not exclude other JVMs, so a part of the registrations may already be cleared here, which must not replace a full record.
    private void recordClearedRegistrations(final IntFunction<String> nodeProvider, final String clearedNode) {
        if (!jobNodeStorage.isJobRootNodeExisted()) {
            return;
        }
        int shardingTotalCount = configService.load(false).getShardingTotalCount();
        List<String> registrationIds = IntStream.range(0, shardingTotalCount).mapToObj(each -> jobNodeStorage.getJobNodeDataDirectly(nodeProvider.apply(each)))
                .filter(Objects::nonNull).collect(Collectors.toList());
        if (shardingTotalCount == registrationIds.size()) {
            jobNodeStorage.fillJobNode(clearedNode, registrationIds.stream().distinct().collect(Collectors.joining(",")));
        }
    }
    
    /**
     * Judge whether current sharding items are all register start success.
     *
     * @param shardingItems current sharding items
     * @return current sharding items are all start success or not
     */
    public boolean isRegisterStartSuccess(final Collection<Integer> shardingItems) {
        for (int each : shardingItems) {
            if (!jobNodeStorage.isJobNodeExisted(GuaranteeNode.getStartedNode(each))) {
                return false;
            }
        }
        return true;
    }
    
    /**
     * Judge whether job's sharding items are all started.
     *
     * @return job's sharding items are all started or not
     */
    public boolean isAllStarted() {
        int startedCount = getStartedCount();
        return 0 < startedCount && configService.load(false).getShardingTotalCount() == startedCount;
    }
    
    /**
     * Get count of sharding items which are registered as started.
     *
     * @return count of sharding items which are registered as started
     */
    public int getStartedCount() {
        return jobNodeStorage.getJobNodeChildrenKeys(GuaranteeNode.STARTED_ROOT).size();
    }
    
    /**
     * Clear all started job's info.
     */
    public void clearAllStartedInfo() {
        jobNodeStorage.removeJobNode(GuaranteeNode.STARTED_ROOT);
    }
    
    /**
     * Register complete.
     *
     * @param shardingItems to be registered sharding items
     * @return ID of this registration
     */
    public String registerComplete(final Collection<Integer> shardingItems) {
        return register(shardingItems, GuaranteeNode::getCompletedNode);
    }
    
    /**
     * Judge whether sharding items are register complete success.
     *
     * @param shardingItems current sharding items
     * @return current sharding items are all complete success or not
     */
    public boolean isRegisterCompleteSuccess(final Collection<Integer> shardingItems) {
        for (int each : shardingItems) {
            if (!jobNodeStorage.isJobNodeExisted(GuaranteeNode.getCompletedNode(each))) {
                return false;
            }
        }
        return true;
    }
    
    /**
     * Judge whether job's sharding items are all completed.
     *
     * @return job's sharding items are all completed or not
     */
    public boolean isAllCompleted() {
        int completedCount = getCompletedCount();
        return 0 < completedCount && configService.load(false).getShardingTotalCount() <= completedCount;
    }
    
    /**
     * Get count of sharding items which are registered as completed.
     *
     * @return count of sharding items which are registered as completed
     */
    public int getCompletedCount() {
        return jobNodeStorage.getJobNodeChildrenKeys(GuaranteeNode.COMPLETED_ROOT).size();
    }
    
    /**
     * Clear all completed job's info.
     */
    public void clearAllCompletedInfo() {
        jobNodeStorage.removeJobNode(GuaranteeNode.COMPLETED_ROOT);
    }
    
    /**
     * Invoke doBeforeJobExecutedAtLastStarted method once after last started.
     *
     * @param listener         AbstractDistributeOnceElasticJobListener instance
     * @param shardingContexts sharding contexts
     */
    public void executeInLeaderForLastStarted(final AbstractDistributeOnceElasticJobListener listener,
                                              final ShardingContexts shardingContexts) {
        jobNodeStorage.executeInLeader(GuaranteeNode.STARTED_LATCH_ROOT,
                new LeaderExecutionCallbackForLastStarted(listener, shardingContexts));
    }
    
    /**
     * Invoke doAfterJobExecutedAtLastCompleted method once after last completed.
     *
     * @param listener         AbstractDistributeOnceElasticJobListener instance
     * @param shardingContexts sharding contexts
     */
    public void executeInLeaderForLastCompleted(final AbstractDistributeOnceElasticJobListener listener,
                                                final ShardingContexts shardingContexts) {
        jobNodeStorage.executeInLeader(GuaranteeNode.COMPLETED_LATCH_ROOT,
                new LeaderExecutionCallbackForLastCompleted(listener, shardingContexts));
    }
    
    /**
     * Inner class for last started callback.
     */
    @RequiredArgsConstructor
    class LeaderExecutionCallbackForLastStarted implements LeaderExecutionCallback {
        
        private final AbstractDistributeOnceElasticJobListener listener;
        
        private final ShardingContexts shardingContexts;
        
        @Override
        public void execute() {
            try {
                if (!isAllStarted()) {
                    return;
                }
                listener.doBeforeJobExecutedAtLastStarted(shardingContexts);
            } finally {
                // The record only helps an instance which has not read its registration back, so failing to write it must not keep the registrations
                try {
                    recordClearedRegistrations(GuaranteeNode::getStartedNode, GuaranteeNode.STARTED_CLEARED);
                } finally {
                    clearAllStartedInfo();
                }
            }
        }
    }
    
    /**
     * Inner class for last completed callback.
     */
    @RequiredArgsConstructor
    class LeaderExecutionCallbackForLastCompleted implements LeaderExecutionCallback {
        
        private final AbstractDistributeOnceElasticJobListener listener;
        
        private final ShardingContexts shardingContexts;
        
        @Override
        public void execute() {
            try {
                if (!isAllCompleted()) {
                    return;
                }
                listener.doAfterJobExecutedAtLastCompleted(shardingContexts);
            } finally {
                // The record only helps an instance which has not read its registration back, so failing to write it must not keep the registrations
                try {
                    recordClearedRegistrations(GuaranteeNode::getCompletedNode, GuaranteeNode.COMPLETED_CLEARED);
                } finally {
                    clearAllCompletedInfo();
                }
            }
        }
    }
}
