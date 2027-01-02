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

import lombok.Setter;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.FireTimeTolerance;
import org.quartz.CronTrigger;
import org.quartz.InterruptableJob;
import org.quartz.JobExecutionContext;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.UnableToInterruptJobException;

import java.util.Objects;

/**
 * Lite job.
 */
@Setter
public final class LiteJob implements InterruptableJob {
    
    private ElasticJobExecutor jobExecutor;
    
    private volatile Thread currentThread;
    
    @Override
    public void execute(final JobExecutionContext context) {
        try {
            currentThread = Thread.currentThread();
            if (null == context || null == context.getScheduledFireTime()) {
                jobExecutor.execute();
            } else {
                jobExecutor.executeWithScheduledFireTime(context.getScheduledFireTime().getTime(), getSameFireTimeToleranceMilliseconds(context.getTrigger()));
            }
        } catch (final JobConfigurationException ignored) {
            // The job configuration may be removed while this trigger fires, so there is nothing to execute.
        } finally {
            currentThread = null;
        }
    }
    
    // The tolerance follows the trigger which fired the run, as a manual trigger of a CRON job gives each job instance its own fire time.
    private long getSameFireTimeToleranceMilliseconds(final Trigger trigger) {
        if (trigger instanceof CronTrigger) {
            return FireTimeTolerance.forCron();
        }
        if (trigger instanceof SimpleTrigger) {
            SimpleTrigger simpleTrigger = (SimpleTrigger) trigger;
            return 0 == simpleTrigger.getRepeatCount() ? FireTimeTolerance.forManual() : FireTimeTolerance.forFixedRate(simpleTrigger.getRepeatInterval());
        }
        return FireTimeTolerance.UNRESOLVED;
    }
    
    @Override
    public void interrupt() throws UnableToInterruptJobException {
        // Quartz interrupts the executions of a scheduler which is shut down. The ones of a replaced scheduler go on, see ElasticJobExecutor#retire().
        if (Objects.nonNull(currentThread) && !jobExecutor.isRetired()) {
            currentThread.interrupt();
        }
    }
}
