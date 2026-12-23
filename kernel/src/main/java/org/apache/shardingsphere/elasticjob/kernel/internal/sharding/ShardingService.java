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
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.BlockUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.BoundedWaitGuard;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.WaitTimeoutNotifier;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.strategy.JobShardingStrategy;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Sharding service.
 */
@Slf4j
public final class ShardingService {
    
    private static final int MAX_FENCING_TOKEN_CAS_ATTEMPTS = 100;
    
    private final String jobName;
    
    private final JobNodeStorage jobNodeStorage;
    
    private final LeaderService leaderService;
    
    private final ConfigurationService configService;
    
    private final InstanceService instanceService;
    
    private final InstanceNode instanceNode;
    
    private final ServerService serverService;
    
    private final ExecutionService executionService;
    
    private final JobNodePath jobNodePath;
    
    public ShardingService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        leaderService = new LeaderService(regCenter, jobName);
        configService = new ConfigurationService(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
        instanceNode = new InstanceNode(jobName);
        serverService = new ServerService(regCenter, jobName);
        executionService = new ExecutionService(regCenter, jobName);
        jobNodePath = new JobNodePath(jobName);
    }
    
    /**
     * Set resharding flag.
     */
    public void setReshardingFlag() {
        if (!leaderService.isLeaderUntilBlock()) {
            return;
        }
        jobNodeStorage.createJobNodeIfNeeded(ShardingNode.NECESSARY);
    }
    
    /**
     * Set resharding flag, even if the current server is not the leader.
     */
    public void setReshardingFlagDirectly() {
        jobNodeStorage.createJobNodeIfNeeded(ShardingNode.NECESSARY);
    }
    
    /**
     * Set finished flag of the local instance, which has executed the last fire of the CRON expression.
     *
     * <p>
     * Other instances do not reshard when the local instance leaves, so that those which fire later do not execute its sharding items again.
     * </p>
     *
     * @param cron CRON expression whose last fire is executed
     */
    public void setFinishedFlag(final String cron) {
        // Do not create the job again if it has been removed.
        if (jobNodeStorage.isJobRootNodeExisted()) {
            jobNodeStorage.fillJobNode(ShardingNode.getFinishedNode(JobRegistry.getInstance().getJobInstance(jobName).getJobInstanceId()), cron);
        }
    }
    
    /**
     * Judge whether the instance has executed the last fire of the current CRON expression.
     *
     * @param jobInstanceId job instance ID
     * @return whether the instance has the finished flag of the current CRON expression
     */
    public boolean isFinished(final String jobInstanceId) {
        String finishedNode = ShardingNode.getFinishedNode(jobInstanceId);
        if (!jobNodeStorage.isJobNodeExisted(finishedNode)) {
            return false;
        }
        String cron = jobNodeStorage.getJobNodeDataDirectly(finishedNode);
        try {
            return null != cron && cron.equalsIgnoreCase(configService.load(true).getCron());
        } catch (final JobConfigurationException ignored) {
            // The job configuration is being removed together with the flag.
            return false;
        }
    }
    
    /**
     * Judge whether an instance which has left without resharding is no longer finished, because the CRON expression has changed since.
     *
     * @return whether the sharding items of such an instance have to be assigned again
     */
    public boolean hasObsoleteFinishedInstance() {
        List<String> onlineInstances = jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT);
        return jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.FINISHED_ROOT).stream().anyMatch(each -> !onlineInstances.contains(each) && !isFinished(each));
    }
    
    /**
     * Judge is need resharding or not.
     * 
     * @return is need resharding or not
     */
    public boolean isNeedSharding() {
        return jobNodeStorage.isJobNodeExisted(ShardingNode.NECESSARY);
    }
    
    /**
     * Sharding if necessary.
     * 
     * <p>
     * Sharding if current job server is leader server;
     * Do not sharding if no available job server. 
     * </p>
     * 
     * <p>
     * A job server which is not the leader server waits for the leader server to complete the sharding.
     * If it is elected as the leader server while it waits, for example because the previous one has gone, it does the sharding by itself.
     * It gives up without sharding if it waits longer than the max wait time of the job configuration, if it is interrupted, or if the job configuration has been removed.
     * </p>
     */
    public void shardingIfNecessary() {
        List<JobInstance> availableJobInstances;
        while (true) {
            availableJobInstances = instanceService.getAvailableJobInstances();
            if (!isNeedSharding() || availableJobInstances.isEmpty()) {
                return;
            }
            if (leaderService.isLeaderUntilBlock()) {
                break;
            }
            if (!blockUntilShardingCompleted()) {
                return;
            }
        }
        waitingOtherShardingItemCompleted();
        final long fencingToken = increaseFencingToken();
        // The sharding assignment decides the sharding items again, so the instance which the rotation of a single sharding job selected is cleared. It is cleared
        // before the necessary flag is removed with the sharding result, so that an instance which sees no resharding reads no stale rotation.
        jobNodeStorage.removeJobNodeIfExisted(ShardingNode.NEXT_JOB_INSTANCE_IP);
        JobConfiguration jobConfig = configService.load(false);
        int shardingTotalCount = jobConfig.getShardingTotalCount();
        log.debug("Job '{}' sharding begin.", jobName);
        jobNodeStorage.fillEphemeralJobNode(ShardingNode.PROCESSING, "");
        resetShardingInfo(shardingTotalCount);
        JobShardingStrategy jobShardingStrategy = TypedSPILoader.getService(JobShardingStrategy.class, jobConfig.getJobShardingStrategyType());
        boolean success = jobNodeStorage.executeInTransactionStrict(
                getShardingResultTransactionOperations(fencingToken, jobShardingStrategy.sharding(availableJobInstances, jobName, shardingTotalCount)));
        if (!success) {
            log.error("Job '{}' sharding transaction failed due to a registry center exception; clearing PROCESSING flag to avoid indefinite blocking of other instances.", jobName);
            jobNodeStorage.removeJobNodeIfExisted(ShardingNode.PROCESSING);
            return;
        }
        removeObsoleteFinishedFlags(availableJobInstances);
        log.debug("Job '{}' sharding complete.", jobName);
    }
    
    // Returns true if the wait is over, because the sharding flags are gone or this job server is the leader server now, and false if the wait is given up.
    private boolean blockUntilShardingCompleted() {
        JobConfiguration jobConfig = null;
        BoundedWaitGuard waitGuard = null;
        while (!leaderService.isLeaderUntilBlock() && (jobNodeStorage.isJobNodeExisted(ShardingNode.NECESSARY) || jobNodeStorage.isJobNodeExisted(ShardingNode.PROCESSING))) {
            if (null == waitGuard) {
                try {
                    jobConfig = configService.load(true);
                } catch (final JobConfigurationException ex) {
                    return false;
                }
                waitGuard = BoundedWaitGuard.start(jobConfig.getMaxWaitMillis());
            }
            if (waitGuard.shouldGiveUp()) {
                WaitTimeoutNotifier.notifyTimeout(jobName, jobConfig, waitGuard.isInterrupted() ? "sharding to complete (interrupted)" : "sharding to complete");
                return false;
            }
            log.debug("Job '{}' sleep short time until sharding completed.", jobName);
            BlockUtils.waitingShortTime();
        }
        return true;
    }
    
    private void waitingOtherShardingItemCompleted() {
        JobConfiguration jobConfig = null;
        BoundedWaitGuard waitGuard = null;
        while (executionService.hasRunningItems()) {
            if (null == waitGuard) {
                try {
                    jobConfig = configService.load(true);
                } catch (final JobConfigurationException ex) {
                    return;
                }
                waitGuard = BoundedWaitGuard.start(jobConfig.getMaxWaitMillis());
            }
            if (waitGuard.shouldGiveUp()) {
                WaitTimeoutNotifier.notifyTimeout(jobName, jobConfig, waitGuard.isInterrupted() ? "other job items to complete (interrupted)" : "other job items to complete");
                return;
            }
            log.debug("Job '{}' sleep short time until other job completed.", jobName);
            BlockUtils.waitingShortTime();
        }
    }
    
    private void resetShardingInfo(final int shardingTotalCount) {
        for (int i = 0; i < shardingTotalCount; i++) {
            jobNodeStorage.removeJobNodeIfExisted(ShardingNode.getInstanceNode(i));
            // The fence is written again with the sharding result, in the same transaction as the instance node, so an empty fence is never read as an assignment.
            jobNodeStorage.removeJobNodeIfExisted(ShardingNode.getFenceNode(i));
            // The failover state of the item belongs to the assignment which is replaced. Left behind, a failover of the item would run it on the instance which
            // the sharding has assigned it to, in addition to the execution of that instance.
            jobNodeStorage.removeJobNodeIfExisted(FailoverNode.getItemsNode(i));
            jobNodeStorage.removeJobNodeIfExisted(FailoverNode.getExecutionFailoverNode(i));
            jobNodeStorage.removeJobNodeIfExisted(FailoverNode.getExecutingFailoverNode(i));
            jobNodeStorage.createJobNodeIfNeeded(ShardingNode.ROOT + "/" + i);
        }
        int actualShardingTotalCount = jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT).size();
        if (actualShardingTotalCount > shardingTotalCount) {
            for (int i = shardingTotalCount; i < actualShardingTotalCount; i++) {
                jobNodeStorage.removeJobNodeIfExisted(ShardingNode.ROOT + "/" + i);
            }
        }
    }
    
    // The sharding items of the instances which have left are assigned to others now.
    private void removeObsoleteFinishedFlags(final List<JobInstance> availableJobInstances) {
        Collection<String> availableJobInstanceIds = availableJobInstances.stream().map(JobInstance::getJobInstanceId).collect(Collectors.toSet());
        for (String each : jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.FINISHED_ROOT)) {
            if (!availableJobInstanceIds.contains(each)) {
                jobNodeStorage.removeJobNodeIfExisted(ShardingNode.getFinishedNode(each));
            }
        }
    }
    
    private List<TransactionOperation> getShardingResultTransactionOperations(final long fencingToken, final Map<JobInstance, List<Integer>> shardingResults) {
        List<TransactionOperation> result = new ArrayList<>(shardingResults.size() * 2 + 2);
        for (Entry<JobInstance, List<Integer>> entry : shardingResults.entrySet()) {
            for (int shardingItem : entry.getValue()) {
                String key = jobNodePath.getFullPath(ShardingNode.getInstanceNode(shardingItem));
                String value = new String(entry.getKey().getJobInstanceId().getBytes(), StandardCharsets.UTF_8);
                result.add(TransactionOperation.opAdd(key, value));
                String fenceKey = jobNodePath.getFullPath(ShardingNode.getFenceNode(shardingItem));
                result.add(TransactionOperation.opAdd(fenceKey, ItemFence.format(fencingToken, entry.getKey().getJobInstanceId())));
            }
        }
        result.add(TransactionOperation.opDelete(jobNodePath.getFullPath(ShardingNode.NECESSARY)));
        result.add(TransactionOperation.opDelete(jobNodePath.getFullPath(ShardingNode.PROCESSING)));
        return result;
    }
    
    /**
     * Get sharding items.
     *
     * @param jobInstanceId job instance ID
     * @return sharding items
     */
    public List<Integer> getShardingItems(final String jobInstanceId) {
        JobInstance jobInstance = YamlEngine.unmarshal(jobNodeStorage.getJobNodeData(instanceNode.getInstancePath(jobInstanceId)), JobInstance.class);
        if (!serverService.isAvailableServer(jobInstance.getServerIp())) {
            return Collections.emptyList();
        }
        List<Integer> result = new LinkedList<>();
        int shardingTotalCount = configService.load(true).getShardingTotalCount();
        for (int i = 0; i < shardingTotalCount; i++) {
            if (jobInstance.getJobInstanceId().equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(i)))) {
                result.add(i);
            }
        }
        return result;
    }
    
    /**
     * Get crashed sharding items.
     *
     * @param jobInstanceId crashed job instance ID
     * @return crashed sharding items
     */
    public List<Integer> getCrashedShardingItems(final String jobInstanceId) {
        Optional<String> serverIp = JobInstance.parseServerIp(jobInstanceId);
        if (!serverIp.isPresent() || !serverService.isEnableServer(serverIp.get())) {
            return Collections.emptyList();
        }
        List<Integer> result = new LinkedList<>();
        int shardingTotalCount = configService.load(true).getShardingTotalCount();
        for (int i = 0; i < shardingTotalCount; i++) {
            if (isRunningItem(i) && jobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(i)))) {
                result.add(i);
            }
        }
        return result;
    }
    
    private boolean isRunningItem(final int item) {
        return jobNodeStorage.isJobNodeExisted(ShardingNode.getRunningNode(item));
    }
    
    /**
     * Increase the fencing token of the job, so that the executions started from now on carry a larger one than the executions started before.
     *
     * <p>
     * It is increased whenever the sharding items are assigned again, by resharding or by failover. Sharding and failover may run on different instances
     * at the same time, so the token is increased by a compare-and-set, which the registry center serializes across all job instances, and which fails
     * for the increase which another instance has made first. The increase is retried from the value it has now, and is given up after a bounded number of
     * attempts, so that a compare-and-set which never succeeds fails the sharding instead of blocking it.
     * </p>
     *
     * @return the new fencing token
     * @throws JobSystemException if the fencing token cannot be increased within the bounded number of attempts
     */
    public long increaseFencingToken() {
        for (int attempt = 0; attempt < MAX_FENCING_TOKEN_CAS_ATTEMPTS; attempt++) {
            String current = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN);
            long result = null == current || current.isEmpty() ? 1L : Long.parseLong(current) + 1L;
            if (jobNodeStorage.compareAndSetJobNode(ShardingNode.FENCING_TOKEN, current, result, false)) {
                return result;
            }
        }
        throw new JobSystemException("Fencing token of job '%s' could not be increased after %d attempts.", jobName, MAX_FENCING_TOKEN_CAS_ATTEMPTS);
    }
    
    /**
     * Get the fence of a sharding item, which holds the fencing token and the job instance of its latest assignment, read in one step.
     *
     * @param item sharding item
     * @return fence of the sharding item
     */
    public ItemFence getItemFence(final int item) {
        return ItemFence.read(jobNodeStorage, item);
    }
    
    /**
     * Get the fencing token of the job.
     *
     * @return fencing token, which is zero if it has never been increased
     */
    public long getFencingToken() {
        String result = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN);
        return null == result || result.isEmpty() ? 0L : Long.parseLong(result);
    }
    
    /**
     * Get the job instance ID which the sharding item is assigned to by sharding.
     *
     * @param item sharding item
     * @return job instance ID, or null if the sharding item is not assigned
     */
    public String getShardingItemInstance(final int item) {
        return jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(item));
    }
    
    /**
     * Get sharding items from localhost job server.
     * 
     * @return sharding items from localhost job server
     */
    public List<Integer> getLocalShardingItems() {
        if (JobRegistry.getInstance().isShutdown(jobName) || !serverService.isAvailableServer(JobRegistry.getInstance().getJobInstance(jobName).getServerIp())) {
            return Collections.emptyList();
        }
        return getShardingItems(JobRegistry.getInstance().getJobInstance(jobName).getJobInstanceId());
    }
    
    /**
     * Query has sharding info in offline servers or not.
     * 
     * @return has sharding info in offline servers or not
     */
    public boolean hasShardingInfoInOfflineServers() {
        List<String> onlineInstances = jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT);
        int shardingTotalCount = configService.load(true).getShardingTotalCount();
        for (int i = 0; i < shardingTotalCount; i++) {
            String jobInstanceId = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(i));
            if (!onlineInstances.contains(jobInstanceId) && !isFinished(jobInstanceId)) {
                return true;
            }
        }
        return false;
    }
    
}
