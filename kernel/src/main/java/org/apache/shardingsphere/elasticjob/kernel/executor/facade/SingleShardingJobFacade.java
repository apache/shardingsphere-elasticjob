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
    
    @Override
    public void registerJobCompleted(final ShardingContexts shardingContexts, final String jobInstanceId) {
        super.registerJobCompleted(shardingContexts, jobInstanceId);
        rotateNextJobInstanceIp();
    }
    
    @Override
    public void registerShardingItemsCompleted(final ShardingContexts shardingContexts, final String jobInstanceId) {
        super.registerShardingItemsCompleted(shardingContexts, jobInstanceId);
        // The interrupted thread removes the running nodes of items which have not started. The registry center calls of the rotation may fail for it.
        if (!Thread.currentThread().isInterrupted()) {
            rotateNextJobInstanceIp();
        }
    }
    
    private void rotateNextJobInstanceIp() {
        JobConfiguration jobConfig = configService.load(true);
        JobInstance jobInst = JobRegistry.getInstance().getJobInstance(jobConfig.getJobName());
        if (null == jobInst) {
            log.warn("Error! Can't find the job instance with name:{}", jobConfig.getJobName());
            return;
        }
        Integer nextIndex = null;
        List<JobInstance> availJobInst = getEligibleJobInstances(jobConfig.getLabel());
        for (int i = 0; i < availJobInst.size(); i++) {
            JobInstance temp = availJobInst.get(i);
            if (temp.getServerIp().equals(jobInst.getServerIp())) {
                nextIndex = i + 1;
                break;
            }
        }
        if (nextIndex != null) {
            nextIndex = nextIndex >= availJobInst.size() ? 0 : nextIndex;
            jobNodeStorage.fillEphemeralJobNode("next-job-instance-ip", availJobInst.get(nextIndex).getServerIp());
        }
        
        if (log.isDebugEnabled()) {
            log.debug("job name: {}, next index: {}, sharding total count: {}",
                    jobConfig.getJobName(), nextIndex, jobConfig.getShardingTotalCount());
        }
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
            nextJobInstIP = jobNodeStorage.getJobNodeDataDirectly("next-job-instance-ip");
            if (StringUtils.isBlank(nextJobInstIP) || isNotEligibleServerIp(nextJobInstIP, jobConfig.getLabel())) {
                shardingService.shardingIfNecessary();
                shardingItems = shardingService.getLocalShardingItems();
            } else {
                JobInstance jobInst = JobRegistry.getInstance().getJobInstance(jobConfig.getJobName());
                shardingItems = nextJobInstIP.equals(jobInst.getServerIp()) && jobInst.isEligibleFor(jobConfig.getLabel()) ? Collections.singletonList(0) : new ArrayList<>();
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
