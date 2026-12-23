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

package org.apache.shardingsphere.elasticjob.kernel.internal.schedule;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.spi.ClassLoadHelper;
import org.quartz.spi.SchedulerPlugin;

/**
 * Job shutdown hook plugin.
 */
@Slf4j
@Getter
public final class JobShutdownHookPlugin implements SchedulerPlugin {
    
    /**
     * Key of the scheduler context which holds the executor of the job of this scheduler.
     */
    public static final String EXECUTOR_CONTEXT_KEY = "elasticjob.executor";
    
    private String jobName;
    
    @Getter(AccessLevel.NONE)
    private Scheduler scheduler;
    
    @Setter
    private boolean cleanShutdown = true;
    
    @Getter(AccessLevel.NONE)
    private Thread shutdownHook;
    
    @Override
    public void initialize(final String name, final Scheduler scheduler, final ClassLoadHelper classLoadHelper) throws SchedulerException {
        jobName = scheduler.getSchedulerName();
        this.scheduler = scheduler;
        registerShutdownHook();
    }
    
    /**
     * <p>
     * Called when the associated <code>Scheduler</code> is started, in order
     * to let the plug-in know it can now make calls into the scheduler if it
     * needs to.
     * </p>
     */
    @Override
    public void start() {
        
    }
    
    /**
     * Remove the JVM shutdown hook, and then remove the leader and the instance from the registry center.
     *
     * <p>
     * The JVM shutdown hook is only needed while the scheduler is running. Removing it when the scheduler is shut down by other means than the hook
     * keeps the hooks of the jobs, which are created and shut down repeatedly, from piling up.
     * </p>
     */
    @Override
    public void shutdown() {
        removeShutdownHook();
        CoordinatorRegistryCenter regCenter = JobRegistry.getInstance().getRegCenter(jobName);
        if (null == regCenter) {
            return;
        }
        persistGracefulShutdown(regCenter);
        try {
            LeaderService leaderService = new LeaderService(regCenter, jobName);
            if (leaderService.isLeader()) {
                leaderService.removeLeader();
            }
            new InstanceService(regCenter, jobName).removeInstance();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            // Quartz stops shutting the scheduler down if a plugin of it fails, and its listeners are not notified. The nodes are ephemeral.
            log.error("Failed to remove the leader and the instance of job '{}' from the registry center.", jobName, ex);
        }
    }
    
    // The graceful shutdown node lists the sharding items which this scheduler still processes. It is written before the instance node is removed, from the
    // executor of this scheduler, so that it is written both when the job is shut down by shutdown() and when the JVM is terminated.
    // A failure to write it must not stop the removal of the instance, which then means a takeover of the items which are still running, as before.
    // The write is skipped while the connection to the registry center is unavailable: the registry center client retries the write for a long time then, which would delay
    // the removal of the leader and of the instance, and the instance node of an unreachable instance is removed with its session anyway.
    private void persistGracefulShutdown(final CoordinatorRegistryCenter regCenter) {
        try {
            if (null == JobRegistry.getInstance().getJobInstance(jobName)) {
                // The node is keyed by the job instance ID, which does not exist, so the node is not written.
                log.warn("Job '{}' has no job instance, the graceful shutdown node is not written.", jobName);
                return;
            }
            if (!JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent()) {
                log.warn("The registry center of job '{}' is unavailable, the graceful shutdown node is not written.", jobName);
                return;
            }
            Object executor = scheduler.getContext().get(EXECUTOR_CONTEXT_KEY);
            if (executor instanceof ElasticJobExecutor) {
                new InstanceService(regCenter, jobName).persistGracefulShutdown(((ElasticJobExecutor) executor).getProcessingItems());
            }
            // CHECKSTYLE:OFF
        } catch (final RuntimeException | SchedulerException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to persist the graceful shutdown of job '{}', its sharding items which are still executing may be taken over by another instance.", jobName, ex);
        }
    }
    
    private void registerShutdownHook() {
        log.info("Registering Quartz shutdown hook. {}", jobName);
        shutdownHook = new Thread("Quartz Shutdown-Hook " + jobName) {
            
            @Override
            public void run() {
                log.info("Shutting down Quartz... {}", jobName);
                JobScheduleController scheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
                if (null != scheduleController) {
                    scheduleController.shutdown(isCleanShutdown());
                }
            }
        };
        Runtime.getRuntime().addShutdownHook(shutdownHook);
    }
    
    private void removeShutdownHook() {
        if (null == shutdownHook) {
            return;
        }
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (final IllegalStateException ex) {
            log.debug("The JVM is shutting down, keep Quartz shutdown hook. {}", jobName);
        }
    }
}
