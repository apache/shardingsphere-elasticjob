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

package org.apache.shardingsphere.elasticjob.kernel.executor.facade;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionContextService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.FireTimeTolerance;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ItemFence;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;

import lombok.extern.slf4j.Slf4j;

/**
 * Single Sharding Job facade.
 */
@Slf4j
public final class SingleShardingJobFacade extends AbstractJobFacade {
    
    private final ConfigurationService configService;
    
    private final ShardingService shardingService;
    
    private final ExecutionContextService executionContextService;
    
    private final ExecutionService executionService;
    
    private final FailoverService failoverService;
    
    private final Collection<ElasticJobListener> elasticJobListeners;
    
    private final JobNodeStorage jobNodeStorage;
    
    private final InstanceService instanceService;
    
    // The fence of the sharding item when the run began, from which the rotation moves on at the completion of the run.
    private volatile String fenceAtRunStart;
    
    public SingleShardingJobFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners,
                                   final TracingConfiguration<?> tracingConfig) {
        this(regCenter, jobName, elasticJobListeners, null == tracingConfig ? Collections.emptyList() : Collections.singletonList(tracingConfig), true);
    }
    
    private SingleShardingJobFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners,
                                    final Collection<TracingConfiguration<?>> tracingConfigs, final boolean collectionMarker) {
        super(regCenter, jobName, elasticJobListeners, tracingConfigs);
        
        configService = new ConfigurationService(regCenter, jobName);
        shardingService = new ShardingService(regCenter, jobName);
        executionContextService = new ExecutionContextService(regCenter, jobName);
        executionService = new ExecutionService(regCenter, jobName);
        failoverService = new FailoverService(regCenter, jobName);
        this.elasticJobListeners = elasticJobListeners.stream().sorted(Comparator.comparingInt(ElasticJobListener::order)).collect(Collectors.toList());
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
    }
    
    /**
     * Create a single sharding job facade with multiple tracing configurations.
     *
     * @param regCenter registry center
     * @param jobName job name
     * @param elasticJobListeners job listeners
     * @param tracingConfigs tracing configurations
     * @return single sharding job facade
     */
    public static SingleShardingJobFacade createWithTracingConfigurations(final CoordinatorRegistryCenter regCenter, final String jobName,
                                                                          final Collection<ElasticJobListener> elasticJobListeners,
                                                                          final Collection<TracingConfiguration<?>> tracingConfigs) {
        return new SingleShardingJobFacade(regCenter, jobName, elasticJobListeners, tracingConfigs, true);
    }
    
    /**
     * Move on to the next job instance, once the run and its misfired executions have completed.
     *
     * <p>
     * The next job instance is not moved on at each completion, as a misfired execution of the run would then run on an instance which the rotation has
     * already left. The rotation of the job keeps selecting the instance of the run until the run has completed.
     * </p>
     *
     * @param localJobInstanceId ID of the local job instance, read when the run started, or null if it was not registered then
     */
    @Override
    public void registerRunCompleted(final String localJobInstanceId) {
        rotateNextJobInstance(localJobInstanceId);
    }
    
    // The rotation moves on from the local instance, which is the one the run was started on. Instances are told apart by their IDs, as several of them can have the
    // same server IP. The local instance is skipped even if it is still listed as
    // available, as it may be shutting down and no longer in the registry. When it is not listed, the rotation starts from the first available instance.
    // The rotation is left as it is when no other instance is available, and when the local instance cannot run the job, as it is not part of the rotation then.
    // The fence of the sharding item is moved from the value the run started with, by a compare-and-set. A resharding in between has changed the fence, so the
    // rotation does not overwrite the assignment which the resharding has made.
    private void rotateNextJobInstance(final String localJobInstanceId) {
        JobConfiguration jobConfig = configService.load(true);
        JobInstance localJobInstance = JobRegistry.getInstance().getJobInstance(jobConfig.getJobName());
        if (null != localJobInstance && !localJobInstance.isEligibleFor(jobConfig.getLabel())) {
            return;
        }
        if (null == localJobInstanceId) {
            log.warn("Error! Can't find the job instance with name:{}, the rotation moves on to an available instance other than the local one, if any.",
                    jobConfig.getJobName());
        }
        List<JobInstance> availJobInst = getEligibleJobInstances(jobConfig.getLabel());
        int size = availJobInst.size();
        int start = 0;
        for (int i = 0; null != localJobInstanceId && i < size; i++) {
            if (localJobInstanceId.equals(availJobInst.get(i).getJobInstanceId())) {
                start = i + 1;
                break;
            }
        }
        for (int i = 0; i < size; i++) {
            JobInstance next = availJobInst.get((start + i) % size);
            if (!next.getJobInstanceId().equals(localJobInstanceId)) {
                String nextServerIp = next.getServerIp();
                long fencingToken = shardingService.increaseFencingToken();
                String fence = ItemFence.format(fencingToken, next.getJobInstanceId());
                if (!jobNodeStorage.compareAndSetJobNode(ShardingNode.getFenceNode(0), fenceAtRunStart, fence, false)) {
                    log.warn("Job '{}' is not rotated, as its sharding item has been assigned again since the run began.", jobConfig.getJobName());
                    return;
                }
                writeNextServerIp(nextServerIp);
                // A sharding which has replaced the fence since may have removed the server IP before it was written, so it is removed again. A fence which cannot be read
                // does not tell that it has been replaced.
                String currentFence = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(0));
                if (null != currentFence && !fence.equals(currentFence)) {
                    jobNodeStorage.removeJobNodeIfEquals(ShardingNode.NEXT_JOB_INSTANCE_IP, nextServerIp);
                }
                if (log.isDebugEnabled()) {
                    log.debug("job name: {}, next server IP: {}, sharding total count: {}",
                            jobConfig.getJobName(), nextServerIp, jobConfig.getShardingTotalCount());
                }
                return;
            }
        }
    }
    
    // The server IP is recorded before it is written, so that one which this version has written is never taken for one of a version without fences. The one which is replaced
    // stays recorded until the server IP is read back, as it can be read until then, also when the write is lost, for example as the connection is.
    private void writeNextServerIp(final String nextServerIp) {
        String previousServerIp = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.NEXT_JOB_INSTANCE_IP);
        jobNodeStorage.fillJobNode(ShardingNode.FENCED_NEXT_JOB_INSTANCE_IP, null == previousServerIp ? nextServerIp : previousServerIp + "," + nextServerIp);
        jobNodeStorage.fillEphemeralJobNode(ShardingNode.NEXT_JOB_INSTANCE_IP, nextServerIp);
        if (nextServerIp.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.NEXT_JOB_INSTANCE_IP))) {
            jobNodeStorage.fillJobNode(ShardingNode.FENCED_NEXT_JOB_INSTANCE_IP, nextServerIp);
        }
    }
    
    // The fence of the item names the instance which holds it. The holder is unavailable once it has left: the rotation is left on the only available instance, so
    // no other instance reshards the job when that instance leaves.
    private boolean isRotationHolderUnavailable() {
        String fence = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(0));
        if (StringUtils.isBlank(fence)) {
            return false;
        }
        String holder = ItemFence.parse(fence).getJobInstanceId();
        // A fence without a job instance has been left by a sharding which assigned the item to none. A holder which has left after its last fire does not reshard the job,
        // so that an instance which fires later does not execute the last fire again.
        return !holder.isEmpty() && instanceService.getAvailableJobInstances().stream().noneMatch(each -> Objects.equals(holder, each.getJobInstanceId()))
                && !shardingService.isFinished(holder) && !shardingService.isFenceLeftBehind(0);
    }
    
    // The rotation writes the fence before the server IP of the next job instance, and a sharding removes the server IP before it replaces the fence, so the two can disagree when a
    // run completes while the job is sharded. The fence decides then, as only the job instance which it names can execute the sharding item. A fence which a version without
    // fences has left behind tells nothing, and the server IP decides, as in that version.
    private boolean isNextJobInstance(final JobInstance jobInstance, final String nextJobInstanceServerIp) {
        String holder = StringUtils.isBlank(fenceAtRunStart) ? "" : ItemFence.parse(fenceAtRunStart).getJobInstanceId();
        return holder.isEmpty() || shardingService.isFenceLeftBehind(0)
                ? nextJobInstanceServerIp.equals(jobInstance.getServerIp())
                : holder.equals(jobInstance.getJobInstanceId());
    }
    
    // The rotation of the run moves on from the fence which the job instance has taken back, if any.
    private void takeBack(final List<Integer> shardingItems, final JobInstance jobInstance) {
        if (null == jobInstance || shardingItems.isEmpty()) {
            return;
        }
        String taken = shardingService.takeBackShardingItems(shardingItems, jobInstance.getJobInstanceId()).get(0);
        if (null != taken) {
            fenceAtRunStart = taken;
        }
    }
    
    private void moveOnFromOwnFence(final List<Integer> shardingItems, final JobInstance jobInstance) {
        if (null == jobInstance || shardingItems.isEmpty()) {
            return;
        }
        String fence = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(0));
        if (!StringUtils.isBlank(fence) && jobInstance.getJobInstanceId().equals(ItemFence.parse(fence).getJobInstanceId())) {
            fenceAtRunStart = fence;
        }
    }
    
    // A version without fences which rotates the job writes the server IP only, so the fence reads as left behind, unless the server IP is one which the rotation of this
    // version has recorded. The fence then names the job instance of the last sharding, while the server IP names another server, so the job instance of that server takes
    // the item over, and the one which the fence names leaves it to it. Only a fence which has not been written since the sharding is left that way.
    private void takeOverIfRotationIsNotRecognized(final JobInstance jobInstance, final String nextServerIp) {
        if (!nextServerIp.equals(jobInstance.getServerIp()) || shardingService.isFenceLeftBehind(0)) {
            return;
        }
        String shardingToken = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceMarkerNode(0));
        String fence = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(0));
        // The server IP is read again after the fence, as a sharding removes it before it removes the sharding flag.
        if (null == shardingToken || StringUtils.isBlank(fence) || isNeedSharding() || !nextServerIp.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.NEXT_JOB_INSTANCE_IP))
                || executionService.hasRunningItems(Collections.singletonList(0))) {
            return;
        }
        ItemFence itemFence = ItemFence.parse(fence);
        if (shardingToken.equals(String.valueOf(itemFence.getFencingToken())) && instanceService.getAvailableJobInstances().stream()
                .anyMatch(each -> each.getJobInstanceId().equals(itemFence.getJobInstanceId()) && !nextServerIp.equals(each.getServerIp()))) {
            String taken = shardingService.replaceFence(0, fence, jobInstance.getJobInstanceId());
            if (null != taken) {
                fenceAtRunStart = taken;
            }
        }
    }
    
    private boolean isSelectedByRotation(final JobInstance jobInstance, final String nextServerIp, final String jobLabel) {
        takeOverIfRotationIsNotRecognized(jobInstance, nextServerIp);
        return !isLeftToNextServer(jobInstance, nextServerIp, jobLabel) && isNextJobInstance(jobInstance, nextServerIp);
    }
    
    // The counterpart of takeOverIfRotationIsNotRecognized, for the job instance which the fence names.
    private boolean isLeftToNextServer(final JobInstance jobInstance, final String nextServerIp, final String jobLabel) {
        if (nextServerIp.equals(jobInstance.getServerIp()) || StringUtils.isBlank(fenceAtRunStart)) {
            return false;
        }
        ItemFence itemFence = ItemFence.parse(fenceAtRunStart);
        return itemFence.getJobInstanceId().equals(jobInstance.getJobInstanceId())
                && String.valueOf(itemFence.getFencingToken()).equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceMarkerNode(0)))
                && getEligibleJobInstances(jobLabel).stream().anyMatch(each -> nextServerIp.equals(each.getServerIp()));
    }
    
    private List<JobInstance> getEligibleJobInstances(final String jobLabel) {
        return instanceService.getAvailableJobInstances().stream().filter(each -> each.isEligibleFor(jobLabel)).collect(Collectors.toList());
    }
    
    // The job instance which is next in turn may not run the job any more, so nobody would run it if its server IP was waited for.
    private boolean isNotEligibleServerIp(final String serverIp, final String jobLabel) {
        return !JobInstance.isBlankLabel(jobLabel) && getEligibleJobInstances(jobLabel).stream().noneMatch(each -> serverIp.equals(each.getServerIp()));
    }
    
    /**
     * Get sharding contexts.
     *
     * @return sharding contexts
     */
    @Override
    protected ShardingContexts createShardingContexts() {
        return createShardingContexts(null, FireTimeTolerance.UNRESOLVED);
    }
    
    @Override
    protected ShardingContexts createShardingContexts(final long scheduledFireTime) {
        return createShardingContexts(Long.valueOf(scheduledFireTime), FireTimeTolerance.UNRESOLVED);
    }
    
    @Override
    protected ShardingContexts createShardingContexts(final long scheduledFireTime, final long sameFireTimeToleranceMilliseconds) {
        return createShardingContexts(Long.valueOf(scheduledFireTime), sameFireTimeToleranceMilliseconds);
    }
    
    private ShardingContexts createShardingContexts(final Long scheduledFireTime, final long sameFireTimeToleranceMilliseconds) {
        JobConfiguration jobConfig = configService.load(true);
        // Read before the sharding of the run, so that a resharding of the run also keeps the rotation from overwriting its assignment.
        fenceAtRunStart = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(0));
        boolean isFailover = jobConfig.isFailover();
        if (isFailover) {
            List<Integer> failoverShardingItems = failoverService.getLocalFailoverItems();
            if (!failoverShardingItems.isEmpty()) {
                ShardingContexts result = executionContextService.getJobShardingContext(failoverShardingItems, ExecutionType.FAILOVER);
                postShardingEvent(result, false);
                return result;
            }
        }
        
        List<Integer> shardingItems;
        String nextJobInstIP = null;
        // The item is held by the instance which the rotation or the sharding has assigned it to. When that instance is no longer available, the rotation has been
        // left on it, and no other instance reshards the job for it, so the job is resharded from here, at this fire, rather than at the next reconcile.
        if (isRotationHolderUnavailable()) {
            shardingService.setReshardingFlagDirectly();
        }
        boolean resharded = isNeedSharding();
        if (resharded) {
            shardingIfNecessary(scheduledFireTime, sameFireTimeToleranceMilliseconds);
            shardingItems = shardingService.getLocalShardingItems();
            // The rotation of this run moves on from the assignment which the sharding has made to the local job instance.
            moveOnFromOwnFence(shardingItems, JobRegistry.getInstance().getJobInstance(jobConfig.getJobName()));
        } else {
            nextJobInstIP = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.NEXT_JOB_INSTANCE_IP);
            if (StringUtils.isBlank(nextJobInstIP) || isNotEligibleServerIp(nextJobInstIP, jobConfig.getLabel())) {
                shardingIfNecessary(scheduledFireTime, sameFireTimeToleranceMilliseconds);
                shardingItems = shardingService.getLocalShardingItems();
                takeBack(shardingItems, JobRegistry.getInstance().getJobInstance(jobConfig.getJobName()));
            } else {
                // Read after the server IP, which the rotation writes after the fence. The rotation of this run moves on from it.
                fenceAtRunStart = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(0));
                JobInstance jobInst = JobRegistry.getInstance().getJobInstance(jobConfig.getJobName());
                shardingItems = jobInst.isEligibleFor(jobConfig.getLabel()) && isSelectedByRotation(jobInst, nextJobInstIP, jobConfig.getLabel())
                        ? new ArrayList<>(Collections.singletonList(0))
                        : new ArrayList<>();
            }
        }
        if (log.isDebugEnabled()) {
            log.debug("job name: {}, sharding items: {}, nextJobInstIP: {}, sharding total count: {}, isFailover: {}",
                    jobConfig.getJobName(), shardingItems, nextJobInstIP, jobConfig.getShardingTotalCount(), isFailover);
        }
        
        if (isFailover) {
            shardingItems.removeAll(failoverService.getLocalTakeOffItems());
        }
        shardingItems.removeAll(executionService.getDisabledItems(shardingItems));
        ShardingContexts result = executionContextService.getJobShardingContext(shardingItems);
        postShardingEvent(result, resharded);
        return result;
    }
    
    private void shardingIfNecessary(final Long scheduledFireTime, final long sameFireTimeToleranceMilliseconds) {
        if (null == scheduledFireTime) {
            shardingService.shardingIfNecessary();
        } else if (FireTimeTolerance.UNRESOLVED == sameFireTimeToleranceMilliseconds) {
            shardingService.shardingIfNecessary(scheduledFireTime);
        } else {
            shardingService.shardingIfNecessary(scheduledFireTime, sameFireTimeToleranceMilliseconds);
        }
    }
    
}
