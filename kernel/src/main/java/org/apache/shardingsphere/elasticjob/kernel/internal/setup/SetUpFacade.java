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

package org.apache.shardingsphere.elasticjob.kernel.internal.setup;

import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.reconcile.ReconcileService;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Collection;

/**
 * Set up facade.
 */
public final class SetUpFacade {
    
    private final LeaderService leaderService;
    
    private final ServerService serverService;
    
    private final InstanceService instanceService;
    
    private final ReconcileService reconcileService;
    
    private final ListenerManager listenerManager;
    
    /**
     * JobName.
     */
    private final String jobName;
    
    /**
     * Registry center.
     */
    private final CoordinatorRegistryCenter regCenter;
    
    public SetUpFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners) {
        leaderService = new LeaderService(regCenter, jobName);
        serverService = new ServerService(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
        reconcileService = new ReconcileService(regCenter, jobName);
        listenerManager = new ListenerManager(regCenter, jobName, elasticJobListeners);
        this.jobName = jobName;
        this.regCenter = regCenter;
    }
    
    /**
     * Register start up info.
     * 
     * @param enabled enable job on startup
     */
    public void registerStartUpInfo(final boolean enabled) {
        listenerManager.startAllListeners();
        leaderService.electLeader();
        serverService.persistOnline(enabled);
        instanceService.persistOnline();
        instanceService.removeGracefulShutdownNode();
        // Other instances may have removed the server node as an offline one before the instance node was persisted
        serverService.persistOnlineIfAbsent(enabled);
        if (!reconcileService.isRunning()) {
            reconcileService.startAsync();
        }
        serverService.removeOfflineServers();
    }
    
    /**
     * Check the ready sharding items of the job, and trigger it if any is ready.
     */
    public void checkReadyShardingItems() {
        listenerManager.checkReadyShardingItems();
    }
    
    /**
     * Stop the periodic synchronization of the upstream jobs.
     */
    public void stopDependencyListeners() {
        listenerManager.stopDependencyListeners();
    }
    
    /**
     * Stop restoring the job after reconnections, and wait for the restoration which is running.
     */
    public void stopRestoration() {
        listenerManager.stopRestoration();
    }
    
    /**
     * Judge whether the job is still being restored after a reconnection.
     *
     * @return whether a restoration is running, or waits for its turn, on a thread other than the calling one
     */
    public boolean isRestoring() {
        return listenerManager.isRestoring();
    }
    
    /**
     * Tell that the shutdown of the job is finished, so that a restoration which it did not wait for can remove what it has written since.
     */
    public void shutdownFinished() {
        listenerManager.shutdownFinished();
    }
    
    /**
     * Tear down.
     */
    public void tearDown() {
        listenerManager.stopDependencyListeners();
        regCenter.removeConnStateListener("/" + this.jobName);
        regCenter.removeDataListeners("/" + this.jobName);
        if (reconcileService.isRunning()) {
            reconcileService.stopAsync();
        }
    }
}
