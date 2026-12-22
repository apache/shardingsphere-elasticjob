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

package org.apache.shardingsphere.elasticjob.kernel.internal.server;

import com.google.common.base.Strings;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.BlockUtils;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Server service.
 */
@Slf4j
public final class ServerService {
    
    private static final int MAX_STATUS_REPLACEMENT_ATTEMPTS = 3;
    
    private final String jobName;
    
    private final JobNodeStorage jobNodeStorage;
    
    private final ServerNode serverNode;
    
    public ServerService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        serverNode = new ServerNode(jobName);
    }
    
    /**
     * Persist online status of job server, replacing the status which the server node holds now.
     *
     * <p>
     * The status is written only while the server node still holds the status which was read just before, so a status which another instance has written
     * meanwhile is not overwritten by a stale value. The status is read and written again a few times before the persisting fails.
     * </p>
     *
     * @param enabled enable server or not
     * @return status which the server node held before and the status written, null if nothing is written because the job is shut down
     * @throws JobSystemException if the status of the server node keeps changing while it is written
     */
    public ServerStatusReplacement persistOnline(final boolean enabled) {
        if (JobRegistry.getInstance().isShutdown(jobName)) {
            return null;
        }
        String node = serverNode.getServerNode(JobRegistry.getInstance().getJobInstance(jobName).getServerIp());
        String current = enabled ? ServerStatus.ENABLED.name() : ServerStatus.DISABLED.name();
        for (int attempt = 0; attempt < MAX_STATUS_REPLACEMENT_ATTEMPTS; attempt++) {
            String previous = jobNodeStorage.getJobNodeDataDirectly(node);
            if (jobNodeStorage.compareAndSetJobNode(node, previous, current)) {
                return new ServerStatusReplacement(previous, current);
            }
        }
        throw new JobSystemException("The status of the server node of job '%s' keeps changing, so it cannot be persisted.", jobName);
    }
    
    /**
     * Restore the status of the server node of this instance, which a scheduler that failed to start has replaced.
     *
     * <p>
     * The status is not restored when another instance of the server is registered, because that instance manages the status of the server.
     * Otherwise it is restored only while the server node still holds the status which that scheduler wrote, so a status which another instance has written
     * meanwhile is kept. A node which was absent before is left with the status of the scheduler, because the registry center cannot remove it only while it
     * holds that status, and an unconditional removal could remove a status which another instance has written. {@link #removeOfflineServers()} removes the node
     * once no instance of the server is left.
     * </p>
     *
     * @param replacement status which the server node held before the scheduler replaced it, and the status the scheduler wrote
     */
    public void restoreServerStatus(final ServerStatusReplacement replacement) {
        if (null == replacement.getPrevious()) {
            return;
        }
        if (hasOtherInstanceOfServer(JobRegistry.getInstance().getJobInstance(jobName))) {
            log.info("Elastic Job: another instance of the server of job `{}` is registered, so the status it manages is kept.", jobName);
            return;
        }
        if (!jobNodeStorage.compareAndSetJobNode(getServerNodePath(), replacement.getCurrent(), replacement.getPrevious())) {
            log.info("Elastic Job: the status of the server node of job `{}` has been changed by another instance, so it is kept.", jobName);
        }
    }
    
    private boolean hasOtherInstanceOfServer(final JobInstance jobInstance) {
        return jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT).stream()
                .anyMatch(each -> jobInstance.getServerIp().equals(each.split("@-@")[0]) && !jobInstance.getJobInstanceId().equals(each));
    }
    
    private String getServerNodePath() {
        return serverNode.getServerNode(JobRegistry.getInstance().getJobInstance(jobName).getServerIp());
    }
    
    /**
     * Persist online status of job server only if the server node is absent.
     *
     * <p>
     * The server node of an online instance is expected to exist, but it is removed if other instances consider this server offline,
     * for example by {@link #removeOfflineServers()} while this instance is disconnected or starting up.
     * An existing server node is never changed, because it may have been enabled or disabled by operators.
     * </p>
     *
     * @param enabled enable server or not if the server node is absent
     */
    public void persistOnlineIfAbsent(final boolean enabled) {
        if (JobRegistry.getInstance().isShutdown(jobName)) {
            return;
        }
        String serverIp = JobRegistry.getInstance().getJobInstance(jobName).getServerIp();
        if (Strings.isNullOrEmpty(jobNodeStorage.getJobNodeDataDirectly(serverNode.getServerNode(serverIp)))) {
            log.warn("Elastic Job: server node of `{}` is absent for job `{}`, restore it as {}.", serverIp, jobName, enabled ? ServerStatus.ENABLED : ServerStatus.DISABLED);
            persistOnline(enabled);
        }
    }
    
    /**
     * Judge has available servers or not.
     *
     * @return has available servers or not
     */
    public boolean hasAvailableServers() {
        List<String> servers = jobNodeStorage.getJobNodeChildrenKeys(ServerNode.ROOT);
        for (String each : servers) {
            if (isAvailableServer(each)) {
                return true;
            }
        }
        return false;
    }
    
    /**
     * Judge is available server or not.
     *
     * @param ip job server IP address
     * @return is available server or not
     */
    public boolean isAvailableServer(final String ip) {
        return isEnableServer(ip) && hasOnlineInstances(ip);
    }
    
    private boolean hasOnlineInstances(final String ip) {
        for (String each : jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT)) {
            if (JobInstance.parseServerIp(each).filter(ip::equals).isPresent()) {
                return true;
            }
        }
        return false;
    }
    
    /**
     * Judge whether the server is disabled. A server node which is absent is not disabled.
     *
     * @param ip IP of the server
     * @return whether the server is disabled
     */
    public boolean isDisabledServer(final String ip) {
        return ServerStatus.DISABLED.name().equals(jobNodeStorage.getJobNodeData(serverNode.getServerNode(ip)));
    }
    
    /**
     * Judge is server enabled or not.
     *
     * @param ip job server IP address
     * @return is server enabled or not
     */
    public boolean isEnableServer(final String ip) {
        String serverStatus = jobNodeStorage.getJobNodeData(serverNode.getServerNode(ip));
        for (int i = 0; Strings.isNullOrEmpty(serverStatus) && i < 10; i++) {
            BlockUtils.waitingShortTime();
            serverStatus = jobNodeStorage.getJobNodeData(serverNode.getServerNode(ip));
        }
        return ServerStatus.ENABLED.name().equals(serverStatus);
    }
    
    /**
     *  Remove unused server IP.
     *
     * @return num of server IP to be removed
     */
    public int removeOfflineServers() {
        AtomicInteger affectNums = new AtomicInteger();
        Collection<String> instances = jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT);
        if (instances == null || instances.isEmpty()) {
            return affectNums.get();
        }
        Collection<String> instanceIps = instances.stream().map(JobInstance::parseServerIp).filter(Optional::isPresent).map(Optional::get).collect(Collectors.toSet());
        if (instanceIps.isEmpty()) {
            return affectNums.get();
        }
        List<String> serverIps = jobNodeStorage.getJobNodeChildrenKeys(ServerNode.ROOT);
        if (serverIps == null || serverIps.isEmpty()) {
            return affectNums.get();
        }
        
        serverIps.forEach(serverIp -> {
            if (instanceIps.contains(serverIp)) {
                return;
            }
            String status = jobNodeStorage.getJobNodeDataDirectly(serverNode.getServerNode(serverIp));
            if (StringUtils.isBlank(status)) {
                return;
            }
            jobNodeStorage.removeJobNodeIfExisted(serverNode.getServerNode(serverIp));
            // An instance of the server may have come online after the instance nodes were read, and found its server node still present
            if (hasInstanceOfServer(serverIp)) {
                // The node is restored only if no other instance has written it meanwhile, so a stale status is not written over a newer one.
                jobNodeStorage.compareAndSetJobNode(serverNode.getServerNode(serverIp), null, status);
                return;
            }
            affectNums.getAndIncrement();
        });
        return affectNums.get();
    }
    
    private boolean hasInstanceOfServer(final String serverIp) {
        return jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT).stream().anyMatch(each -> serverIp.equals(each.split("@-@")[0]));
    }
    
    /**
     * Status of a server node, which a scheduler replaces when it persists its online status.
     */
    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class ServerStatusReplacement {
        
        /**
         * Status which the server node held before, null if the node was absent.
         */
        private final String previous;
        
        /**
         * Status which the scheduler wrote.
         */
        private final String current;
    }
}
