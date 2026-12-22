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
    
    public ExecutionService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        configService = new ConfigurationService(regCenter, jobName);
    }
    
    /**
     * Register job begin.
     * 
     * @param shardingContexts sharding contexts
     */
    public void registerJobBegin(final ShardingContexts shardingContexts) {
        JobRegistry.getInstance().setJobRunning(jobName, true);
        try {
            writeRunningNodes(shardingContexts);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            // The execution does not begin when the registry center fails the writes. The running state is reset by the executor which ends the execution, so the job is
            // not left running, as a running job can neither fail over nor be triggered manually, and its running nodes are not cleared on reconnection.
            throw ex;
        }
    }
    
    private void writeRunningNodes(final ShardingContexts shardingContexts) {
        JobConfiguration jobConfig = configService.load(true);
        if (!jobConfig.isMonitorExecution()) {
            return;
        }
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        if (null == jobInstance) {
            return;
        }
        String jobInstanceId = jobInstance.getJobInstanceId();
        List<Integer> candidateItems = new ArrayList<>(shardingContexts.getShardingItemParameters().size());
        try {
            for (int each : shardingContexts.getShardingItemParameters().keySet()) {
                // A write which fails may have taken effect, so the item is a candidate for the release before it is written.
                candidateItems.add(each);
                if (jobConfig.isFailover()) {
                    jobNodeStorage.fillJobNode(ShardingNode.getRunningNode(each), jobInstanceId);
                } else {
                    jobNodeStorage.fillEphemeralJobNode(ShardingNode.getRunningNode(each), jobInstanceId);
                }
            }
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            // The execution does not begin, so the running nodes which may have been written are released, as far as they still belong to this job instance.
            releaseCandidateRunningNodes(candidateItems, jobInstanceId, ex);
            throw ex;
        }
    }
    
    // The interruption is cleared for the registry center calls, as in the release of a running node, and restored afterwards.
    private void releaseCandidateRunningNodes(final List<Integer> items, final String jobInstanceId, final RuntimeException failure) {
        boolean interrupted = Thread.interrupted();
        try {
            for (int each : items) {
                try {
                    releaseRunningNodeIfOwned(each, jobInstanceId);
                    // CHECKSTYLE:OFF
                } catch (final RuntimeException suppressed) {
                    // CHECKSTYLE:ON
                    failure.addSuppressed(suppressed);
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
    
    /**
     * Register job completed.
     * 
     * @param shardingContexts sharding contexts
     */
    public void registerJobCompleted(final ShardingContexts shardingContexts) {
        // The running state is reset by the executor which ends the execution, as it may belong to another execution of the job in this JVM.
        removeRunningNodes(shardingContexts);
    }
    
    /**
     * Register sharding items completed, while the job is still running on other sharding items, so the job stays running.
     * 
     * @param shardingContexts sharding contexts of the sharding items which have completed
     */
    public void registerShardingItemsCompleted(final ShardingContexts shardingContexts) {
        removeRunningNodes(shardingContexts);
    }
    
    /**
     * Release the running node of a sharding item, if it still belongs to the job instance.
     * 
     * <p>
     * The check and the removal are not atomic, as the {@code RegistryCenter} API has no conditional removal. If another instance takes the item over between
     * them, its running node may be removed by this call. The window is small, but it is real. A job which is created again in the same JVM has the same job
     * instance ID, so a running node of an execution of the old job is owned by the new one as well.
     * </p>
     * 
     * @param item sharding item
     * @param jobInstanceId job instance which had the sharding item running
     */
    public void releaseRunningNodeIfOwned(final int item, final String jobInstanceId) {
        String runningNode = ShardingNode.getRunningNode(item);
        if (jobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(runningNode))) {
            jobNodeStorage.removeJobNodeIfExisted(runningNode);
        }
    }
    
    private void removeRunningNodes(final ShardingContexts shardingContexts) {
        if (!configService.load(true).isMonitorExecution()) {
            return;
        }
        // The running node of a sharding item may belong to another instance by now, if the item has been taken over, so it is removed only if it belongs to
        // this job instance. Without a job instance the job is shut down, and its running nodes are removed as they are.
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        RuntimeException failure = null;
        for (int each : shardingContexts.getShardingItemParameters().keySet()) {
            try {
                if (null == jobInstance) {
                    jobNodeStorage.removeJobNodeIfExisted(ShardingNode.getRunningNode(each));
                } else {
                    releaseRunningNodeIfOwned(each, jobInstance.getJobInstanceId());
                }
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
     * Clear running info only for items owned by the given job instance.
     * 
     * @param items sharding items which need to be cleared
     * @param jobInstanceId job instance ID
     */
    public void clearRunningInfoIfOwned(final List<Integer> items, final String jobInstanceId) {
        for (int each : items) {
            releaseRunningNodeIfOwned(each, jobInstanceId);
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
