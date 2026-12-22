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
 * It triggers a dependent job when its upstream jobs complete a round. It also keeps the job registered with its upstream jobs as their downstream job. The
 * registration is made again when an upstream job is set up again, and when the upstream jobs are synchronized periodically, as the watch of an upstream job is not
 * in effect on every registry center. It is changed when the upstream jobs of the job are changed.
 * </p>
 */
@Slf4j
public final class DependencyListenerManager extends AbstractListenerManager {
    
    // The upstream jobs are synchronized again at this interval, so that the registration is made within a minute, even where a watch of an upstream job is not in effect.
    private static final long UPSTREAM_SYNCHRONIZATION_MINUTES = 1L;
    
    private final CoordinatorRegistryCenter regCenter;
    
    private final String jobName;
    
    private final DependencyNode dependencyNode;
    
    private final DependencyService dependencyService;
    
    private final String configPath;
    
    private final String downstreamsPath;
    
    // The upstream jobs of the job, which are replaced when the configuration of the job is changed.
    private volatile Set<String> upstreamJobNames = Collections.emptySet();
    
    // A watch cannot be removed, so an upstream job which is no longer one of the upstream jobs of the job is only ignored.
    private final Set<String> watchedUpstreamJobNames = ConcurrentHashMap.newKeySet();
    
    // The periodic synchronization of the upstream jobs, which only a job with upstream jobs has. It is cancelled when the job is torn down.
    private ScheduledFuture<?> upstreamSynchronization;
    
    private boolean stopped;
    
    public DependencyListenerManager(final CoordinatorRegistryCenter regCenter, final String jobName) {
        super(regCenter, jobName);
        this.regCenter = regCenter;
        this.jobName = jobName;
        dependencyNode = new DependencyNode(jobName);
        dependencyService = new DependencyService(regCenter, jobName);
        JobNodePath jobNodePath = new JobNodePath(jobName);
        configPath = jobNodePath.getConfigNodePath();
        downstreamsPath = jobNodePath.getFullPath(DependencyNode.getDownstreamsNode());
    }
    
    @Override
    public void start() {
        addDataListener(new JobDataListener());
        dependencyService.refreshHasDownstreamJobs();
        synchronizeUpstreamJobs();
    }
    
    // The caller is either the start of the listeners or the notification of a changed configuration, so the upstream jobs are synchronized one at a time.
    private synchronized void syncUpstreamJobNames(final Collection<String> names) {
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
        dependencyService.registerAsDownstream(latest);
        if (latest.isEmpty()) {
            cancelUpstreamSynchronization();
        } else {
            scheduleUpstreamSynchronization();
        }
    }
    
    // The schedule of the job keeps a thread while it has tasks, so only a job with upstream jobs schedules the synchronization, and it is scheduled once.
    private synchronized void scheduleUpstreamSynchronization() {
        ScheduledExecutorService scheduler = ListenerNotifierManager.getInstance().getJobNotifyScheduler(jobName);
        if (!stopped && null == upstreamSynchronization && null != scheduler) {
            upstreamSynchronization = scheduler.scheduleWithFixedDelay(this::synchronizeUpstreamJobsIfRunning, UPSTREAM_SYNCHRONIZATION_MINUTES, UPSTREAM_SYNCHRONIZATION_MINUTES, TimeUnit.MINUTES);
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
    
    // A job which is shut down is not registered with its upstream jobs again. The upstream jobs which cannot be read are synchronized at the next interval.
    private void synchronizeUpstreamJobsIfRunning() {
        if (!JobRegistry.getInstance().isShutdown(jobName)) {
            synchronizeUpstreamJobs();
        }
    }
    
    // The upstream jobs are synchronized periodically while they cannot be read, and after a failure, so that the registration is made again. A failure is logged
    // rather than thrown, as a schedule which throws does not run again, and the start of the listeners must not be stopped by it.
    void synchronizeUpstreamJobs() {
        try {
            Optional<Collection<String>> loadedUpstreamJobNames = dependencyService.loadUpstreamJobNames();
            if (loadedUpstreamJobNames.isPresent()) {
                syncUpstreamJobNames(loadedUpstreamJobNames.get());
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
    
    class JobDataListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            String path = event.getKey();
            if (dependencyNode.isTriggerPath(path)) {
                onTrigger(event);
            } else if (configPath.equals(path)) {
                if (Type.DELETED != event.getType()) {
                    synchronizeUpstreamJobs();
                }
            } else if (path.equals(downstreamsPath) || path.startsWith(downstreamsPath + "/")) {
                dependencyService.refreshHasDownstreamJobs();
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
            // The trigger is not dropped while the job is running, as the scheduler queues it until the running execution completes.
            // The queued execution then finds the sharding items which the running execution has consumed no longer ready, and does nothing.
            jobRegistry.getJobScheduleController(jobName).triggerJob();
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
            // The registration is made again when the upstream job is set up again, or when the marker of this job is removed while the upstream job exists.
            // Registering is idempotent, and it writes nothing while the marker exists, so the event of the marker does not repeat.
            if (upstreamJobNames.contains(upstreamJobName) && (upstreamConfigPath.equals(path) || downstreamPath.equals(path))
                    && dependencyService.isSetUp()) {
                dependencyService.registerAsDownstream(Collections.singletonList(upstreamJobName));
            }
        }
    }
}
