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

import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.quartz.JobExecutionContext;
import org.quartz.Trigger;
import org.quartz.listeners.TriggerListenerSupport;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Job trigger listener.
 */
public final class JobTriggerListener extends TriggerListenerSupport {
    
    private final ExecutionService executionService;
    
    private final ShardingService shardingService;
    
    private final BooleanSupplier isCurrentScheduler;
    
    private final Consumer<Trigger> vetoedExecutionHandler;
    
    private final BooleanSupplier isSchedulerBeingReplaced;
    
    public JobTriggerListener(final ExecutionService executionService, final ShardingService shardingService, final BooleanSupplier isCurrentScheduler) {
        this(executionService, shardingService, isCurrentScheduler, trigger -> {
        }, () -> false);
    }
    
    /**
     * Create job trigger listener.
     *
     * @param executionService execution service
     * @param shardingService sharding service
     * @param isCurrentScheduler tells whether the scheduler of the listener is still the current one of the job
     * @param vetoedExecutionHandler handles the trigger of a vetoed execution, which is run again if the scheduler becomes the current one
     * @param isSchedulerBeingReplaced tells whether a newer scheduler of the job, which may still fail to start, is replacing the one of the listener
     */
    public JobTriggerListener(final ExecutionService executionService, final ShardingService shardingService, final BooleanSupplier isCurrentScheduler,
                              final Consumer<Trigger> vetoedExecutionHandler, final BooleanSupplier isSchedulerBeingReplaced) {
        this.executionService = executionService;
        this.shardingService = shardingService;
        this.isCurrentScheduler = isCurrentScheduler;
        this.vetoedExecutionHandler = vetoedExecutionHandler;
        this.isSchedulerBeingReplaced = isSchedulerBeingReplaced;
    }
    
    @Override
    public String getName() {
        return "JobTriggerListener";
    }
    
    // A scheduler which has been replaced by a newer one of the job must not execute the job, as the newer one executes it. Its triggers are not removed,
    // as the scheduler is shut down later, and each fire of them is vetoed meanwhile. The vetoed execution is handed over, so that the job is not lost if
    // the newer scheduler fails to start and this one is restored.
    @Override
    public boolean vetoJobExecution(final Trigger trigger, final JobExecutionContext context) {
        if (isCurrentScheduler.getAsBoolean()) {
            return false;
        }
        vetoedExecutionHandler.accept(trigger);
        return true;
    }
    
    // A replaced scheduler does not report the misfires of the job, as the newer scheduler of the job is the one which runs it and reports them. While the newer one
    // is still starting, it is reported, as that one may fail.
    @Override
    public void triggerMisfired(final Trigger trigger) {
        if (null != trigger.getPreviousFireTime() && (isCurrentScheduler.getAsBoolean() || isSchedulerBeingReplaced.getAsBoolean())) {
            executionService.setMisfire(shardingService.getLocalShardingItems());
        }
    }
}
