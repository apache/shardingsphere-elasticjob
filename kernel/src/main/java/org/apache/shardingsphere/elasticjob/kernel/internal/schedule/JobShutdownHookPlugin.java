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
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.spi.ClassLoadHelper;
import org.quartz.spi.SchedulerPlugin;

import java.util.function.BooleanSupplier;

/**
 * Job shutdown hook plugin.
 */
@Slf4j
@Getter
public final class JobShutdownHookPlugin implements SchedulerPlugin {
    
    /**
     * Key of the scheduler context which holds a {@link BooleanSupplier} that tells whether the scheduler is still the current one of the job.
     */
    public static final String CURRENT_SCHEDULER_CONTEXT_KEY = "elasticjob.current.scheduler";
    
    /**
     * Key of the scheduler context which holds the registry center of the job of this scheduler.
     */
    public static final String REG_CENTER_CONTEXT_KEY = "elasticjob.reg.center";
    
    // Set by the Quartz properties of the scheduler, as the name of the Quartz scheduler is not the name of the job.
    @Setter
    private String jobName;
    
    @Getter(AccessLevel.NONE)
    private Scheduler scheduler;
    
    @Setter
    private boolean cleanShutdown = true;
    
    @Getter(AccessLevel.NONE)
    private Thread shutdownHook;
    
    @Override
    public void initialize(final String name, final Scheduler scheduler, final ClassLoadHelper classLoadHelper) throws SchedulerException {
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
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobName)) {
            if (!isCurrentScheduler()) {
                log.info("Another scheduler of job '{}' is running, keep its instance and leader in the registry center.", jobName);
                return;
            }
            CoordinatorRegistryCenter regCenter = findRegCenter();
            if (null == regCenter) {
                return;
            }
            try {
                LeaderService leaderService = new LeaderService(regCenter, jobName);
                // The registry center call can notify a listener which creates a new scheduler of the job, so the ownership is checked again.
                if (isCurrentScheduler() && leaderService.isLeader()) {
                    if (!isCurrentScheduler()) {
                        return;
                    }
                    leaderService.removeLeader();
                }
                if (isCurrentScheduler()) {
                    new InstanceService(regCenter, jobName).removeInstance();
                }
                // CHECKSTYLE:OFF
            } catch (final RuntimeException ex) {
                // CHECKSTYLE:ON
                // Quartz stops shutting the scheduler down if a plugin of it fails, and its listeners are not notified. The nodes are ephemeral.
                log.error("Failed to remove the leader and the instance of job '{}' from the registry center.", jobName, ex);
            }
        }
    }
    
    private CoordinatorRegistryCenter findRegCenter() {
        try {
            Object value = scheduler.getContext().get(REG_CENTER_CONTEXT_KEY);
            if (value instanceof CoordinatorRegistryCenter) {
                return (CoordinatorRegistryCenter) value;
            }
            // CHECKSTYLE:OFF
        } catch (final SchedulerException ignored) {
            // CHECKSTYLE:ON
            // The scheduler context is not available, so the registry center of the job is looked up as before.
        }
        return JobRegistry.getInstance().getRegCenter(jobName);
    }
    
    // A scheduler which has been replaced by a newer one of the same job must not remove the instance and the leader, which the newer one uses.
    // The scheduler context is not available only when the scheduler is shut down without the context of a job scheduler, so it fails closed.
    private boolean isCurrentScheduler() {
        try {
            Object check = scheduler.getContext().get(CURRENT_SCHEDULER_CONTEXT_KEY);
            return check instanceof BooleanSupplier && ((BooleanSupplier) check).getAsBoolean();
        } catch (final SchedulerException ex) {
            return false;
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
