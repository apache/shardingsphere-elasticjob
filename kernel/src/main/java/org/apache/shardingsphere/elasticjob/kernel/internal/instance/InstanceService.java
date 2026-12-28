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

package org.apache.shardingsphere.elasticjob.kernel.internal.instance;

import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.kernel.internal.trigger.TriggerNode;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Job instance service.
 */
public final class InstanceService {
    
    private final String jobName;
    
    private final JobNodeStorage jobNodeStorage;
    
    private final InstanceNode instanceNode;
    
    private final GracefulShutdownNode gracefulShutdownNode;
    
    private final TriggerNode triggerNode;
    
    private final ServerService serverService;
    
    public InstanceService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        instanceNode = new InstanceNode(jobName);
        gracefulShutdownNode = new GracefulShutdownNode();
        triggerNode = new TriggerNode(jobName);
        serverService = new ServerService(regCenter, jobName);
    }
    
    /**
     * Persist job online status.
     */
    public void persistOnline() {
        // The job may be shut down while the registry center is called, and then it has no job instance any more, so the job instance is read once, before.
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        if (null == jobInstance) {
            return;
        }
        // The comment, which readers ignore, gives each registration a value of its own, so that a removal of what another one has written does not remove it.
        jobNodeStorage.fillEphemeralJobNode(instanceNode.getInstancePath(jobInstance.getJobInstanceId()), YamlEngine.marshal(jobInstance) + "# registration: " + jobInstance.registrationId() + "\n");
    }
    
    /**
     * Remove the graceful shutdown node which an earlier scheduler of the same job in this JVM has left, which is not shutting down any more.
     *
     * <p>
     * Call it only when a scheduler registers itself, after its instance node is written, so that the other job instances, which are notified of the removal, find the
     * job instance online again and do not take its sharding items over. A restoration after a reconnection does not call it, as it may return after the job is shut down,
     * and would then remove the node of that shutdown while its sharding items are still executing.
     * </p>
     */
    public void removeGracefulShutdownNode() {
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        if (null != jobInstance) {
            jobNodeStorage.removeJobNodeIfExisted(gracefulShutdownNode.getNodePath(jobInstance.getJobInstanceId()));
        }
    }
    
    /**
     * Judge whether the job root node is existed, which stays as long as the job is registered.
     *
     * @return job root node is existed or not
     */
    public boolean isJobRootNodeExisted() {
        return jobNodeStorage.isJobRootNodeExisted();
    }
    
    /**
     * Get the full path of the node of the local job instance.
     *
     * @return path of the instance node
     */
    public String getLocalInstancePath() {
        return new JobNodePath(jobName).getFullPath(instanceNode.getLocalInstancePath());
    }
    
    /**
     * Persist job instance.
     */
    public void removeInstance() {
        jobNodeStorage.removeJobNodeIfExisted(instanceNode.getLocalInstancePath());
    }
    
    /**
     * Remove the instance node of a job instance, also after the job has been shut down, when the job registry has no job instance of it any more.
     *
     * @param jobInstanceId job instance ID
     */
    public void removeInstance(final String jobInstanceId) {
        jobNodeStorage.removeJobNodeIfExisted(instanceNode.getInstancePath(jobInstanceId));
    }
    
    /**
     * Judge whether the instance node of a job instance is existed.
     *
     * @param jobInstanceId job instance ID
     * @return instance node is existed or not
     */
    public boolean isInstanceExisted(final String jobInstanceId) {
        return jobNodeStorage.isJobNodeExisted(instanceNode.getInstancePath(jobInstanceId));
    }
    
    /**
     * Persist the graceful shutdown of the local instance, with the sharding items it is still executing.
     *
     * <p>
     * The node is ephemeral, so it disappears with the session of the registry center. The other instances read it when the instance node is removed,
     * to know that the sharding items it lists are still executed by this instance, which is shutting down gracefully, and are not to be taken over.
     * Nothing is written if the data of the job has been removed, as the node would leave a job without configuration behind.
     * </p>
     *
     * @param executingItems sharding items which are still executed by the local instance
     */
    public void persistGracefulShutdown(final Collection<Integer> executingItems) {
        persistGracefulShutdown(instanceNode.getLocalInstanceId(), executingItems);
    }
    
    /**
     * Persist the graceful shutdown of a job instance, also after the job registry has no job instance of the job any more.
     *
     * @param jobInstanceId job instance ID
     * @param executingItems sharding items which are still executed by the instance
     */
    public void persistGracefulShutdown(final String jobInstanceId, final Collection<Integer> executingItems) {
        if (!jobNodeStorage.isJobRootNodeExisted()) {
            return;
        }
        String data = executingItems.stream().map(String::valueOf).collect(Collectors.joining(","));
        jobNodeStorage.fillEphemeralJobNode(gracefulShutdownNode.getNodePath(jobInstanceId), data);
    }
    
    /**
     * Get the sharding items which are still executed by an instance which shuts down gracefully.
     *
     * @param instanceId job instance ID
     * @return sharding items which are still executed by the instance, empty if the instance did not shut down gracefully
     */
    public Collection<Integer> getGracefulShutdownItems(final String instanceId) {
        String node = gracefulShutdownNode.getNodePath(instanceId);
        if (!jobNodeStorage.isJobNodeExisted(node)) {
            return Collections.emptyList();
        }
        String data = jobNodeStorage.getJobNodeDataDirectly(node);
        if (null == data || data.isEmpty()) {
            return Collections.emptyList();
        }
        return Arrays.stream(data.split(",")).map(Integer::parseInt).collect(Collectors.toList());
    }
    
    /**
     * Judge whether a job instance is online, which is the case as long as its instance node exists, whether its server is enabled or not.
     *
     * @param jobInstanceId job instance ID
     * @return whether the job instance is online
     */
    public boolean isJobInstanceOnline(final String jobInstanceId) {
        return jobNodeStorage.isJobNodeExisted(instanceNode.getInstancePath(jobInstanceId));
    }
    
    /**
     * Judge whether the job instance is online, reading the registry center only if the cache of the job does not hold its instance node.
     *
     * @param jobInstanceId job instance ID
     * @return whether the job instance is online
     */
    public boolean isJobInstanceOnlineAsCached(final String jobInstanceId) {
        return null != jobNodeStorage.getJobNodeData(instanceNode.getInstancePath(jobInstanceId));
    }
    
    /**
     * Get available job instances.
     *
     * @return available job instances
     */
    public List<JobInstance> getAvailableJobInstances() {
        List<JobInstance> result = new LinkedList<>();
        for (String each : jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT)) {
            // TODO It's better to make it atomic
            String jobNodeData = jobNodeStorage.getJobNodeData(instanceNode.getInstancePath(each));
            if (null == jobNodeData) {
                continue;
            }
            JobInstance jobInstance = YamlEngine.unmarshal(jobNodeData, JobInstance.class);
            if (null != jobInstance && serverService.isEnableServer(jobInstance.getServerIp())) {
                result.add(jobInstance);
            }
        }
        return result;
    }
    
    /**
     * Get the IDs of the registered job instances, whether or not their servers are enabled.
     *
     * @return IDs of the registered job instances
     */
    public Set<String> getRegisteredJobInstanceIds() {
        return new HashSet<>(jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT));
    }
    
    boolean isLocalJobInstanceExisted() {
        return jobNodeStorage.isJobNodeExisted(instanceNode.getLocalInstancePath());
    }
    
    /**
     * Trigger all instances.
     */
    public void triggerAllInstances() {
        jobNodeStorage.removeJobNode(triggerNode.getTriggerRoot());
        jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT).forEach(each -> jobNodeStorage.createJobNodeIfNeeded(triggerNode.getTriggerPath(each)));
    }
}
