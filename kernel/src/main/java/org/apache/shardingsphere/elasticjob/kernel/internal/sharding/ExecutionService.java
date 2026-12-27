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

import com.google.common.base.Strings;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Execution service.
 */
public final class ExecutionService {
    
    private final String jobName;
    
    private final JobNodeStorage jobNodeStorage;
    
    private final ConfigurationService configService;
    
    private volatile boolean runningNodesRemovalStopped;
    
    public ExecutionService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        configService = new ConfigurationService(regCenter, jobName);
    }
    
    /**
     * Register job begin.
     * 
     * <p>
     * The running nodes are not written here. The executor writes the running node of a sharding item under failover as the run begins, and every sharding item
     * writes its own running node as it starts, see {@link #registerRunningNode(int, String)}.
     * </p>
     * 
     * @param shardingContexts sharding contexts
     */
    public void registerJobBegin(final ShardingContexts shardingContexts) {
        JobRegistry.getInstance().setJobRunning(jobName, true);
    }
    
    /**
     * Register job completed.
     * 
     * @param shardingContexts sharding contexts
     * @param jobInstanceId job instance which ran the sharding items, or null if it was not registered when they began
     */
    public void registerJobCompleted(final ShardingContexts shardingContexts, final String jobInstanceId) {
        // The running state is reset by the executor which ends the execution, as it may belong to another execution of the job in this JVM.
        removeRunningNodes(shardingContexts, jobInstanceId);
    }
    
    /**
     * Register sharding items completed, while the job is still running on other sharding items, so the job stays running.
     * 
     * @param shardingContexts sharding contexts of the sharding items which have completed
     * @param jobInstanceId job instance which ran the sharding items, or null if it was not registered when they began
     */
    public void registerShardingItemsCompleted(final ShardingContexts shardingContexts, final String jobInstanceId) {
        removeRunningNodes(shardingContexts, jobInstanceId);
    }
    
    /**
     * Register the running node of a sharding item, as the sharding item starts.
     *
     * <p>
     * The node is set only over the value which the registry center holds when it is written, so a node which another job instance has written since it was
     * read is not overwritten. A node which has been left behind by an earlier execution is replaced. An ephemeral one is removed and created again, so that it
     * belongs to the session of this job instance: a node which is written over stays with the session which created it on some registry centers, and it would go
     * away with that session while this job instance runs the sharding item.
     * </p>
     *
     * @param item sharding item
     * @param jobInstanceId job instance which starts the sharding item
     * @return whether the running node is registered
     */
    public boolean registerRunningNode(final int item, final String jobInstanceId) {
        String runningNode = ShardingNode.getRunningNode(item);
        String current = jobNodeStorage.getJobNodeDataDirectly(runningNode);
        // A running node is persistent when failover is enabled, so that it survives the session of the job instance, and ephemeral otherwise.
        boolean ephemeral = !configService.load(true).isFailover();
        if (ephemeral && null != current) {
            // The removal does not have to succeed. The node which another job instance has written since it was read is kept, and the node is created below only if it is
            // absent, so it is not overwritten, and a node which is gone is created.
            jobNodeStorage.removeJobNodeIfEquals(runningNode, current);
            current = null;
        }
        return jobNodeStorage.compareAndSetJobNode(runningNode, current, jobInstanceId, ephemeral);
    }
    
    /**
     * Release the running node of a sharding item, if it still belongs to the job instance.
     * 
     * <p>
     * The check and the removal are one step of the registry center, so a running node which another instance has written in the meantime is not removed.
     * </p>
     * 
     * @param item sharding item
     * @param jobInstanceId job instance which had the sharding item running
     */
    public void releaseRunningNodeIfOwned(final int item, final String jobInstanceId) {
        jobNodeStorage.removeJobNodeIfEquals(ShardingNode.getRunningNode(item), jobInstanceId);
    }
    
    /**
     * Judge whether the running node of a sharding item belongs to the job instance.
     * 
     * @param item sharding item
     * @param jobInstanceId job instance ID
     * @return whether the running node belongs to the job instance
     */
    public boolean isRunningOwnedBy(final int item, final String jobInstanceId) {
        return jobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getRunningNode(item)));
    }
    
    /**
     * Judge whether the path is the one of a running node.
     *
     * @param path full path of a node
     * @return whether the path is the one of a running node
     */
    public boolean isRunningNodePath(final String path) {
        return null != new ShardingNode(jobName).getItemByRunningItemPath(path);
    }
    
    /**
     * Remove the running nodes of sharding items which still belong to the job instance.
     * 
     * @param items sharding items
     * @param jobInstanceId job instance ID
     */
    public void removeRunningNodesOwnedBy(final Collection<Integer> items, final String jobInstanceId) {
        RuntimeException failure = null;
        for (int each : items) {
            if (runningNodesRemovalStopped) {
                break;
            }
            try {
                releaseRunningNodeIfOwned(each, jobInstanceId);
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                // The other running nodes are still removed, so that a failure leaves as few of them behind as possible.
                if (null == failure) {
                    failure = ex;
                } else {
                    failure.addSuppressed(ex);
                }
            }
        }
        if (null != failure) {
            throw failure;
        }
    }
    
    /**
     * Stop removing running nodes with {@link #removeRunningNodesOwnedBy(Collection, String)}, including the ones which a call of it has not come to yet.
     */
    public void stopRemovingRunningNodes() {
        runningNodesRemovalStopped = true;
    }
    
    // Without a job instance, the job was not registered when its sharding items began, so no running node of them was written by it.
    private void removeRunningNodes(final ShardingContexts shardingContexts, final String jobInstanceId) {
        if (configService.load(true).isMonitorExecution() && null != jobInstanceId) {
            removeRunningNodesOwnedBy(shardingContexts.getShardingItemParameters().keySet(), jobInstanceId);
        }
    }
    
    /**
     * Clear all running info.
     */
    public void clearAllRunningInfo() {
        clearRunningInfo(getAllItems());
    }
    
    /**
     * Clear running info.
     * 
     * @param items sharding items which need to be cleared
     */
    public void clearRunningInfo(final List<Integer> items) {
        for (int each : items) {
            jobNodeStorage.removeJobNodeIfExisted(ShardingNode.getRunningNode(each));
        }
    }
    
    /**
     * Judge has running items or not.
     *
     * @param items sharding items need to be judged
     * @return has running items or not
     */
    public boolean hasRunningItems(final Collection<Integer> items) {
        JobConfiguration jobConfig = configService.load(true);
        if (!jobConfig.isMonitorExecution()) {
            return false;
        }
        for (int each : items) {
            if (jobNodeStorage.isJobNodeExisted(ShardingNode.getRunningNode(each))) {
                return true;
            }
        }
        return false;
    }
    
    /**
     * Judge has running items or not.
     *
     * @return has running items or not
     */
    public boolean hasRunningItems() {
        return hasRunningItems(getAllItems());
    }
    
    private List<Integer> getAllItems() {
        int shardingTotalCount;
        try {
            shardingTotalCount = configService.load(true).getShardingTotalCount();
        } catch (final JobConfigurationException ex) {
            return new ArrayList<>();
        }
        List<Integer> result = new ArrayList<>(shardingTotalCount);
        for (int i = 0; i < shardingTotalCount; i++) {
            result.add(i);
        }
        return result;
    }
    
    /**
     * Get all running items with instance.
     *
     * @return running items with instance.
     */
    public Map<Integer, JobInstance> getAllRunningItems() {
        int shardingTotalCount = configService.load(true).getShardingTotalCount();
        Map<Integer, JobInstance> result = new LinkedHashMap<>(shardingTotalCount, 1);
        for (int i = 0; i < shardingTotalCount; i++) {
            String data = jobNodeStorage.getJobNodeData(ShardingNode.getRunningNode(i));
            if (!Strings.isNullOrEmpty(data)) {
                result.put(i, new JobInstance(data));
            }
        }
        return result;
    }
    
    /**
     * Set misfire flag if sharding items still running.
     * 
     * @param items sharding items need to be set misfire flag
     * @return is misfired for this schedule time or not
     */
    public boolean misfireIfHasRunningItems(final Collection<Integer> items) {
        if (!hasRunningItems(items)) {
            return false;
        }
        setMisfire(items);
        return true;
    }
    
    /**
     * Set misfire flag if sharding items still running.
     *
     * @param items sharding items need to be set misfire flag
     */
    public void setMisfire(final Collection<Integer> items) {
        for (int each : items) {
            jobNodeStorage.createJobNodeIfNeeded(ShardingNode.getMisfireNode(each));
        }
    }
    
    /**
     * Get misfired job sharding items.
     * 
     * @param items sharding items need to be judged
     * @return misfired job sharding items
     */
    public List<Integer> getMisfiredJobItems(final Collection<Integer> items) {
        List<Integer> result = new ArrayList<>(items.size());
        for (int each : items) {
            if (jobNodeStorage.isJobNodeExisted(ShardingNode.getMisfireNode(each))) {
                result.add(each);
            }
        }
        return result;
    }
    
    /**
     * Clear misfire flag.
     * 
     * @param items sharding items need to be cleared
     */
    public void clearMisfire(final Collection<Integer> items) {
        for (int each : items) {
            jobNodeStorage.removeJobNodeIfExisted(ShardingNode.getMisfireNode(each));
        }
    }
    
    /**
     * Get disabled sharding items.
     *
     * @param items sharding items need to be got
     * @return disabled sharding items
     */
    public List<Integer> getDisabledItems(final List<Integer> items) {
        List<Integer> result = new ArrayList<>(items.size());
        for (int each : items) {
            if (jobNodeStorage.isJobNodeExisted(ShardingNode.getDisabledNode(each))) {
                result.add(each);
            }
        }
        return result;
    }
}
