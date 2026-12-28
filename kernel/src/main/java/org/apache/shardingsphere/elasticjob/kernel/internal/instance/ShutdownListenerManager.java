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

import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.AbstractListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ListenerNotifierManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.LeftRegistryCenterCleanup;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.SchedulerFacade;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.util.OptionalLong;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Job instance shutdown listener manager.
 *
 * <p>Removing the local instance node is how a job instance is asked to shut down, but the registry center also removes it when the session expires.
 * The removal may be noticed before the connection loss, so the job instance only shuts down if the instance node is still missing after
 * {@link #SHUTDOWN_CONFIRMATION_DELAY_MILLISECONDS} and the registry center connection stayed available in the meantime.
 * Otherwise the job instance registers itself again once reconnected.</p>
 */
@Slf4j
public final class ShutdownListenerManager extends AbstractListenerManager {
    
    /**
     * Delay in milliseconds before confirming the removal of the local instance node.
     *
     * <p>It has to be long enough for the connection state change, which follows the removal of the instance node of an expired session, to be noticed.</p>
     */
    public static final long SHUTDOWN_CONFIRMATION_DELAY_MILLISECONDS = 3000L;
    
    private final String jobName;
    
    private final InstanceNode instanceNode;
    
    private final InstanceService instanceService;
    
    private final SchedulerFacade schedulerFacade;
    
    private final ScheduledExecutorService confirmationScheduler;
    
    private final Supplier<JobScheduleController> currentController;
    
    public ShutdownListenerManager(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this(regCenter, jobName, () -> JobRegistry.getInstance().getJobScheduleController(jobName));
    }
    
    /**
     * Construct the manager of a scheduler of the job.
     *
     * @param regCenter registry center
     * @param jobName job name
     * @param currentController controller of the scheduler which owns this manager
     */
    public ShutdownListenerManager(final CoordinatorRegistryCenter regCenter, final String jobName, final Supplier<JobScheduleController> currentController) {
        super(regCenter, jobName);
        this.jobName = jobName;
        instanceNode = new InstanceNode(jobName);
        instanceService = new InstanceService(regCenter, jobName);
        schedulerFacade = new SchedulerFacade(regCenter, jobName);
        confirmationScheduler = ListenerNotifierManager.getInstance().getJobNotifyScheduler(jobName);
        this.currentController = currentController;
    }
    
    @Override
    public void start() {
        addDataListener(new InstanceShutdownStatusJobListener());
    }
    
    /**
     * Act on a removal of the local instance node which happened while the listener was removed.
     */
    public void replayChanges() {
        // The node of a job which has been removed is not an instance which is asked to shut down.
        if (!JobRegistry.getInstance().isShutdown(jobName) && instanceService.isJobRootNodeExisted() && !instanceService.isLocalJobInstanceExisted()) {
            new InstanceShutdownStatusJobListener().onChange(new DataChangedEvent(Type.DELETED, instanceService.getLocalInstancePath(), ""));
        }
    }
    
    private void scheduleShutdownConfirmation(final long connectionVersion) {
        try {
            confirmationScheduler.schedule(() -> confirmShutdown(connectionVersion), SHUTDOWN_CONFIRMATION_DELAY_MILLISECONDS, TimeUnit.MILLISECONDS);
        } catch (final RejectedExecutionException ignore) {
            log.debug("Elastic job: job '{}' is shutting down, ignore the removal of its instance.", jobName);
        }
    }
    
    private void confirmShutdown(final long connectionVersion) {
        try {
            if (isLocalInstanceRemovalConfirmed(connectionVersion)) {
                JobScheduleController owner = currentController.get();
                // A scheduler of the job which was created after this one owns the job instance now, so the instance is not shut down.
                if (null == owner || JobRegistry.getInstance().getJobScheduleController(jobName) != owner) {
                    log.info("Elastic job: instance of job '{}' was removed, but another scheduler of the job is running, keep it running.", jobName);
                    return;
                }
                if (LeftRegistryCenterCleanup.isRemovingNodesOfOtherThan(jobName, owner)) {
                    log.info("Elastic job: instance of job '{}' may have been removed by the cleanup of an earlier scheduler, check again later.", jobName);
                    scheduleShutdownConfirmation(connectionVersion);
                    return;
                }
                // The node is read again, as such a cleanup writes the node again before it is over.
                if (!isLocalInstanceRemovalConfirmed(connectionVersion)) {
                    return;
                }
                log.info("Elastic job: instance of job '{}' was removed from registry center, shutting it down.", jobName);
                schedulerFacade.shutdownInstance(owner);
            } else {
                log.debug("Elastic job: removal of the instance of job '{}' is not confirmed, keep it running.", jobName);
            }
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.error("Elastic job: failed to confirm the removal of the instance of job '{}'.", jobName, ex);
        }
    }
    
    private boolean isLocalInstanceRemovalConfirmed(final long connectionVersion) {
        if (JobRegistry.getInstance().isShutdown(jobName) || !isConnectionUnchanged(connectionVersion)) {
            return false;
        }
        boolean localInstanceExisted = instanceService.isLocalJobInstanceExisted();
        // A failed read also reports the node as missing, so it only counts if the connection stayed available during the read.
        return !localInstanceExisted && isConnectionUnchanged(connectionVersion);
    }
    
    private boolean isConnectionUnchanged(final long connectionVersion) {
        OptionalLong currentConnectionVersion = JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName);
        return currentConnectionVersion.isPresent() && connectionVersion == currentConnectionVersion.getAsLong();
    }
    
    class InstanceShutdownStatusJobListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            if (JobRegistry.getInstance().isShutdown(jobName) || !isRemoveInstance(event.getKey(), event.getType())) {
                return;
            }
            // Take the connection version before checking whether the job is paused, so that a connection change after this point is noticed by the confirmation.
            OptionalLong connectionVersion = JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName);
            JobScheduleController owner = currentController.get();
            if (connectionVersion.isPresent() && null != owner && JobRegistry.getInstance().getJobScheduleController(jobName) == owner && !owner.isPaused()) {
                scheduleShutdownConfirmation(connectionVersion.getAsLong());
            }
        }
        
        private boolean isRemoveInstance(final String path, final Type eventType) {
            return instanceNode.isLocalInstancePath(path) && Type.DELETED == eventType;
        }
    }
}
