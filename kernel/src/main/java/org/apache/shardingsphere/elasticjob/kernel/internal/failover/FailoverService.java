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
    
    /**
     * Hand the sharding items which a job instance has claimed for failover, and is not executing, back to the failover items, as the job instance is shut down and
     * does not run them. Nothing is done if failover is disabled.
     *
     * @param jobInstanceId job instance which is shut down
     * @param executingItems sharding items which the job instance is still executing
     */
    public void handBackClaimedFailoverItems(final String jobInstanceId, final Collection<Integer> executingItems) {
        if (!isFailoverEnabled()) {
            return;
        }
        for (int each : getFailoverItems(jobInstanceId)) {
            if (!executingItems.contains(each)) {
                rearmFailoverItemIfOwned(each, jobInstanceId);
            }
        }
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
            jobNodeStorage.executeInLeaderUnlessShutDownWhileUnavailable(FailoverNode.LATCH, new FailoverLeaderExecutionCallback());
        }
    }
    
    /**
     * Failover if necessary, unless this job instance has claimed a sharding item which it has not run.
     *
     * <p>
     * It is called where a sharding item which a claim has skipped, as it was running, has been released, apart from the check at the end of a run. The job is
     * triggered once for every claim, so a second claim before the first one has run would execute the job once more than there is to run.
     * </p>
     */
    public void failoverIfNoneClaimed() {
        if (needFailover()) {
            jobNodeStorage.executeInLeader(FailoverNode.LATCH, () -> {
                if (getLocalFailoverItems().isEmpty()) {
                    new FailoverLeaderExecutionCallback().execute();
                }
            });
        }
    }
    
    /**
     * Offer the flagged sharding items which are not running to the job instances of the job, as this job instance cannot claim them while the job is running on it.
     *
     * <p>
     * The time is written to the flag of each of them, which the job instances listen for, as a flag is created without data.
     * </p>
     */
    public void offerFailoverItems() {
        for (String each : jobNodeStorage.getJobNodeChildrenKeys(FailoverNode.ITEMS_ROOT)) {
            int item = Integer.parseInt(each);
            String flagNode = FailoverNode.getItemsNode(item);
            String current = jobNodeStorage.getJobNodeDataDirectly(flagNode);
            // The flag is written only over what has been read, so that a sharding item which has been claimed meanwhile is not flagged again.
            if (null != current && !jobNodeStorage.isJobNodeExisted(ShardingNode.getRunningNode(item))) {
                jobNodeStorage.compareAndSetJobNode(flagNode, current, System.currentTimeMillis(), false);
            }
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
     * Nothing is done if another instance has taken the failover over. The failover node expires with the session of the job instance, so the failover is then
     * handed back as long as the failovering node still names the job instance and failover is enabled, as no other job instance has claimed the sharding item.
     * The failover is handed back whatever the fence of the sharding item names, as a sharding or the rotation which has assigned the item
     * meanwhile does not run the execution which is failed over. The failover nodes of the job instance are removed, so that the failover no longer depends on the
     * session of the job instance, which the failover node is ephemeral to.
     * </p>
     *
     * @param item fenced sharding item
     * @param jobInstanceId job instance which ran the fenced execution, or null if it was not registered when the execution began
     */
    public void rearmFailoverItemIfOwned(final int item, final String jobInstanceId) {
        if (null == jobInstanceId) {
            return;
        }
        if (jobInstanceId.equals(getFailoverInstance(item))) {
            handBackFailover(item, jobInstanceId);
            return;
        }
        jobNodeStorage.executeInLeader(FailoverNode.LATCH, () -> {
            if (jobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(FailoverNode.getExecutingFailoverNode(item))) && null == getFailoverInstance(item)
                    && isFailoverEnabled()) {
                handBackFailover(item, jobInstanceId);
            }
        });
    }
    
    private boolean isFailoverEnabled() {
        try {
            return configService.load(false).isFailover();
        } catch (final JobConfigurationException ignored) {
            // The job configuration has been removed, so there is nothing to fail over.
            return false;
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
            // An execution which is failing over does not complete its failover once failover is disabled, so this node would be left behind.
            jobNodeStorage.removeJobNodeIfExisted(FailoverNode.getExecutingFailoverNode(Integer.parseInt(each)));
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
        
        // One sharding item is claimed at most. An item which cannot be claimed, as it is assigned or starts to run meanwhile, does not keep the next one from being claimed.
        private void failover(final JobScheduleController jobScheduleController) {
            for (String each : jobNodeStorage.getJobNodeChildrenKeys(FailoverNode.ITEMS_ROOT)) {
                int item = Integer.parseInt(each);
                // A crashed item which is running, for example as a sharding has assigned it meanwhile, stays flagged until that execution has ended, so that the failover does not fence it.
                if (jobNodeStorage.isJobNodeExisted(ShardingNode.getRunningNode(item))) {
                    continue;
                }
                // The job may be shut down while the crashed item is read, and then it has no job instance any more, so it leaves the item to other job instances.
                JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
                if (null == jobInstance || claim(item, jobInstance.getJobInstanceId(), jobScheduleController)) {
                    return;
                }
            }
        }
        
        // Returns whether the sharding item has been claimed.
        private boolean claim(final int crashedItem, final String jobInstanceId, final JobScheduleController jobScheduleController) {
            log.debug("Failover job '{}' begin, crashed item '{}'", jobName, crashedItem);
            // The item stays in the failover items, or has been taken off them, if it has been assigned again since the claim read it.
            String fence = claimFence(crashedItem, jobInstanceId);
            if (null == fence) {
                log.warn("Failover job '{}' of crashed item '{}' is left to the next run, as the item has been assigned again since it was read.", jobName, crashedItem);
                return false;
            }
            // A run of the item which starts meanwhile passes its checks of the fence if they come before the fence is written here, and it has written its running
            // node then. The execution of the claim would be dropped as a misfire, so the item stays flagged until that run has ended.
            if (jobNodeStorage.isJobNodeExisted(ShardingNode.getRunningNode(crashedItem))) {
                return false;
            }
            jobNodeStorage.fillEphemeralJobNode(FailoverNode.getExecutionFailoverNode(crashedItem), jobInstanceId);
            jobNodeStorage.fillJobNode(FailoverNode.getExecutingFailoverNode(crashedItem), jobInstanceId);
            jobNodeStorage.removeJobNodeIfExisted(FailoverNode.getItemsNode(crashedItem));
            // A sharding which has not seen the failover node of this claim may have replaced the fence, which fences the execution, so the failover is handed back.
            if (isFenceReplaced(crashedItem, fence)) {
                handBackFailover(crashedItem, jobInstanceId);
                log.warn("Failover job '{}' of crashed item '{}' is left to the next run, as the item has been assigned again since it was claimed.", jobName, crashedItem);
                return false;
            }
            // TODO Instead of using triggerJob, use executor for unified scheduling
            jobScheduleController.triggerJob();
            return true;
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
