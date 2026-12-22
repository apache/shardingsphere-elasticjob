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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * Dependency listener manager.
 *
 * <p>
 * It triggers a dependent job when its upstream jobs complete a round. It also keeps the job registered with its upstream jobs as their downstream job, which is
 * made again when an upstream job is set up again, and changed when the upstream jobs of the job are changed.
 * </p>
 */
public final class DependencyListenerManager extends AbstractListenerManager {
    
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
        syncUpstreamJobNames(dependencyService.loadUpstreamJobNames());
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
            if (watchedUpstreamJobNames.add(each)) {
                regCenter.watch("/" + each, new UpstreamDataListener(each), executor);
            }
        }
        dependencyService.registerAsDownstream(latest);
    }
    
    class JobDataListener implements DataChangedEventListener {
        
        @Override
        public void onChange(final DataChangedEvent event) {
            String path = event.getKey();
            if (dependencyNode.isTriggerPath(path)) {
                onTrigger(event);
            } else if (configPath.equals(path)) {
                if (Type.DELETED != event.getType()) {
                    syncUpstreamJobNames(dependencyService.loadUpstreamJobNames());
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
