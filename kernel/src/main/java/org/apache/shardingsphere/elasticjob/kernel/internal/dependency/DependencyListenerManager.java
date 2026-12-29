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

import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.AbstractListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ListenerNotifierManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Dependency listener manager.
 *
 * <p>
 * It triggers a dependent job when its upstream jobs complete a round. It also keeps the job registered with its upstream jobs as their downstream job. An upstream
 * job is watched, so that the job is registered with it as soon as the upstream job is set up, and the upstream jobs are synchronized periodically, for the watches
 * which are not in effect. The registration is changed when the upstream jobs of the job are changed.
 * </p>
 */
@Slf4j
public final class DependencyListenerManager extends AbstractListenerManager {
    
    // The upstream jobs are synchronized again at this interval, so that a registration which failed or could not be watched is made within a minute.
    private static final long UPSTREAM_SYNCHRONIZATION_MINUTES = 1L;
    
    private final CoordinatorRegistryCenter regCenter;
    
    private final String jobName;
    
    private final DependencyNode dependencyNode;
    
    private final DependencyService dependencyService;
    
    private final String configPath;
    
    // The upstream jobs of the job, which are replaced when the configuration of the job is changed.
    private volatile Set<String> upstreamJobNames = Collections.emptySet();
    
    // A watch cannot be removed, so an upstream job which is no longer one of the upstream jobs of the job is only ignored.
    private final Set<String> watchedUpstreamJobNames = ConcurrentHashMap.newKeySet();
    
    // The periodic synchronization of the upstream jobs, which only a job with upstream jobs has. It is cancelled when the job is torn down.
    private ScheduledFuture<?> upstreamSynchronization;
    
    // Set when the scheduler which owns this manager is torn down, because the job is shut down, another scheduler of the job replaces it, or it fails to start. The
    // watches of the upstream jobs cannot be removed, and the job lives on with the other scheduler when it is replaced, so a stopped manager ignores them.
    private volatile boolean stopped;
    
    // Set when the ready sharding items of the job could not be checked, so that the periodic synchronization checks them again.
    private volatile boolean readyShardingItemsPending;
    
    public DependencyListenerManager(final CoordinatorRegistryCenter regCenter, final String jobName) {
        super(regCenter, jobName);
        this.regCenter = regCenter;
        this.jobName = jobName;
        dependencyNode = new DependencyNode(jobName);
        dependencyService = new DependencyService(regCenter, jobName);
        configPath = new JobNodePath(jobName).getConfigNodePath();
    }
    
    @Override
    public void start() {
        addDataListener(new JobDataListener());
        synchronizeUpstreamJobs();
    }
    
    // The caller is either the start of the listeners or the notification of a changed configuration, so the upstream jobs are synchronized one at a time.
    // It returns whether the job has been registered with an upstream job, in which case the caller checks the ready sharding items. They are not checked while this
    // monitor is held: triggering the job takes the lock of the schedule controller, and stop() takes this monitor under the job lock, which the Quartz shutdown plugins
    // take while they hold the lock of the schedule controller. A thread which waited for the controller while it held this monitor could deadlock with a shutdown.
    private synchronized boolean syncUpstreamJobNames(final Collection<String> names) {
        Set<String> latest = new LinkedHashSet<>(names);
        for (String each : upstreamJobNames) {
            if (!latest.contains(each)) {
                dependencyService.unregisterFromUpstreamJobs(Collections.singletonList(each));
            }
        }
        upstreamJobNames = latest;
        Executor executor = ListenerNotifierManager.getInstance().getJobNotifyExecutor(jobName);
        for (String each : latest) {
            // An upstream job is recorded as watched only once it is watched, so that a failure to watch it is made again by the next synchronization.
            if (!watchedUpstreamJobNames.contains(each)) {
                regCenter.watch("/" + each, new UpstreamDataListener(each), executor);
                watchedUpstreamJobNames.add(each);
            }
        }
        // The rounds which the upstream jobs completed while the job was not registered with them are counted, so the ready sharding items are checked then.
        boolean result = dependencyService.registerAsDownstream(latest);
        if (latest.isEmpty()) {
            cancelUpstreamSynchronization();
        } else {
            scheduleUpstreamSynchronization();
        }
        return result;
    }
    
    // The schedule of the job keeps a thread while it has tasks, so only a job with upstream jobs schedules the synchronization, and it is scheduled once.
    private synchronized void scheduleUpstreamSynchronization() {
        ScheduledExecutorService scheduler = ListenerNotifierManager.getInstance().getJobNotifyScheduler(jobName);
        if (!stopped && null == upstreamSynchronization && null != scheduler) {
            upstreamSynchronization = scheduler.scheduleWithFixedDelay(this::synchronizeUpstreamJobsPeriodically, UPSTREAM_SYNCHRONIZATION_MINUTES, UPSTREAM_SYNCHRONIZATION_MINUTES, TimeUnit.MINUTES);
        }
    }
    
    /**
     * Stop the periodic synchronization of the upstream jobs, as the job is torn down, so that its thread does not keep running it.
     */
    public synchronized void stop() {
        stopped = true;
        cancelUpstreamSynchronization();
    }
    
    // The periodic synchronization is cancelled once the job has no upstream jobs, so that a job which depends on none keeps no thread.
    private synchronized void cancelUpstreamSynchronization() {
        if (null != upstreamSynchronization) {
            upstreamSynchronization.cancel(false);
            upstreamSynchronization = null;
        }
    }
    
    // A job which is shut down is not registered with its upstream jobs again. The upstream jobs which cannot be read are synchronized at the next interval, and the ready
    // sharding items which could not be checked are checked again then.
    void synchronizeUpstreamJobsPeriodically() {
        if (stopped || JobRegistry.getInstance().isShutdown(jobName)) {
            return;
        }
        synchronizeUpstreamJobs();
        if (readyShardingItemsPending) {
            triggerIfReady();
        }
    }
    
    /**
     * Check the ready sharding items of the job, and trigger it if any is ready.
     *
     * <p>
     * A check which fails is logged, and it is made again by the periodic synchronization, so that a job which is set up while the registry center cannot be read
     * does not miss the rounds which are ready.
     * </p>
     */
    public void checkReadyShardingItems() {
        triggerIfReady();
    }
    
    /**
     * Check the ready sharding items again after the listeners have been started again, as they were not notified of a trigger which an upstream job wrote while they
     * were removed. A job without upstream jobs has nothing to check.
     */
    public void replayChanges() {
        if (!stopped && !upstreamJobNames.isEmpty()) {
            triggerIfReady();
        }
    }
    
    // The upstream jobs are synchronized periodically while they cannot be read, and after a failure, so that the registration is made again. A failure is logged
    // rather than thrown, as a schedule which throws does not run again, and the start of the listeners must not be stopped by it.
    void synchronizeUpstreamJobs() {
        try {
            Optional<Collection<String>> loadedUpstreamJobNames = dependencyService.loadUpstreamJobNames();
            if (loadedUpstreamJobNames.isPresent()) {
                if (syncUpstreamJobNames(loadedUpstreamJobNames.get())) {
                    triggerIfReady();
                }
            } else {
                scheduleUpstreamSynchronization();
            }
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.error("Elastic job: failed to synchronize the upstream jobs of job {}, it is tried again within {} minute(s).", jobName, UPSTREAM_SYNCHRONIZATION_MINUTES, ex);
            scheduleUpstreamSynchronization();
        }
    }
    
    // The check runs once the job lock is released, so that a thread which holds the job lock does not trigger the job. Triggering takes the lock of the schedule
    // controller, and the Quartz shutdown plugins take the job lock while they hold it. A scheduler starts its listeners and checks the ready sharding items under the
    // job lock when it is created or restored. When the job lock is free, the check runs at once.
    private void triggerIfReady() {
        JobRegistry.getInstance().deliverWhenJobLockReleased(jobName, this::triggerJobIfReady);
    }
    
    // The job is triggered only if one of its sharding items is ready, and not once it is shut down, or once this manager is stopped, which happens while the check is
    // deferred when its scheduler is torn down. A check which fails is marked pending, to be made again.
    private void triggerJobIfReady() {
        JobRegistry jobRegistry = JobRegistry.getInstance();
        if (stopped || jobRegistry.isShutdown(jobName)) {
            return;
        }
        try {
            if (dependencyService.hasReadyShardingItem()) {
                triggerJob();
            }
            readyShardingItemsPending = false;
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            readyShardingItemsPending = true;
            log.error("Elastic job: failed to check the ready sharding items of job {}, it is tried again within {} minute(s).", jobName, UPSTREAM_SYNCHRONIZATION_MINUTES, ex);
        }
    }
    
    // The job may be shut down while its ready sharding items are checked, and then it has no schedule controller any more, so there is nothing to trigger.
    private void triggerJob() {
        JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
        if (null != jobScheduleController) {
            jobScheduleController.triggerJob();
        }
    }
    
    class JobDataListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            if (stopped) {
                return;
            }
            String path = event.getKey();
            if (dependencyNode.isTriggerPath(path)) {
                onTrigger(event);
            } else if (configPath.equals(path) && Type.DELETED != event.getType() && !JobRegistry.getInstance().isShutdown(jobName)) {
                synchronizeUpstreamJobs();
            }
        }
        
        private void onTrigger(final DataChangedEvent event) {
            if (Type.DELETED == event.getType()) {
                return;
            }
            JobRegistry jobRegistry = JobRegistry.getInstance();
            if (jobRegistry.isShutdown(jobName) || !dependencyService.hasReadyShardingItem()) {
                return;
            }
            // A trigger which arrives while the job is running is recorded as misfired, and runs once the running execution completes, even when misfire is disabled
            // for a dependent job. Its sharding items are then checked for readiness again, so the rounds which the running execution has consumed are not run twice.
            triggerJob();
        }
    }
    
    class UpstreamDataListener implements DataChangedEventListener {
        
        private final String upstreamJobName;
        
        private final String upstreamConfigPath;
        
        private final String downstreamPath;
        
        UpstreamDataListener(final String upstreamJobName) {
            this.upstreamJobName = upstreamJobName;
            JobNodePath upstreamJobNodePath = new JobNodePath(upstreamJobName);
            upstreamConfigPath = upstreamJobNodePath.getConfigNodePath();
            downstreamPath = upstreamJobNodePath.getFullPath(DependencyNode.getDownstreamNode(jobName));
        }
        
        @Override
        public void onChange(final DataChangedEvent event) {
            String path = event.getKey();
            // The registration is made when the upstream job is set up, or when the marker of this job is removed while the upstream job exists. A job which is shut
            // down, or which no longer depends on the upstream job, is not registered again. Registering is idempotent, and it writes nothing while the marker exists.
            // A manager which is stopped belongs to a scheduler which is replaced or failed, and the scheduler which replaces it registers the job.
            if (stopped || !upstreamJobNames.contains(upstreamJobName) || JobRegistry.getInstance().isShutdown(jobName)) {
                return;
            }
            if (upstreamConfigPath.equals(path) || downstreamPath.equals(path)) {
                if (dependencyService.registerAsDownstream(Collections.singletonList(upstreamJobName))) {
                    triggerIfReady();
                }
            }
        }
    }
}
