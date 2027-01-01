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

package org.apache.shardingsphere.elasticjob.bootstrap.type;

import com.google.common.base.Preconditions;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.JobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.annotation.JobAnnotationBuilder;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;

/**
 * Schedule job bootstrap.
 */
public final class ScheduleJobBootstrap implements JobBootstrap {
    
    private final JobScheduler jobScheduler;
    
    public ScheduleJobBootstrap(final CoordinatorRegistryCenter regCenter, final ElasticJob elasticJob, final JobConfiguration jobConfig) {
        checkStorable(regCenter, jobConfig);
        jobScheduler = new JobScheduler(regCenter, elasticJob, jobConfig);
    }
    
    /**
     * Construct a schedule job bootstrap with job listener instances.
     *
     * <p>
     * A job listener type of the job configuration is resolved to the instance in {@code listenerCandidates} that matches it, which can have its dependencies injected,
     * and to the listener loaded by SPI if no instance matches. A distribute once listener instance can only serve one job.
     * The candidates are iterated only if the job has job listener types.
     * </p>
     *
     * @param regCenter registry center
     * @param elasticJob elastic job
     * @param jobConfig job configuration
     * @param listenerCandidates job listener instances, which are preferred to the listeners loaded by SPI
     */
    public ScheduleJobBootstrap(final CoordinatorRegistryCenter regCenter, final ElasticJob elasticJob, final JobConfiguration jobConfig,
                                final Iterable<? extends ElasticJobListener> listenerCandidates) {
        checkStorable(regCenter, jobConfig);
        jobScheduler = new JobScheduler(regCenter, elasticJob, jobConfig, listenerCandidates);
    }
    
    public ScheduleJobBootstrap(final CoordinatorRegistryCenter regCenter, final String elasticJobType, final JobConfiguration jobConfig) {
        checkStorable(regCenter, jobConfig);
        jobScheduler = new JobScheduler(regCenter, elasticJobType, jobConfig);
    }
    
    /**
     * Construct a schedule job bootstrap of a job type with job listener instances.
     *
     * <p>
     * The job listener instances work in the same way as {@link #ScheduleJobBootstrap(CoordinatorRegistryCenter, ElasticJob, JobConfiguration, Iterable)}.
     * </p>
     *
     * @param regCenter registry center
     * @param elasticJobType elastic job type
     * @param jobConfig job configuration
     * @param listenerCandidates job listener instances, which are preferred to the listeners loaded by SPI
     */
    public ScheduleJobBootstrap(final CoordinatorRegistryCenter regCenter, final String elasticJobType, final JobConfiguration jobConfig,
                                final Iterable<? extends ElasticJobListener> listenerCandidates) {
        checkStorable(regCenter, jobConfig);
        jobScheduler = new JobScheduler(regCenter, elasticJobType, jobConfig, listenerCandidates);
    }
    
    public ScheduleJobBootstrap(final CoordinatorRegistryCenter regCenter, final ElasticJob elasticJob) {
        JobConfiguration jobConfig = JobAnnotationBuilder.generateJobConfiguration(elasticJob.getClass());
        checkStorable(regCenter, jobConfig);
        jobScheduler = new JobScheduler(regCenter, elasticJob, jobConfig);
    }
    
    // A configuration without a schedule is not to be stored, as the running instances of the job would stop to schedule it. The stored one is used if it is not stored.
    private static void checkStorable(final CoordinatorRegistryCenter regCenter, final JobConfiguration jobConfig) {
        if (!jobConfig.isSchedule() && (jobConfig.isOverwrite() || !new ConfigurationService(regCenter, jobConfig.getJobName()).findDirectly().isPresent())) {
            throw new IllegalArgumentException("Either cron or fixedRateMillis must be set.");
        }
    }
    
    /**
     * Schedule job.
     */
    public void schedule() {
        JobConfiguration jobConfig = jobScheduler.getJobConfig();
        Preconditions.checkArgument(jobConfig.isSchedule(), "Either cron or fixedRateMillis must be set.");
        jobScheduler.schedule();
    }
    
    /**
     * Pause job. The job stays paused until {@link #resume()} is called, also when the connection to the registry center is lost and restored in the meantime.
     */
    public void pause() {
        jobScheduler.getJobScheduleController().pauseJobOnRequest();
    }
    
    /**
     * Resume job.
     */
    public void resume() {
        jobScheduler.getJobScheduleController().resumeJobOnRequest();
    }
    
    @Override
    public void awaitTracingEvents(final long maxWaitMillis) {
        jobScheduler.awaitTracingEvents(maxWaitMillis);
    }
    
    @Override
    public void shutdown() {
        jobScheduler.shutdown();
    }
    
    @Override
    public void remove() {
        jobScheduler.remove();
    }
}
