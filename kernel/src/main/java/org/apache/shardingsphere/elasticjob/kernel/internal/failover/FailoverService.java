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

package org.apache.shardingsphere.elasticjob.kernel.internal.failover;

import com.google.common.base.Strings;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Failover service.
 */
@Slf4j
public final class FailoverService {
    
    private final String jobName;
    
    private final JobNodeStorage jobNodeStorage;
    
    private final ShardingService shardingService;
    
    private final ConfigurationService configService;
    
    public FailoverService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        shardingService = new ShardingService(regCenter, jobName);
        configService = new ConfigurationService(regCenter, jobName);
    }
    
    /**
     * Set crashed failover flag of a sharding item which the crashed job instance was running.
     *
     * <p>
     * The flag is set only if the running node still belongs to the crashed job instance, so that a sharding item which has been taken over by another instance
     * is not failed over again. The flag is created before the running node is removed, the same order as before, so that a crash in between leaves the
     * running node behind and the item is still failed over later. The check and the writes run under the leader latch, so that another instance which reacts
     * to the same removal cannot remove the running node which a takeover has written meanwhile.
     * </p>
     * 
     * @param item crashed job item
     * @param crashedJobInstanceId job instance which was running the sharding item
     */
    public void setCrashedFailoverFlag(final int item, final String crashedJobInstanceId) {
        jobNodeStorage.executeInLeader(FailoverNode.LATCH, () -> {
            if (!isFailoverAssigned(item) && crashedJobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getRunningNode(item)))) {
                jobNodeStorage.createJobNodeIfNeeded(FailoverNode.getItemsNode(item));
                jobNodeStorage.removeJobNodeIfEquals(ShardingNode.getRunningNode(item), crashedJobInstanceId);
            }
        });
    }
    
    /**
     * Set crashed failover flag of a sharding item which the crashed job instance was failing over.
     *
     * <p>
     * The flag is set only if the sharding item is still failed over by the crashed job instance, so that a sharding item which another instance has taken over
     * meanwhile, as it has reacted to the same removal sooner, is not failed over again. The flag is created before the running node is removed, the same as
     * {@link #setCrashedFailoverFlag(int, String)} does. The check and the writes run under the leader latch, the same as the takeover.
     * </p>
     *
     * @param item sharding item
     * @param crashedJobInstanceId job instance which was failing over the sharding item
     */
    public void setCrashedFailoverFlagOfFailoveringItem(final int item, final String crashedJobInstanceId) {
        jobNodeStorage.executeInLeader(FailoverNode.LATCH, () -> {
            if (crashedJobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(FailoverNode.getExecutingFailoverNode(item)))) {
                jobNodeStorage.createJobNodeIfNeeded(FailoverNode.getItemsNode(item));
                jobNodeStorage.removeJobNodeIfEquals(ShardingNode.getRunningNode(item), crashedJobInstanceId);
            }
        });
    }
    
    /**
     * Remove the running node of a sharding item, if it still belongs to a job instance which is gone.
     *
     * <p>
     * It runs under the leader latch, the same as {@link #setCrashedFailoverFlag(int, String)}.
     * </p>
     *
     * @param item sharding item
     * @param jobInstanceId job instance which is gone
     */
    public void removeRunningNodeOwnedBy(final int item, final String jobInstanceId) {
        jobNodeStorage.executeInLeader(FailoverNode.LATCH, () -> jobNodeStorage.removeJobNodeIfEquals(ShardingNode.getRunningNode(item), jobInstanceId));
    }
    
    /**
     * set crashed failover flag directly.
     *
     * @param item crashed item
     */
    public void setCrashedFailoverFlagDirectly(final int item) {
        jobNodeStorage.createJobNodeIfNeeded(FailoverNode.getItemsNode(item));
    }
    
    private boolean isFailoverAssigned(final Integer item) {
        return jobNodeStorage.isJobNodeExisted(FailoverNode.getExecutionFailoverNode(item));
    }
    
    /**
     * Failover if necessary.
     * 
     * <p>
     * A job with a label is only taken over by the job instances which have the label.
     * The crashed items stay flagged until a job instance with the label calls this method.
     * It does so when it comes online, after it has looked at the items of a job instance which is gone, and when one of its executions ends.
     * </p>
     */
    public void failoverIfNecessary() {
        if (needFailover()) {
            jobNodeStorage.executeInLeader(FailoverNode.LATCH, new FailoverLeaderExecutionCallback());
        }
    }
    
    private boolean needFailover() {
        return !jobNodeStorage.getJobNodeChildrenKeys(FailoverNode.ITEMS_ROOT).isEmpty() && !JobRegistry.getInstance().isJobRunning(jobName) && isLocalJobInstanceEligible();
    }
    
    // The items which a job instance cannot take over stay flagged for the job instances which can, so it neither takes the latch nor consumes the flag.
    private boolean isLocalJobInstanceEligible() {
        try {
            String jobLabel = configService.load(true).getLabel();
            JobInstance localJobInstance = JobRegistry.getInstance().getJobInstance(jobName);
            // A job without a label does not depend on the local job instance, which is gone once the job is shut down.
            return null == localJobInstance ? JobInstance.isBlankLabel(jobLabel) : localJobInstance.isEligibleFor(jobLabel);
        } catch (final JobConfigurationException ignored) {
            // Without its configuration the job is treated as a job without a label, as before.
            return true;
        }
    }
    
    /**
     * Update sharding items status when failover execution complete.
     * 
     * @param items sharding items of failover execution completed
     * @param jobInstanceId job instance which executed the sharding items, whose failover nodes are removed only if they still belong to it
     */
    public void updateFailoverComplete(final Collection<Integer> items, final String jobInstanceId) {
        for (int each : items) {
            jobNodeStorage.removeJobNodeIfEquals(FailoverNode.getExecutionFailoverNode(each), jobInstanceId);
            jobNodeStorage.removeJobNodeIfEquals(FailoverNode.getExecutingFailoverNode(each), jobInstanceId);
        }
    }
    
    /**
     * Get failover items.
     *
     * @param jobInstanceId job instance ID
     * @return failover items
     */
    public List<Integer> getFailoverItems(final String jobInstanceId) {
        List<String> items = jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT);
        List<Integer> result = new ArrayList<>(items.size());
        for (String each : items) {
            int item = Integer.parseInt(each);
            String node = FailoverNode.getExecutionFailoverNode(item);
            if (jobNodeStorage.isJobNodeExisted(node) && jobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(node))) {
                result.add(item);
            }
        }
        Collections.sort(result);
        return result;
    }
    
    /**
     * Get failovering items.
     *
     * @param jobInstanceId job instance ID
     * @return failovering items
     */
    public List<Integer> getFailoveringItems(final String jobInstanceId) {
        List<String> items = jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT);
        List<Integer> result = new ArrayList<>(items.size());
        for (String each : items) {
            int item = Integer.parseInt(each);
            String node = FailoverNode.getExecutingFailoverNode(item);
            if (jobNodeStorage.isJobNodeExisted(node) && jobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(node))) {
                result.add(item);
            }
        }
        Collections.sort(result);
        return result;
    }
    
    /**
     * Get the IDs of the job instances which own a sharding item, or the failover of one.
     *
     * @return IDs of the job instances which own a sharding item or its failover
     */
    public Set<String> getOwnerJobInstanceIds() {
        Set<String> result = new HashSet<>();
        for (String each : jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)) {
            int item = Integer.parseInt(each);
            addOwnerJobInstanceId(result, ShardingNode.getInstanceNode(item));
            addOwnerJobInstanceId(result, FailoverNode.getExecutionFailoverNode(item));
            addOwnerJobInstanceId(result, FailoverNode.getExecutingFailoverNode(item));
        }
        return result;
    }
    
    private void addOwnerJobInstanceId(final Set<String> result, final String node) {
        String jobInstanceId = jobNodeStorage.getJobNodeDataDirectly(node);
        if (!Strings.isNullOrEmpty(jobInstanceId)) {
            result.add(jobInstanceId);
        }
    }
    
    /**
     * Get failover items which execute on localhost.
     * 
     * @return failover items which execute on localhost
     */
    public List<Integer> getLocalFailoverItems() {
        if (JobRegistry.getInstance().isShutdown(jobName)) {
            return Collections.emptyList();
        }
        return getFailoverItems(JobRegistry.getInstance().getJobInstance(jobName).getJobInstanceId());
    }
    
    /**
     * Get failover items which crashed on localhost.
     * 
     * @return failover items which crashed on localhost
     */
    public List<Integer> getLocalTakeOffItems() {
        List<Integer> shardingItems = shardingService.getLocalShardingItems();
        List<Integer> result = new ArrayList<>(shardingItems.size());
        for (int each : shardingItems) {
            if (jobNodeStorage.isJobNodeExisted(FailoverNode.getExecutionFailoverNode(each))) {
                result.add(each);
            }
        }
        return result;
    }
    
    /**
     * Get all failovering items.
     *
     * @return all failovering items
     */
    public Map<Integer, JobInstance> getAllFailoveringItems() {
        int shardingTotalCount = configService.load(true).getShardingTotalCount();
        Map<Integer, JobInstance> result = new LinkedHashMap<>(shardingTotalCount, 1);
        for (int i = 0; i < shardingTotalCount; i++) {
            String data = jobNodeStorage.getJobNodeData(FailoverNode.getExecutingFailoverNode(i));
            if (!Strings.isNullOrEmpty(data)) {
                result.put(i, new JobInstance(data));
            }
        }
        return result;
    }
    
    /**
     * Clear failovering item.
     *
     * @param item item
     */
    public void clearFailoveringItem(final int item) {
        jobNodeStorage.removeJobNodeIfExisted(FailoverNode.getExecutingFailoverNode(item));
    }
    
    /**
     * Remove failover info.
     */
    public void removeFailoverInfo() {
        for (String each : jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT)) {
            jobNodeStorage.removeJobNodeIfExisted(FailoverNode.getExecutionFailoverNode(Integer.parseInt(each)));
        }
    }
    
    class FailoverLeaderExecutionCallback implements LeaderExecutionCallback {
        
        @Override
        public void execute() {
            if (JobRegistry.getInstance().isShutdown(jobName) || !needFailover()) {
                return;
            }
            JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
            if (null != jobScheduleController) {
                // A job which shuts down after the last fire of its CRON expression either executes the item or leaves it to other instances.
                jobScheduleController.assignExecution(() -> failover(jobScheduleController));
            }
        }
        
        private void failover(final JobScheduleController jobScheduleController) {
            int crashedItem = Integer.parseInt(jobNodeStorage.getJobNodeChildrenKeys(FailoverNode.ITEMS_ROOT).get(0));
            // The job may be shut down while the crashed item is read, and then it has no job instance any more, so it leaves the item to other job instances.
            JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
            if (null == jobInstance) {
                return;
            }
            log.debug("Failover job '{}' begin, crashed item '{}'", jobName, crashedItem);
            jobNodeStorage.fillEphemeralJobNode(FailoverNode.getExecutionFailoverNode(crashedItem), jobInstance.getJobInstanceId());
            jobNodeStorage.fillJobNode(FailoverNode.getExecutingFailoverNode(crashedItem), jobInstance.getJobInstanceId());
            jobNodeStorage.removeJobNodeIfExisted(FailoverNode.getItemsNode(crashedItem));
            // TODO Instead of using triggerJob, use executor for unified scheduling
            jobScheduleController.triggerJob();
        }
    }
}
