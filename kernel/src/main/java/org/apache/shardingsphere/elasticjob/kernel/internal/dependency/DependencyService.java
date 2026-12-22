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

package org.apache.shardingsphere.elasticjob.kernel.internal.dependency;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Dependency service.
 *
 * <p>
 * A round of a job is one successful execution of a sharding item. The round of a job for a sharding item is the number of its rounds completed, and it is read as the
 * readiness of its downstream jobs. A sharding item is ready to run for the rounds of its upstream jobs which it has not consumed yet. Each upstream round is consumed
 * once, when the sharding item completes successfully with it, so a failed sharding item is ready again for the next round of its upstream jobs.
 * </p>
 */
public final class DependencyService {
    
    private final CoordinatorRegistryCenter regCenter;
    
    private final String jobName;
    
    private final ConfigurationService configService;
    
    private final JobNodeStorage jobNodeStorage;
    
    // The rounds which the sharding items being executed are ready for, they are consumed once the sharding items complete successfully.
    private final Map<Integer, Long> readyRounds = new ConcurrentHashMap<>();
    
    public DependencyService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.regCenter = regCenter;
        this.jobName = jobName;
        configService = new ConfigurationService(regCenter, jobName);
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
    }
    
    /**
     * Validate the dependencies of a job before its configuration is stored in the registry center.
     *
     * <p>
     * Only the upstream jobs which have been stored are checked, so a dependency on a job which has not started yet is checked when that job starts.
     * </p>
     *
     * @param regCenter registry center
     * @param jobConfig job configuration
     * @throws JobConfigurationException if the dependencies form a cycle, or a job in item mode has an upstream job of another sharding total count
     */
    public static void validate(final CoordinatorRegistryCenter regCenter, final JobConfiguration jobConfig) {
        Deque<JobConfiguration> pending = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        pending.push(jobConfig);
        while (!pending.isEmpty()) {
            JobConfiguration current = pending.pop();
            for (String each : current.getDependsOn()) {
                if (jobConfig.getJobName().equals(each)) {
                    throw new JobConfigurationException("Circular dependency found while checking job '%s', which is depended on by job '%s'.",
                            jobConfig.getJobName(), current.getJobName());
                }
                Optional<JobConfiguration> upstream = findJobConfiguration(regCenter, each);
                if (!upstream.isPresent()) {
                    continue;
                }
                if (JobDependencyMode.ITEM == current.getDependencyMode() && current.getShardingTotalCount() != upstream.get().getShardingTotalCount()) {
                    throw new JobConfigurationException("Job '%s' depends on job '%s' in item mode, so they must have the same sharding total count, but they are %s and %s.",
                            current.getJobName(), each, current.getShardingTotalCount(), upstream.get().getShardingTotalCount());
                }
                if (visited.add(each)) {
                    pending.push(upstream.get());
                }
            }
        }
    }
    
    private static Optional<JobConfiguration> findJobConfiguration(final CoordinatorRegistryCenter regCenter, final String jobName) {
        return new JobNodeStorage(regCenter, jobName).isJobNodeExisted(ConfigurationNode.ROOT)
                ? Optional.of(new ConfigurationService(regCenter, jobName).load(false))
                : Optional.empty();
    }
    
    /**
     * Retain the sharding items which are ready to run, and remember the round each of them is ready for.
     *
     * @param shardingItems sharding items to be checked
     * @return ready sharding items, empty if the job does not depend on other jobs
     */
    public Collection<Integer> retainReadyShardingItems(final Collection<Integer> shardingItems) {
        Map<Integer, Long> result = computeReadyRounds(shardingItems);
        readyRounds.clear();
        readyRounds.putAll(result);
        return result.keySet();
    }
    
    /**
     * Judge whether any sharding item of the job is ready to run.
     *
     * @return whether any sharding item is ready to run
     */
    public boolean hasReadyShardingItem() {
        List<Integer> shardingItems = IntStream.range(0, configService.load(true).getShardingTotalCount()).boxed().collect(Collectors.toList());
        return !computeReadyRounds(shardingItems).isEmpty();
    }
    
    private Map<Integer, Long> computeReadyRounds(final Collection<Integer> shardingItems) {
        JobConfiguration jobConfig = configService.load(true);
        Map<Integer, Long> result = new LinkedHashMap<>(shardingItems.size(), 1);
        if (!jobConfig.isDependent()) {
            return result;
        }
        boolean itemMode = JobDependencyMode.ITEM == jobConfig.getDependencyMode();
        long jobRound = itemMode ? 0L : findJobRound(jobConfig.getDependsOn());
        for (int each : shardingItems) {
            long round = itemMode ? findItemRound(jobConfig.getDependsOn(), each) : jobRound;
            if (round > getConsumedRound(each)) {
                result.put(each, round);
            }
        }
        return result;
    }
    
    // The round of the job is the one all sharding items of all upstream jobs have completed, so each sharding item runs once for it.
    private long findJobRound(final Collection<String> upstreamJobNames) {
        long result = Long.MAX_VALUE;
        for (String each : upstreamJobNames) {
            Optional<JobConfiguration> upstream = findJobConfiguration(regCenter, each);
            if (!upstream.isPresent()) {
                return 0L;
            }
            for (int item = 0; item < upstream.get().getShardingTotalCount(); item++) {
                result = Math.min(result, getCompletedRound(each, item));
            }
        }
        return result;
    }
    
    private long findItemRound(final Collection<String> upstreamJobNames, final int item) {
        long result = Long.MAX_VALUE;
        for (String each : upstreamJobNames) {
            result = Math.min(result, getCompletedRound(each, item));
        }
        return result;
    }
    
    /**
     * Register that a sharding item has completed successfully.
     *
     * <p>
     * The round which the sharding item was ready for is consumed, and the completed round is increased and notified to the downstream jobs,
     * if the job has any. The notification is a write to the trigger node of each downstream job, which makes the downstream job check its ready items.
     * </p>
     *
     * @param item sharding item which has completed successfully
     */
    public void registerItemSucceeded(final int item) {
        Long readyRound = readyRounds.remove(item);
        if (null != readyRound) {
            jobNodeStorage.replaceJobNode(DependencyNode.getConsumedNode(item), readyRound);
        }
        String downstreamsNode = DependencyNode.getDownstreamsNode();
        if (!jobNodeStorage.isJobNodeExisted(downstreamsNode)) {
            return;
        }
        List<String> downstreamJobNames = jobNodeStorage.getJobNodeChildrenKeys(downstreamsNode);
        if (downstreamJobNames.isEmpty()) {
            return;
        }
        long completedRound = getCompletedRound(jobName, item) + 1L;
        jobNodeStorage.replaceJobNode(DependencyNode.getCompletedNode(item), completedRound);
        for (String each : downstreamJobNames) {
            new JobNodeStorage(regCenter, each).replaceJobNode(DependencyNode.getTriggerNode(), completedRound);
        }
    }
    
    /**
     * Register the job as a downstream job of its upstream jobs, so that they notify it when their sharding items complete.
     *
     * @param upstreamJobNames names of the upstream jobs
     */
    public void registerAsDownstream(final Collection<String> upstreamJobNames) {
        for (String each : upstreamJobNames) {
            new JobNodeStorage(regCenter, each).replaceJobNode(DependencyNode.getDownstreamNode(jobName), jobName);
        }
    }
    
    /**
     * Remove the job from the downstream jobs of its upstream jobs.
     *
     * @param upstreamJobNames names of the upstream jobs
     */
    public void unregisterFromUpstreamJobs(final Collection<String> upstreamJobNames) {
        for (String each : upstreamJobNames) {
            new JobNodeStorage(regCenter, each).removeJobNodeIfExisted(DependencyNode.getDownstreamNode(jobName));
        }
    }
    
    private long getCompletedRound(final String upstreamJobName, final int item) {
        return parseRound(new JobNodeStorage(regCenter, upstreamJobName).getJobNodeDataDirectly(DependencyNode.getCompletedNode(item)));
    }
    
    private long getConsumedRound(final int item) {
        return parseRound(jobNodeStorage.getJobNodeDataDirectly(DependencyNode.getConsumedNode(item)));
    }
    
    private static long parseRound(final String value) {
        return null == value ? 0L : Long.parseLong(value);
    }
}
