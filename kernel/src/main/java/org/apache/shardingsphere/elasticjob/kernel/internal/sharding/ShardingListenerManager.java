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

import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.AbstractListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

/**
 * Sharding listener manager.
 */
public final class ShardingListenerManager extends AbstractListenerManager {
    
    private final String jobName;
    
    private final ConfigurationNode configNode;
    
    private final InstanceNode instanceNode;
    
    private final ServerNode serverNode;
    
    private final ShardingService shardingService;
    
    private final JobNodePath jobNodePath;
    
    private final ConfigurationService configService;
    
    public ShardingListenerManager(final CoordinatorRegistryCenter regCenter, final String jobName) {
        super(regCenter, jobName);
        this.jobName = jobName;
        configNode = new ConfigurationNode(jobName);
        instanceNode = new InstanceNode(jobName);
        serverNode = new ServerNode(jobName);
        shardingService = new ShardingService(regCenter, jobName);
        jobNodePath = new JobNodePath(jobName);
        configService = new ConfigurationService(regCenter, jobName);
    }
    
    @Override
    public void start() {
        addDataListener(new ShardingTotalCountChangedJobListener());
        addDataListener(new LabelChangedJobListener());
        addDataListener(new ListenServersChangedJobListener());
        addDataListener(new CronChangedAfterFinishedJobListener());
    }
    
    /**
     * Deliver the changes which may have happened while the listeners of the job were removed.
     *
     * <p>The registry center delivers no event for a change which happens while no listener of the job is registered, so the changes which the sharding depends on
     * are delivered again as if they had just happened: the instance and the server node of this JVM, and the configuration of the job. The current state is read
     * from the registry center, and a change which happened in between is then handled as an ordinary one.</p>
     */
    public void replayChanges() {
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        if (null == jobInstance) {
            return;
        }
        ListenServersChangedJobListener serversListener = new ListenServersChangedJobListener();
        serversListener.onChange(new DataChangedEvent(Type.ADDED, jobNodePath.getFullPath(instanceNode.getInstancePath(jobInstance.getJobInstanceId())), ""));
        serversListener.onChange(new DataChangedEvent(Type.UPDATED, jobNodePath.getFullPath(serverNode.getServerNode(jobInstance.getServerIp())), ""));
        CoordinatorRegistryCenter regCenter = JobRegistry.getInstance().getRegCenter(jobName);
        String configPath = jobNodePath.getConfigNodePath();
        String configValue = null == regCenter ? null : regCenter.get(configPath);
        // The configuration node is removed when the job is removed, so there is nothing to replay then.
        if (null != configValue) {
            DataChangedEvent configEvent = new DataChangedEvent(Type.UPDATED, configPath, configValue);
            new ShardingTotalCountChangedJobListener().onChange(configEvent);
            new LabelChangedJobListener().onChange(configEvent);
        }
    }
    
    private boolean isStaticallySharded() {
        try {
            if (!configService.load(true).isStaticSharding()) {
                return false;
            }
            CoordinatorRegistryCenter regCenter = JobRegistry.getInstance().getRegCenter(jobName);
            // The job is shut down if it has no registry center any more, which may happen while its configuration is loaded, and then there is nothing to reshard.
            return null == regCenter || !regCenter.getChildrenKeys(jobNodePath.getShardingNodePath()).isEmpty();
        } catch (final JobConfigurationException ignored) {
            // The job configuration has been removed, so there is nothing to reshard.
            return false;
        }
    }
    
    class CronChangedAfterFinishedJobListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            if (configNode.isConfigPath(event.getKey()) && Type.UPDATED == event.getType() && !JobRegistry.getInstance().isShutdown(jobName)
                    && !isStaticallySharded() && shardingService.hasObsoleteFinishedInstance()) {
                shardingService.setReshardingFlag();
            }
        }
    }
    
    class ShardingTotalCountChangedJobListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            if (configNode.isConfigPath(event.getKey()) && 0 != JobRegistry.getInstance().getCurrentShardingTotalCount(jobName)) {
                JobConfigurationPOJO jobConfigPOJO = YamlEngine.unmarshal(event.getValue(), JobConfigurationPOJO.class);
                // The event may carry no value once the configuration node is deleted while the job is shutting down.
                if (null == jobConfigPOJO) {
                    return;
                }
                int newShardingTotalCount = jobConfigPOJO.toJobConfiguration().getShardingTotalCount();
                if (newShardingTotalCount != JobRegistry.getInstance().getCurrentShardingTotalCount(jobName)) {
                    shardingService.setReshardingFlag();
                    JobRegistry.getInstance().setCurrentShardingTotalCount(jobName, newShardingTotalCount);
                }
            }
        }
    }
    
    class LabelChangedJobListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            if (configNode.isConfigPath(event.getKey()) && !JobRegistry.getInstance().isShutdown(jobName)) {
                JobConfigurationPOJO jobConfigPOJO = YamlEngine.unmarshal(event.getValue(), JobConfigurationPOJO.class);
                // The event may carry no value once the configuration node is deleted while the job is shutting down.
                if (null == jobConfigPOJO) {
                    return;
                }
                String newLabel = JobInstance.normalizeLabel(jobConfigPOJO.getLabel());
                // The job instances which can run the job change with its label, even if the job is sharded statically.
                if (!newLabel.equals(JobInstance.normalizeLabel(JobRegistry.getInstance().getCurrentLabel(jobName)))) {
                    shardingService.setReshardingFlag();
                    JobRegistry.getInstance().setCurrentLabel(jobName, newLabel);
                }
            }
        }
    }
    
    class ListenServersChangedJobListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            if (!JobRegistry.getInstance().isShutdown(jobName) && (isInstanceChange(event.getType(), event.getKey()) || isServerChange(event.getKey()))
                    && !isStaticallySharded() && !isFinishedInstanceRemoval(event.getType(), event.getKey())) {
                shardingService.setReshardingFlag();
            }
        }
        
        // An instance which leaves after executing the last fire of the CRON expression keeps its sharding items, so that they are not executed again.
        private boolean isFinishedInstanceRemoval(final Type eventType, final String path) {
            String instancePathPrefix = instanceNode.getInstanceFullPath() + "/";
            return Type.DELETED == eventType && path.startsWith(instancePathPrefix) && shardingService.isFinished(path.substring(instancePathPrefix.length()));
        }
        
        private boolean isInstanceChange(final Type eventType, final String path) {
            return instanceNode.isInstancePath(path) && Type.UPDATED != eventType;
        }
        
        private boolean isServerChange(final String path) {
            return serverNode.isServerPath(path);
        }
    }
}
