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
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionContextService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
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
     */
    @Override
    public void registerRunCompleted() {
        rotateNextJobInstanceIp();
    }
    
    /**
     * Judge whether the sharding item of a single sharding job is assigned to the job instance.
     *
     * <p>
     * The item is run by the instance which the rotation selects, once the rotation has been moved on at the completion of a run. Until then, and after a
     * resharding has cleared the rotation, the sharding assignment decides.
     * </p>
     *
     * @param shardingItem sharding item
     * @param jobInstanceId job instance ID
     * @return whether the sharding item is assigned to the job instance
     */
    @Override
    protected boolean isAssignedBySharding(final int shardingItem, final String jobInstanceId) {
        String nextJobInstIP = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.NEXT_JOB_INSTANCE_IP);
        if (StringUtils.isBlank(nextJobInstIP)) {
            return super.isAssignedBySharding(shardingItem, jobInstanceId);
        }
        JobInstance jobInst = JobRegistry.getInstance().getJobInstance(configService.load(true).getJobName());
        return null != jobInst && nextJobInstIP.equals(jobInst.getServerIp());
    }
    
    // The rotation moves on from the local instance. An instance which has left, for example one which is being shut down, is not among the available instances,
    // so the first available instance takes the rotation over, as the rotation would otherwise stay on an instance which no longer runs the item.
    private void rotateNextJobInstanceIp() {
        JobConfiguration jobConfig = configService.load(true);
        JobInstance jobInst = JobRegistry.getInstance().getJobInstance(jobConfig.getJobName());
        if (null == jobInst) {
            log.warn("Error! Can't find the job instance with name:{}, the rotation is handed over to the first available instance.", jobConfig.getJobName());
        }
        List<JobInstance> availJobInst = instanceService.getAvailableJobInstances();
        int nextIndex = 0;
        for (int i = 0; null != jobInst && i < availJobInst.size(); i++) {
            if (availJobInst.get(i).getServerIp().equals(jobInst.getServerIp())) {
                nextIndex = i + 1 >= availJobInst.size() ? 0 : i + 1;
                break;
            }
        }
        if (!availJobInst.isEmpty()) {
            jobNodeStorage.fillEphemeralJobNode(ShardingNode.NEXT_JOB_INSTANCE_IP, availJobInst.get(nextIndex).getServerIp());
        }
        
        if (log.isDebugEnabled()) {
            log.debug("job name: {}, next index: {}, sharding total count: {}",
                    jobConfig.getJobName(), nextIndex, jobConfig.getShardingTotalCount());
        }
    }
    
    /**
     * Get sharding contexts.
     *
     * @return sharding contexts
     */
    @Override
    public ShardingContexts getShardingContexts() {
        JobConfiguration jobConfig = configService.load(true);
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
        boolean resharded = isNeedSharding();
        if (resharded) {
            shardingService.shardingIfNecessary();
            shardingItems = shardingService.getLocalShardingItems();
        } else {
            nextJobInstIP = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.NEXT_JOB_INSTANCE_IP);
            if (StringUtils.isBlank(nextJobInstIP)) {
                shardingService.shardingIfNecessary();
                shardingItems = shardingService.getLocalShardingItems();
            } else {
                JobInstance jobInst = JobRegistry.getInstance().getJobInstance(jobConfig.getJobName());
                shardingItems = nextJobInstIP.equals(jobInst.getServerIp()) ? Collections.singletonList(0) : new ArrayList<>();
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
    
}
