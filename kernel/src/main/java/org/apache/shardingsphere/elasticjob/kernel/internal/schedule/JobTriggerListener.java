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

import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.quartz.JobExecutionContext;
import org.quartz.Trigger;
import org.quartz.listeners.TriggerListenerSupport;

import java.util.function.BooleanSupplier;

/**
 * Job trigger listener.
 */
@RequiredArgsConstructor
public final class JobTriggerListener extends TriggerListenerSupport {
    
    private final ExecutionService executionService;
    
    private final ShardingService shardingService;
    
    private final BooleanSupplier isCurrentScheduler;
    
    @Override
    public String getName() {
        return "JobTriggerListener";
    }
    
    // A scheduler which has been replaced by a newer one of the job must not execute the job, as the newer one executes it. Its triggers are not removed,
    // as the scheduler is shut down later, and each fire of them is vetoed meanwhile.
    @Override
    public boolean vetoJobExecution(final Trigger trigger, final JobExecutionContext context) {
        return !isCurrentScheduler.getAsBoolean();
    }
    
    // A replaced scheduler does not report the misfires of the job, as the newer scheduler of the job is the one which runs it and reports them.
    @Override
    public void triggerMisfired(final Trigger trigger) {
        if (isCurrentScheduler.getAsBoolean() && null != trigger.getPreviousFireTime()) {
            executionService.setMisfire(shardingService.getLocalShardingItems());
        }
    }
}
