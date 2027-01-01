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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.GracefulShutdownNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.AbstractListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;

/**
 * Failover listener manager.
 */
public final class FailoverListenerManager extends AbstractListenerManager {
    
    private final String jobName;
    
    private final ConfigurationService configService;
    
    private final ShardingService shardingService;
    
    private final FailoverService failoverService;
    
    private final ExecutionService executionService;
    
    private final InstanceService instanceService;
    
    private final ConfigurationNode configNode;
    
    private final InstanceNode instanceNode;
    
    private final FailoverNode failoverNode;
    
    public FailoverListenerManager(final CoordinatorRegistryCenter regCenter, final String jobName) {
        super(regCenter, jobName);
        this.jobName = jobName;
        configService = new ConfigurationService(regCenter, jobName);
        shardingService = new ShardingService(regCenter, jobName);
        failoverService = new FailoverService(regCenter, jobName);
        executionService = new ExecutionService(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
        configNode = new ConfigurationNode(jobName);
        instanceNode = new InstanceNode(jobName);
        failoverNode = new FailoverNode(jobName);
    }
    
    @Override
    public void start() {
        addDataListener(new JobCrashedJobListener());
        addDataListener(new FailoverSettingsChangedJobListener());
        addDataListener(new LegacyCrashedRunningItemListener());
        addDataListener(new GracefulShutdownJobListener());
        addDataListener(new ReleasedRunningItemListener());
        addDataListener(new OfferedFailoverItemListener());
    }
    
    private boolean isFailoverEnabled() {
        try {
            return configService.load(true).isFailover();
        } catch (final JobConfigurationException ignored) {
            // The job configuration has been removed, so there is nothing to fail over.
            return false;
        }
    }
    
    private boolean isLabelled() {
        try {
            return !JobInstance.isBlankLabel(configService.load(true).getLabel());
        } catch (final JobConfigurationException ignored) {
            // The job configuration has been removed, so there is nothing to fail over.
            return false;
        }
    }
    
    // A job instance which cannot run the job flags the items of a job instance which is gone, whether it crashed or shut down gracefully, but does not take them over.
    // It may do so before a job instance which can run the job has looked at them. So a job instance which can run the job takes flagged items over when it comes online,
    // and after it has looked at the items of a job instance which is gone.
    private void failoverIfNecessaryForLabelledJob() {
        if (isLabelled()) {
            failoverService.failoverIfNecessary();
        }
    }
    
    /**
     * Fail over the job instances which crashed while the listener was removed, as the listener is not notified of their removal. A job instance is crashed when
     * it owns a sharding item, or the failover of one, and its instance node no longer exists. The sharding items which a job instance still executes while it
     * shuts down gracefully are not taken over, the same as the listener does.
     */
    public void replayChanges() {
        if (JobRegistry.getInstance().isShutdown(jobName)) {
            return;
        }
        if (!isFailoverEnabled()) {
            replayFailoverDisabled();
            return;
        }
        // The job may be shut down while its configuration is loaded, and then it has no job instance any more.
        JobInstance localJobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        if (null == localJobInstance) {
            return;
        }
        Set<String> registeredJobInstanceIds = instanceService.getRegisteredJobInstanceIds();
        Map<Integer, JobInstance> runningItems = executionService.getAllRunningItems();
        Set<String> ownerJobInstanceIds = new HashSet<>(failoverService.getOwnerJobInstanceIds());
        // The running node of an instance whose sharding items have been assigned again is left to the listener of the graceful shutdown node, which may have been
        // removed while the listeners were.
        runningItems.values().forEach(each -> ownerJobInstanceIds.add(each.getJobInstanceId()));
        for (String each : ownerJobInstanceIds) {
            // A job instance may come online after the registered ones were read, while the others are looked at. So it is looked at again before it is failed over,
            // as the listener does.
            if (!each.equals(localJobInstance.getJobInstanceId()) && !registeredJobInstanceIds.contains(each) && !instanceService.isJobInstanceOnline(each)) {
                failoverCrashedInstance(each);
                failoverRunningItems(each, runningItems);
            }
        }
        // The running node of a flagged sharding item may have been removed, or the item offered, while the listeners were removed.
        failoverService.failoverIfNoneClaimed();
    }
    
    // Failover may have been disabled while the listeners were removed.
    private void replayFailoverDisabled() {
        CoordinatorRegistryCenter regCenter = JobRegistry.getInstance().getRegCenter(jobName);
        String configPath = configNode.getConfigPath();
        String configValue = null == regCenter ? null : regCenter.get(configPath);
        if (null != configValue) {
            new FailoverSettingsChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, configPath, configValue));
        }
    }
    
    // The running nodes which the job instance holds of sharding items which are not assigned to it. The assigned ones are dealt with as the listener of a crashed
    // instance does, which leaves the ones of a disabled server alone.
    private void failoverRunningItems(final String jobInstanceId, final Map<Integer, JobInstance> runningItems) {
        Collection<Integer> executingItems = instanceService.getGracefulShutdownItems(jobInstanceId);
        runningItems.forEach((item, owner) -> {
            if (jobInstanceId.equals(owner.getJobInstanceId()) && !executingItems.contains(item) && !shardingService.isAssignedTo(item, jobInstanceId)
                    && executionService.isRunningOwnedBy(item, jobInstanceId)) {
                failoverService.setCrashedFailoverFlag(item, jobInstanceId);
                failoverService.failoverIfNecessary();
            }
        });
    }
    
    // The sharding items which the job instance still executes when it shuts down gracefully are not taken over by either branch below.
    // The resharding which the removal of the instance triggers assigns them again, once the instance has released their running nodes, and
    // GracefulShutdownJobListener takes them over if it never does.
    private void failoverCrashedInstance(final String jobInstanceId) {
        Collection<Integer> executingItems = instanceService.getGracefulShutdownItems(jobInstanceId);
        List<Integer> failoverItems = failoverService.getFailoveringItems(jobInstanceId);
        // Both, as the job instance may have sharding items running while a failovering node names it, such as one which is left behind.
        failoverFailoveringItems(failoverItems, executingItems, jobInstanceId);
        failoverCrashedItems(jobInstanceId, executingItems);
        // Every item of the job instance which is gone may be skipped because it is still executed, and then nothing above has taken the flagged items of others over.
        failoverIfNecessaryForLabelledJob();
        // Nor has ReleasedRunningItemListener, if it took the instance for online by a cache which had not applied the removal yet, as may happen after a reconnect.
        failoverService.failoverIfNoneClaimed();
    }
    
    private void failoverFailoveringItems(final List<Integer> failoverItems, final Collection<Integer> executingItems, final String jobInstanceId) {
        for (int each : failoverItems) {
            if (!executingItems.contains(each)) {
                failoverService.setCrashedFailoverFlagOfFailoveringItem(each, jobInstanceId);
                failoverService.failoverIfNecessary();
            }
        }
    }
    
    private void failoverCrashedItems(final String jobInstanceId, final Collection<Integer> executingItems) {
        for (int each : shardingService.getCrashedShardingItems(jobInstanceId)) {
            if (!executingItems.contains(each)) {
                failoverService.setCrashedFailoverFlag(each, jobInstanceId);
                failoverService.failoverIfNecessary();
            }
        }
    }
    
    class JobCrashedJobListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            if (!JobRegistry.getInstance().isShutdown(jobName) && Type.DELETED == event.getType() && instanceNode.isInstancePath(event.getKey()) && isFailoverEnabled()) {
                String jobInstanceId = event.getKey().substring(instanceNode.getInstanceFullPath().length() + 1);
                // The job may be shut down while its configuration is loaded, and then it has no job instance any more.
                JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
                if (null == jobInstance || jobInstanceId.equals(jobInstance.getJobInstanceId())) {
                    return;
                }
                // The event may be handled late, after the same job has been started again in the same JVM, and then the job instance is online again. It is not gone,
                // so its sharding items which are still running are not taken over.
                if (instanceService.isJobInstanceOnline(jobInstanceId)) {
                    return;
                }
                failoverCrashedInstance(jobInstanceId);
            }
        }
    }
    
    // The graceful shutdown node is ephemeral, so it is removed only once the instance which wrote it is gone, and the instance can no longer release the
    // sharding items it still executed. Their running nodes keep the resharding from running them, so they are taken over here, as the crashed items are.
    class GracefulShutdownJobListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            String gracefulShutdownPath = "/" + jobName + "/" + GracefulShutdownNode.ROOT + "/";
            if (JobRegistry.getInstance().isShutdown(jobName) || Type.DELETED != event.getType() || !event.getKey().startsWith(gracefulShutdownPath)) {
                return;
            }
            String jobInstanceId = event.getKey().substring(gracefulShutdownPath.length());
            // The job may be shut down meanwhile, and then it has no job instance any more.
            JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
            if (null == jobInstance || jobInstanceId.equals(jobInstance.getJobInstanceId())) {
                return;
            }
            // The node is also removed when the same job is started again in the same JVM, while the job instance is online again. The job instance is not gone,
            // so its sharding items which are still running are not taken over.
            if (instanceService.isJobInstanceOnline(jobInstanceId)) {
                return;
            }
            JobConfiguration jobConfig;
            try {
                jobConfig = configService.load(true);
            } catch (final JobConfigurationException ignored) {
                // The job configuration has been removed, so there is nothing to fail over.
                return;
            }
            if (!jobConfig.isFailover()) {
                return;
            }
            for (int each = 0; each < jobConfig.getShardingTotalCount(); each++) {
                if (executionService.isRunningOwnedBy(each, jobInstanceId)) {
                    failoverService.setCrashedFailoverFlag(each, jobInstanceId);
                    failoverService.failoverIfNecessary();
                }
            }
            // A job instance which cannot run the job may have flagged the items before this one looked at them, and then no running node of them is left here.
            failoverIfNecessaryForLabelledJob();
        }
    }
    
    // A claim skips the flagged sharding items which are running. An instance which shuts down claims nothing once such a sharding item has returned, so the others
    // check the flagged items again when the running node of an instance which is not online is removed. An instance which is online checks them itself.
    class ReleasedRunningItemListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            // A running node which an earlier version has written has no value, and then its owner is not known.
            if (Type.DELETED == event.getType() && !event.getValue().isEmpty() && !JobRegistry.getInstance().isShutdown(jobName) && executionService.isRunningNodePath(event.getKey())
                    && !instanceService.isJobInstanceOnlineAsCached(event.getValue()) && isFailoverEnabled()) {
                failoverService.failoverIfNoneClaimed();
            }
        }
    }
    
    // A job instance on which the job is running cannot claim, so it writes data to the flag of a sharding item which has become free again, for the others to
    // claim it. A flag is created without data. A registry center may report its creation and that write as one, so the data counts and not the type of the event.
    class OfferedFailoverItemListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            if ((Type.ADDED == event.getType() || Type.UPDATED == event.getType()) && failoverNode.isItemsPath(event.getKey()) && !event.getValue().isEmpty()
                    && !JobRegistry.getInstance().isShutdown(jobName) && isFailoverEnabled()) {
                failoverService.failoverIfNoneClaimed();
            }
        }
    }
    
    class FailoverSettingsChangedJobListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            if (configNode.isConfigPath(event.getKey()) && Type.UPDATED == event.getType() && !YamlEngine.unmarshal(event.getValue(), JobConfigurationPOJO.class).toJobConfiguration().isFailover()) {
                failoverService.removeFailoverInfo();
            }
        }
    }
    
    class LegacyCrashedRunningItemListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            if (!isCurrentInstanceOnline(event) || !isFailoverEnabled()) {
                return;
            }
            Set<JobInstance> availableJobInstances = new HashSet<>(instanceService.getAvailableJobInstances());
            if (!isTheOnlyInstance(availableJobInstances)) {
                // The other job instances may not have the label of the job, so the flagged items are waiting for this one.
                failoverIfNecessaryForLabelledJob();
                return;
            }
            Map<Integer, JobInstance> allRunningItems = executionService.getAllRunningItems();
            Map<Integer, JobInstance> allFailoveringItems = failoverService.getAllFailoveringItems();
            if (allRunningItems.isEmpty() && allFailoveringItems.isEmpty()) {
                // Nothing is left to flag, but job instances which cannot run the job and are offline now may have flagged items.
                failoverIfNecessaryForLabelledJob();
                return;
            }
            for (Entry<Integer, JobInstance> entry : allFailoveringItems.entrySet()) {
                if (isCrashed(entry.getKey(), entry.getValue())) {
                    int item = entry.getKey();
                    failoverService.setCrashedFailoverFlagDirectly(item);
                    failoverService.clearFailoveringItem(item);
                    failoverService.removeRunningNodeOwnedBy(item, entry.getValue().getJobInstanceId());
                    allRunningItems.remove(item);
                }
            }
            for (Entry<Integer, JobInstance> entry : allRunningItems.entrySet()) {
                if (isCrashed(entry.getKey(), entry.getValue())) {
                    failoverService.setCrashedFailoverFlag(entry.getKey(), entry.getValue().getJobInstanceId());
                    failoverService.removeRunningNodeOwnedBy(entry.getKey(), entry.getValue().getJobInstanceId());
                }
            }
            failoverService.failoverIfNecessary();
        }
        
        // Only an instance whose instance node is gone has crashed. An instance on a disabled server is still alive, and its sharding items are not taken over.
        // The sharding items which an instance still executes when it shuts down gracefully are not taken over either, the same as JobCrashedJobListener does.
        private boolean isCrashed(final int item, final JobInstance owner) {
            return !instanceService.isJobInstanceOnline(owner.getJobInstanceId()) && !instanceService.getGracefulShutdownItems(owner.getJobInstanceId()).contains(item);
        }
        
        private boolean isCurrentInstanceOnline(final DataChangedEvent event) {
            return Type.ADDED == event.getType() && !JobRegistry.getInstance().isShutdown(jobName) && event.getKey().endsWith(instanceNode.getLocalInstancePath());
        }
        
        private boolean isTheOnlyInstance(final Set<JobInstance> availableJobInstances) {
            return Collections.singleton(JobRegistry.getInstance().getJobInstance(jobName)).equals(availableJobInstances);
        }
    }
}
