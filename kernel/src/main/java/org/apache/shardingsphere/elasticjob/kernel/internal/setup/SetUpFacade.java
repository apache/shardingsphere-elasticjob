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
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.Collection;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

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
    
    private final BooleanSupplier isCurrentScheduler;
    
    public SetUpFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners) {
        this(regCenter, jobName, elasticJobListeners, () -> true, () -> null);
    }
    
    public SetUpFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners,
                       final BooleanSupplier isCurrentScheduler) {
        this(regCenter, jobName, elasticJobListeners, isCurrentScheduler, () -> null);
    }
    
    public SetUpFacade(final CoordinatorRegistryCenter regCenter, final String jobName, final Collection<ElasticJobListener> elasticJobListeners,
                       final BooleanSupplier isCurrentScheduler, final Supplier<JobScheduleController> currentController) {
        leaderService = new LeaderService(regCenter, jobName);
        serverService = new ServerService(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
        reconcileService = new ReconcileService(regCenter, jobName);
        listenerManager = new ListenerManager(regCenter, jobName, elasticJobListeners, isCurrentScheduler, currentController);
        this.jobName = jobName;
        this.regCenter = regCenter;
        this.isCurrentScheduler = isCurrentScheduler;
    }
    
    /**
     * Register start up info.
     * 
     * @param enabled enable job on startup
     */
    public void registerStartUpInfo(final boolean enabled) {
        String previousServerStatus = serverService.getServerStatus();
        boolean takenOver = false;
        boolean started = false;
        try {
            // The listeners of the job belong to the scheduler which is current now, so the listeners of an older scheduler are replaced.
            listenerManager.takeOverListeners();
            takenOver = true;
            listenerManager.startAllListeners();
            leaderService.electLeader();
            serverService.persistOnline(enabled);
            instanceService.persistOnline();
            // Other instances may have removed the server node as an offline one before the instance node was persisted
            serverService.persistOnlineIfAbsent(enabled);
            if (!reconcileService.isRunning()) {
                reconcileService.startAsync();
            }
            serverService.removeOfflineServers();
            started = true;
        } finally {
            if (!started) {
                rollbackStartUp(takenOver, previousServerStatus);
            }
        }
    }
    
    // A scheduler which fails to start must not leave its listeners and its server status behind. The takeover has removed the listeners of the scheduler it
    // replaces, so the listeners which this scheduler has started are removed, and that scheduler is not registered again by this rollback. The status of the
    // server node is restored, because an operator may have enabled or disabled the server before.
    private void rollbackStartUp(final boolean takenOver, final String previousServerStatus) {
        if (takenOver) {
            regCenter.removeConnStateListener("/" + jobName);
            regCenter.removeDataListeners("/" + jobName);
        }
        serverService.restoreServerStatus(previousServerStatus);
    }
    
    /**
     * Tear down.
     */
    public void tearDown() {
        tearDown(true);
    }
    
    /**
     * Tear down.
     *
     * @param removeListeners whether the listeners of the job are removed; only the current scheduler of the job removes them, as they are shared by all schedulers of the job
     */
    public void tearDown(final boolean removeListeners) {
        // The ownership is checked again before each removal, because the registry center can call back into the application and create a new scheduler of the job.
        if (removeListeners && isCurrentScheduler.getAsBoolean()) {
            regCenter.removeConnStateListener("/" + this.jobName);
            if (isCurrentScheduler.getAsBoolean()) {
                regCenter.removeDataListeners("/" + this.jobName);
            }
        }
        if (reconcileService.isRunning()) {
            reconcileService.stopAsync();
        }
    }
}
