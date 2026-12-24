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

package org.apache.shardingsphere.elasticjob.kernel.executor.facade;

import java.util.Collection;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionEnvironmentException;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutorEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobFailoverEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobMisfireEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobShardingEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;

/**
 * Job facade.
 */
public interface JobFacade {
    
    /**
     * Load job configuration.
     * 
     * @param fromCache load from cache or not
     * @return job configuration
     */
    JobConfiguration loadJobConfiguration(boolean fromCache);
    
    /**
     * Check job execution environment.
     * 
     * @throws JobExecutionEnvironmentException job execution environment exception
     */
    void checkJobExecutionEnvironment() throws JobExecutionEnvironmentException;
    
    /**
     * Failover If necessary.
     */
    void failoverIfNecessary();
    
    /**
     * Register job begin.
     *
     * @param shardingContexts sharding contexts
     */
    void registerJobBegin(ShardingContexts shardingContexts);
    
    /**
     * Register job completed.
     *
     * @param shardingContexts sharding contexts
     * @param jobInstanceId job instance which executed the sharding items, whose running nodes are removed only if they still belong to it
     */
    void registerJobCompleted(ShardingContexts shardingContexts, String jobInstanceId);
    
    /**
     * Register sharding items completed, while the job is still running on other sharding items, so the job stays running.
     *
     * @param shardingContexts sharding contexts of the sharding items which have completed
     * @param jobInstanceId job instance which executed the sharding items, whose running nodes are removed only if they still belong to it
     */
    void registerShardingItemsCompleted(ShardingContexts shardingContexts, String jobInstanceId);
    
    /**
     * Release the running node of a sharding item, if it still belongs to the job instance.
     *
     * @param item sharding item
     * @param jobInstanceId job instance which had the sharding item running
     */
    void releaseRunningNodeIfOwned(int item, String jobInstanceId);
    
    /**
     * Register that a sharding item has completed successfully, so that the jobs which depend on this job are notified of it.
     *
     * @param item sharding item which has completed successfully
     */
    default void registerShardingItemSucceeded(final int item) {
    }
    
    /**
     * Get sharding contexts of the sharding items which are ready to run.
     *
     * <p>
     * A job which depends on other jobs has only the sharding items which are ready for the completed rounds of its upstream jobs.
     * </p>
     *
     * @return sharding contexts
     */
    ShardingContexts getShardingContexts();
    
    /**
     * Retain the sharding items of the sharding contexts which are ready to run, checked again as the rounds of the upstream jobs may have been consumed meanwhile.
     *
     * <p>
     * A job which does not depend on other jobs returns the sharding contexts as they are.
     * </p>
     *
     * @param shardingContexts sharding contexts to be checked
     * @return sharding contexts of the sharding items which are ready to run
     */
    default ShardingContexts retainReadyShardingContexts(final ShardingContexts shardingContexts) {
        return shardingContexts;
    }
    
    /**
     * Set task misfire flag.
     *
     * @param shardingItems sharding items to be set misfire flag
     * @return whether satisfy misfire condition
     */
    boolean misfireIfRunning(Collection<Integer> shardingItems);
    
    /**
     * Clear misfire flag.
     *
     * @param shardingItems sharding items to be cleared misfire flag
     */
    void clearMisfire(Collection<Integer> shardingItems);
    
    /**
     * Judge job whether need to execute misfire tasks.
     * 
     * @param shardingItems sharding items
     * @return whether need to execute misfire tasks
     */
    boolean isExecuteMisfired(Collection<Integer> shardingItems);
    
    /**
     * Judge job whether need resharding.
     *
     * @return whether need resharding
     */
    boolean isNeedSharding();
    
    /**
     * Call before job executed.
     *
     * @param shardingContexts sharding contexts
     */
    void beforeJobExecuted(ShardingContexts shardingContexts);
    
    /**
     * Call after job executed.
     *
     * @param shardingContexts sharding contexts
     */
    void afterJobExecuted(ShardingContexts shardingContexts);
    
    /**
     * Post job execution event.
     *
     * @param jobExecutionEvent job execution event
     */
    void postJobExecutionEvent(JobExecutionEvent jobExecutionEvent);
    
    /**
     * Post job executor event.
     *
     * @param jobExecutorEvent job executor event
     */
    default void postJobExecutorEvent(final JobExecutorEvent jobExecutorEvent) {
    }
    
    /**
     * Post job misfire event.
     *
     * @param jobMisfireEvent job misfire event
     */
    default void postJobMisfireEvent(final JobMisfireEvent jobMisfireEvent) {
    }
    
    /**
     * Post job failover event.
     *
     * @param jobFailoverEvent job failover event
     */
    default void postJobFailoverEvent(final JobFailoverEvent jobFailoverEvent) {
    }
    
    /**
     * Post job sharding event.
     *
     * @param jobShardingEvent job sharding event
     */
    default void postJobShardingEvent(final JobShardingEvent jobShardingEvent) {
    }
    
    /**
     * Post job state event, which is read from the registry center.
     * 
     * <p>Failures of reading the registry center are not thrown.</p>
     */
    default void postJobStateEvent() {
    }
    
    /**
     * Post job status trace event.
     *
     * @param taskId task Id
     * @param state job state
     * @param message job message
     */
    void postJobStatusTraceEvent(String taskId, JobStatusTraceEvent.State state, String message);
    
    /**
     * Get job runtime service.
     *
     * @return job runtime service
     */
    JobRuntimeService getJobRuntimeService();
}
