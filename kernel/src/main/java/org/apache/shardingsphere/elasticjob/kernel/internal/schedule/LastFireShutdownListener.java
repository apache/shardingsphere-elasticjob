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

import lombok.extern.slf4j.Slf4j;
import org.quartz.CronTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerKey;
import org.quartz.listeners.SchedulerListenerSupport;

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Last fire shutdown listener.
 *
 * <p>
 * After the cron trigger of a job has no more fire times, Quartz keeps the scheduler and its threads, and ElasticJob keeps the services of the job.
 * If the shutdown is enabled, this listener starts to shut the job down at that time.
 * </p>
 *
 * <p>
 * Quartz notifies the listener on its scheduler thread while the job store is locked, or on the worker thread that ran the last fire.
 * Shutting down the scheduler from these threads may wait for locks and threads that are waiting for them in turn,
 * so the listener only hands the shutdown over to a separate thread.
 * </p>
 */
@Slf4j
public final class LastFireShutdownListener extends SchedulerListenerSupport {
    
    private final String jobName;
    
    private final TriggerKey triggerKey;
    
    private final BooleanSupplier enabled;
    
    private final Consumer<CronTrigger> shutdownAction;
    
    private final Executor shutdownExecutor;
    
    public LastFireShutdownListener(final String jobName, final BooleanSupplier enabled, final Consumer<CronTrigger> shutdownAction) {
        this(jobName, enabled, shutdownAction, createShutdownExecutor(jobName));
    }
    
    LastFireShutdownListener(final String jobName, final BooleanSupplier enabled, final Consumer<CronTrigger> shutdownAction, final Executor shutdownExecutor) {
        this.jobName = jobName;
        triggerKey = TriggerKey.triggerKey(jobName);
        this.enabled = enabled;
        this.shutdownAction = shutdownAction;
        this.shutdownExecutor = shutdownExecutor;
    }
    
    private static Executor createShutdownExecutor(final String jobName) {
        return task -> {
            Thread thread = new Thread(task, "LastFireShutdown-" + jobName);
            thread.setDaemon(true);
            thread.start();
        };
    }
    
    @Override
    public void triggerFinalized(final Trigger trigger) {
        if (!isCronTriggerOfJob(trigger) || !enabled.getAsBoolean()) {
            return;
        }
        log.info("Cron expression of job '{}' has no more fire times, the job is shut down once its executions complete.", jobName);
        shutdownExecutor.execute(() -> shutdown((CronTrigger) trigger));
    }
    
    private boolean isCronTriggerOfJob(final Trigger trigger) {
        return trigger instanceof CronTrigger && triggerKey.equals(trigger.getKey());
    }
    
    private void shutdown(final CronTrigger lastTrigger) {
        try {
            shutdownAction.accept(lastTrigger);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.error("Shutting down job '{}' after the last fire of its cron expression failed.", jobName, ex);
        }
    }
}
