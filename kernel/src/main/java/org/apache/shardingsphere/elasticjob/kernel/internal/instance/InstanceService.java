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
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.kernel.internal.trigger.TriggerNode;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Job instance service.
 */
public final class InstanceService {
    
    private final JobNodeStorage jobNodeStorage;
    
    private final InstanceNode instanceNode;
    
    private final GracefulShutdownNode gracefulShutdownNode;
    
    private final TriggerNode triggerNode;
    
    private final ServerService serverService;
    
    public InstanceService(final CoordinatorRegistryCenter regCenter, final String jobName) {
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
        // A graceful shutdown node is left by an earlier scheduler of the same job in this JVM, which is not shutting down any more.
        jobNodeStorage.removeJobNodeIfExisted(gracefulShutdownNode.getNodePath(instanceNode.getLocalInstanceId()));
        jobNodeStorage.fillEphemeralJobNode(instanceNode.getLocalInstancePath(), instanceNode.getLocalInstanceValue());
    }
    
    /**
     * Persist job instance.
     */
    public void removeInstance() {
        jobNodeStorage.removeJobNodeIfExisted(instanceNode.getLocalInstancePath());
    }
    
    /**
     * Persist the graceful shutdown of the local instance, with the sharding items it is still executing.
     *
     * <p>
     * The node is ephemeral, so it disappears with the session of the registry center. The other instances read it when the instance node is removed,
     * to know that the sharding items it lists are still executed by this instance, which is shutting down gracefully, and are not to be taken over.
     * </p>
     *
     * @param executingItems sharding items which are still executed by the local instance
     */
    public void persistGracefulShutdown(final Collection<Integer> executingItems) {
        String data = executingItems.stream().map(String::valueOf).collect(Collectors.joining(","));
        jobNodeStorage.fillEphemeralJobNode(gracefulShutdownNode.getNodePath(instanceNode.getLocalInstanceId()), data);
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
