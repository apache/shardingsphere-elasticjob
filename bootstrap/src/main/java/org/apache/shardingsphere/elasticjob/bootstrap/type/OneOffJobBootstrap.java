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
import com.google.common.base.Strings;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.JobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.annotation.JobAnnotationBuilder;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;

import java.util.Collection;

/**
 * One off job bootstrap.
 */
public class OneOffJobBootstrap implements JobBootstrap {
    
    private final JobScheduler jobScheduler;
    
    private final InstanceService instanceService;
    
    public OneOffJobBootstrap(final CoordinatorRegistryCenter regCenter, final ElasticJob elasticJob, final JobConfiguration jobConfig) {
        Preconditions.checkArgument(Strings.isNullOrEmpty(jobConfig.getCron()), "Cron should be empty.");
        jobScheduler = new JobScheduler(regCenter, elasticJob, jobConfig);
        instanceService = new InstanceService(regCenter, jobConfig.getJobName());
    }
    
    /**
     * Construct a one off job bootstrap with job listener instances.
     *
     * <p>
     * A job listener type of the job configuration is resolved to the instance in {@code listenerCandidates} that matches it, which can have its dependencies injected,
     * and to the listener loaded by SPI if no instance matches. A distribute once listener instance can only serve one job.
     * </p>
     *
     * @param regCenter registry center
     * @param elasticJob elastic job
     * @param jobConfig job configuration
     * @param listenerCandidates job listener instances, which are preferred to the listeners loaded by SPI
     */
    public OneOffJobBootstrap(final CoordinatorRegistryCenter regCenter, final ElasticJob elasticJob, final JobConfiguration jobConfig,
                              final Collection<? extends ElasticJobListener> listenerCandidates) {
        Preconditions.checkArgument(Strings.isNullOrEmpty(jobConfig.getCron()), "Cron should be empty.");
        jobScheduler = new JobScheduler(regCenter, elasticJob, jobConfig, listenerCandidates);
        instanceService = new InstanceService(regCenter, jobConfig.getJobName());
    }
    
    public OneOffJobBootstrap(final CoordinatorRegistryCenter regCenter, final String elasticJobType, final JobConfiguration jobConfig) {
        Preconditions.checkArgument(Strings.isNullOrEmpty(jobConfig.getCron()), "Cron should be empty.");
        jobScheduler = new JobScheduler(regCenter, elasticJobType, jobConfig);
        instanceService = new InstanceService(regCenter, jobConfig.getJobName());
    }
    
    /**
     * Construct a one off job bootstrap of a job type with job listener instances.
     *
     * <p>
     * The job listener instances work in the same way as {@link #OneOffJobBootstrap(CoordinatorRegistryCenter, ElasticJob, JobConfiguration, Collection)}.
     * </p>
     *
     * @param regCenter registry center
     * @param elasticJobType elastic job type
     * @param jobConfig job configuration
     * @param listenerCandidates job listener instances, which are preferred to the listeners loaded by SPI
     */
    public OneOffJobBootstrap(final CoordinatorRegistryCenter regCenter, final String elasticJobType, final JobConfiguration jobConfig,
                              final Collection<? extends ElasticJobListener> listenerCandidates) {
        Preconditions.checkArgument(Strings.isNullOrEmpty(jobConfig.getCron()), "Cron should be empty.");
        jobScheduler = new JobScheduler(regCenter, elasticJobType, jobConfig, listenerCandidates);
        instanceService = new InstanceService(regCenter, jobConfig.getJobName());
    }
    
    public OneOffJobBootstrap(final CoordinatorRegistryCenter regCenter, final ElasticJob elasticJob) {
        JobConfiguration jobConfig = JobAnnotationBuilder.generateJobConfiguration(elasticJob.getClass());
        jobScheduler = new JobScheduler(regCenter, elasticJob, jobConfig);
        instanceService = new InstanceService(regCenter, jobConfig.getJobName());
    }
    
    /**
     * Execute job.
     */
    public void execute() {
        instanceService.triggerAllInstances();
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
