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
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ItemFence;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
     * @param jobInstanceId job instance which ran the sharding items, or null if it was not registered when they began
     */
    public void updateFailoverComplete(final Collection<Integer> items, final String jobInstanceId) {
        // The failover nodes of an item which another instance has taken over belong to that instance, so they are removed only if they belong to the job
        // instance which ran the item. Without such a job instance, the job was not registered when the items began, so there is nothing to complete.
        if (null == jobInstanceId) {
            return;
        }
        for (int each : items) {
            updateFailoverCompleteIfOwned(each, jobInstanceId);
        }
    }
    
    /**
     * Update sharding item status when the failover of a sharding item which has returned is complete, if its failover nodes still belong to the job instance.
     *
     * @param item sharding item
     * @param jobInstanceId job instance which had the sharding item running
     */
    public void updateFailoverCompleteIfOwned(final int item, final String jobInstanceId) {
        removeFailoverNodesOwnedBy(item, jobInstanceId);
    }
    
    private void removeFailoverNodesOwnedBy(final int item, final String jobInstanceId) {
        jobNodeStorage.removeJobNodeIfEquals(FailoverNode.getExecutionFailoverNode(item), jobInstanceId);
        jobNodeStorage.removeJobNodeIfEquals(FailoverNode.getExecutingFailoverNode(item), jobInstanceId);
    }
    
    /**
     * Hand the failover of a fenced sharding item back to the failover items, so that its next failover takes it over on any available instance.
     *
     * <p>
     * Nothing is done unless the failover node still names the job instance, as otherwise another instance has taken the failover over, or the session of the job
     * instance has expired. The failover is handed back whatever the fence of the sharding item names, as a sharding or the rotation which has assigned the item
     * meanwhile does not run the execution which is failed over. The failover nodes of the job instance are removed, so that the failover no longer depends on the
     * session of the job instance, which the failover node is ephemeral to.
     * </p>
     *
     * @param item fenced sharding item
     * @param jobInstanceId job instance which ran the fenced execution, or null if it was not registered when the execution began
     */
    public void rearmFailoverItemIfOwned(final int item, final String jobInstanceId) {
        if (null != jobInstanceId && jobInstanceId.equals(getFailoverInstance(item))) {
            handBackFailover(item, jobInstanceId);
        }
    }
    
    // The flag is created before the failover nodes are removed, so that a failure in between does not lose the failover.
    private void handBackFailover(final int item, final String jobInstanceId) {
        jobNodeStorage.createJobNodeIfNeeded(FailoverNode.getItemsNode(item));
        removeFailoverNodesOwnedBy(item, jobInstanceId);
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
    
    /**
     * Get the job instance ID which the failover of the sharding item is assigned to.
     *
     * @param item sharding item
     * @return job instance ID, or null if the sharding item is not failing over
     */
    public String getFailoverInstance(final int item) {
        return jobNodeStorage.getJobNodeDataDirectly(FailoverNode.getExecutionFailoverNode(item));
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
            // A crashed item which is running, for example as a sharding has assigned it meanwhile, stays flagged until that execution has ended, so that the failover does not fence it.
            Optional<Integer> itemToTakeOver = jobNodeStorage.getJobNodeChildrenKeys(FailoverNode.ITEMS_ROOT).stream().map(Integer::valueOf)
                    .filter(each -> !jobNodeStorage.isJobNodeExisted(ShardingNode.getRunningNode(each))).findFirst();
            if (!itemToTakeOver.isPresent()) {
                return;
            }
            int crashedItem = itemToTakeOver.get();
            // The job may be shut down while the crashed item is read, and then it has no job instance any more, so it leaves the item to other job instances.
            JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
            if (null == jobInstance) {
                return;
            }
            log.debug("Failover job '{}' begin, crashed item '{}'", jobName, crashedItem);
            String jobInstanceId = jobInstance.getJobInstanceId();
            // The item stays in the failover items, or has been taken off them, if it has been assigned again since the claim read it.
            String fence = claimFence(crashedItem, jobInstanceId);
            if (null == fence) {
                log.warn("Failover job '{}' of crashed item '{}' is left to the next run, as the item has been assigned again since it was read.", jobName, crashedItem);
                return;
            }
            jobNodeStorage.fillEphemeralJobNode(FailoverNode.getExecutionFailoverNode(crashedItem), jobInstanceId);
            jobNodeStorage.fillJobNode(FailoverNode.getExecutingFailoverNode(crashedItem), jobInstanceId);
            jobNodeStorage.removeJobNodeIfExisted(FailoverNode.getItemsNode(crashedItem));
            // A sharding which has not seen the failover node of this claim may have replaced the fence, which fences the execution, so the failover is handed back.
            if (isFenceReplaced(crashedItem, fence)) {
                handBackFailover(crashedItem, jobInstanceId);
                log.warn("Failover job '{}' of crashed item '{}' is left to the next run, as the item has been assigned again since it was claimed.", jobName, crashedItem);
                return;
            }
            // TODO Instead of using triggerJob, use executor for unified scheduling
            jobScheduleController.triggerJob();
        }
        
        // The crashed item is assigned to this instance by writing a new fencing token to its fence, which the claim does only if the item is still a failover item and the fence is
        // still the one it has read: another claim may have taken the item, or a sharding may have removed it, since the failover items were read. Once the claim has written, the
        // executions which read the fence of the item carry a larger fencing token. The token is taken after the fence is read, so that it is larger than the token of the fence
        // which is read, whatever has happened to the fence since. A fence which is read as empty is expected to be absent, so an assignment which is written first wins.
        // Returns the fence which has been written, or null if nothing has been written.
        private String claimFence(final int item, final String jobInstanceId) {
            String fenceNode = ShardingNode.getFenceNode(item);
            String current = jobNodeStorage.getJobNodeDataDirectly(fenceNode);
            if (!jobNodeStorage.isJobNodeExisted(FailoverNode.getItemsNode(item))) {
                return null;
            }
            String result = ItemFence.format(shardingService.increaseFencingToken(), jobInstanceId);
            return jobNodeStorage.compareAndSetJobNode(fenceNode, Strings.emptyToNull(current), result, false) ? result : null;
        }
        
        // A fence which cannot be read does not tell that it has been replaced. The failover then goes on, and its execution checks the fence again.
        private boolean isFenceReplaced(final int item, final String fence) {
            String current = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(item));
            return null != current && !current.equals(fence);
        }
    }
}
