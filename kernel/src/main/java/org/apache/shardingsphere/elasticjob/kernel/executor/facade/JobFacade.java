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
import java.util.Map;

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
     * Version of the registry center connection while it is unavailable. An execution which began with this version is fenced.
     */
    long UNAVAILABLE_CONNECTION_VERSION = -1L;
    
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
     * Failover if necessary, unless this job instance has claimed a sharding item which it has not run. While the job is running on this job instance, which cannot
     * claim then, the flagged sharding items are offered to the other job instances instead.
     */
    void failoverIfNoneClaimed();
    
    /**
     * Remove the running node of a sharding item if it names the job instance, which executes no sharding item of the job, such as one whose removal has failed, or one
     * of a scheduler of the job which has been shut down before in this JVM. Such a node would keep the sharding item from being executed.
     *
     * @param item sharding item
     * @param jobInstanceId job instance which executes no sharding item of the job
     * @return whether a running node which names the job instance has been found
     */
    default boolean removeLeftRunningNode(int item, String jobInstanceId) {
        return false;
    }
    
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
     * @param jobInstanceId job instance which ran the sharding items, or null if it was not registered when they began
     */
    void registerJobCompleted(ShardingContexts shardingContexts, String jobInstanceId);
    
    /**
     * Register sharding items completed, while the job is still running on other sharding items, so the job stays running.
     *
     * @param shardingContexts sharding contexts of the sharding items which have completed
     * @param jobInstanceId job instance which ran the sharding items, or null if it was not registered when they began
     */
    void registerShardingItemsCompleted(ShardingContexts shardingContexts, String jobInstanceId);
    
    /**
     * Register the running node of a sharding item, as the run begins under failover, or as the sharding item starts.
     *
     * @param item sharding item
     * @param jobInstanceId job instance which starts the sharding item
     * @return whether the running node is registered
     */
    boolean registerRunningNode(int item, String jobInstanceId);
    
    /**
     * Judge whether a sharding item is still assigned to the job instance by its latest sharding.
     *
     * <p>
     * It reads the fence of the sharding item only, so it holds after the job instance has been removed from the local registry, as it is when a job is shut down.
     * </p>
     *
     * @param item sharding item
     * @param jobInstanceId job instance which the sharding item was assigned to when its run began
     * @return whether the sharding item is still assigned to the job instance
     */
    boolean isItemAssignedTo(int item, String jobInstanceId);
    
    /**
     * Get the fencing tokens of sharding items, which the executions of the sharding items carry from now on.
     *
     * <p>
     * The token of a sharding item is the one of its latest assignment, which is read from the fence of the sharding item.
     * </p>
     *
     * @param shardingItems sharding items
     * @return fencing tokens of the sharding items, by sharding item
     */
    Map<Integer, Long> getFencingTokens(Collection<Integer> shardingItems);
    
    /**
     * Register the run completed, once the misfired executions of the run have completed too.
     *
     * <p>
     * Nothing is registered by default. A single sharding job moves on to the next job instance here, so the misfired executions of the run still run on the
     * instance which the run was started on.
     * </p>
     *
     * @param localJobInstanceId ID of the local job instance, read when the run started, or null if it was not registered then
     */
    default void registerRunCompleted(final String localJobInstanceId) {
    }
    
    /**
     * Release the running node of a sharding item, if it still belongs to the job instance.
     *
     * @param item sharding item
     * @param jobInstanceId job instance which had the sharding item running
     */
    void releaseRunningNodeIfOwned(int item, String jobInstanceId);
    
    /**
     * Complete the failover of a sharding item, if its failover nodes still belong to the job instance.
     *
     * @param item sharding item
     * @param jobInstanceId job instance which had the sharding item running
     */
    void updateFailoverCompleteIfOwned(int item, String jobInstanceId);
    
    /**
     * Hand the failover of a fenced sharding item back to the failover items, if its failover node still names the job instance.
     *
     * @param item fenced sharding item
     * @param jobInstanceId job instance which ran the fenced execution
     */
    void rearmFailoverItemIfOwned(int item, String jobInstanceId);
    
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
     * Get sharding contexts of the sharding items which are ready to run for the scheduled fire time.
     *
     * @param scheduledFireTime scheduled fire time in milliseconds
     * @return sharding contexts
     */
    default ShardingContexts getShardingContexts(final long scheduledFireTime) {
        return getShardingContexts();
    }
    
    /**
     * Get sharding contexts of the sharding items which are ready to run for the scheduled fire time, with the tolerance which the trigger of the run gives.
     *
     * @param scheduledFireTime scheduled fire time in milliseconds
     * @param sameFireTimeToleranceMilliseconds tolerance of the fire times of the job instances in milliseconds
     * @return sharding contexts
     */
    default ShardingContexts getShardingContexts(final long scheduledFireTime, final long sameFireTimeToleranceMilliseconds) {
        return getShardingContexts(scheduledFireTime);
    }
    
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
     * Get the version of the registry center connection of the job.
     *
     * @return version of the available registry center connection, or -1 if the registry center connection is unavailable
     */
    long getRegistryCenterConnectionVersion();
    
    /**
     * Wait while the registry center connection is interrupted, or the job is still being restored after a reconnection, and the session is not lost.
     *
     * @param connectionVersion version of the registry center connection which was available before the interruption
     * @return whether it has waited
     */
    boolean awaitRegistryCenterReconnection(long connectionVersion);
    
    /**
     * Judge whether an execution is still to wait: the registry center connection is interrupted, or the job is still being restored after a reconnection, and the
     * session is not lost. A wait which a shutdown or an interruption has ended early leaves it so.
     *
     * @param connectionVersion version of the registry center connection which was available before the interruption
     * @return whether the execution is still to wait
     */
    boolean isAwaitingRegistryCenterReconnection(long connectionVersion);
    
    /**
     * Judge whether an execution of a sharding item is fenced, so that the sharding item must not run.
     *
     * <p>
     * The execution is fenced if the registry center connection has changed since the execution began, if the sharding item is no longer assigned to the
     * local job instance, or if it has been assigned again since the fencing token of the execution was read.
     * </p>
     *
     * @param connectionVersion version of the registry center connection when the execution began
     * @param shardingItem sharding item
     * @param fencingToken fencing token which the execution carries
     * @return whether the execution of the sharding item is fenced
     */
    boolean isExecutionFenced(long connectionVersion, int shardingItem, long fencingToken);
    
    /**
     * Set task misfire flag.
     *
     * @param shardingItems sharding items to be set misfire flag
     * @return whether satisfy misfire condition
     */
    boolean misfireIfRunning(Collection<Integer> shardingItems);
    
    /**
     * Set misfire flag, whether or not the running nodes of the sharding items are written.
     *
     * @param shardingItems sharding items to be set misfire flag
     */
    void setMisfire(Collection<Integer> shardingItems);
    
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
     * Call after job executed on the listeners which have been called before the job on the current thread, unless {@link #afterJobExecuted(ShardingContexts)} has been called
     * since. It closes the listeners of an execution which is aborted, and does nothing otherwise.
     *
     * @param shardingContexts sharding contexts
     */
    void completeJobListeners(ShardingContexts shardingContexts);
    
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
    
    /**
     * Close the tracing listeners of the job, once its scheduler is shut down.
     */
    default void closeTracing() {
    }
}
