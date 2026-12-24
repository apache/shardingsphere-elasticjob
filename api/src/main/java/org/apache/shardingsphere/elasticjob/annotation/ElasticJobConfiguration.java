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

package org.apache.shardingsphere.elasticjob.annotation;

import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.apache.shardingsphere.elasticjob.api.JobExtraConfigurationFactory;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The annotation that specify a job of elastic.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ElasticJobConfiguration {
    
    /**
     * Job name.
     * 
     * @return job name
     */
    String jobName();
    
    /**
     * CRON expression, control the job trigger time.
     * 
     * @return cron
     */
    String cron() default "";
    
    /**
     * Time zone of CRON.
     * 
     * @return time zone
     */
    String timeZone() default "";
    
    /**
     * Fixed rate in milliseconds, an alternative to CRON expression to control the job trigger time.
     * 
     * <p>
     * Mutually exclusive with {@link #cron()}, 0 means the fixed rate is not set.
     * The job is triggered at every integer multiple of the fixed rate, counted from the epoch.
     * </p>
     * 
     * @return fixed rate milliseconds
     */
    long fixedRateMillis() default 0L;
    
    /**
     * Registry center name.
     * 
     * @return registry center
     */
    String registryCenter() default "";
    
    /**
     * Sharding total count.
     * 
     * @return sharding total count
     */
    int shardingTotalCount();
    
    /**
     * Sharding item parameters.
     * 
     * @return sharding item parameters
     */
    String shardingItemParameters() default "";
    
    /**
     * Job parameter.
     * 
     * @return job parameter
     */
    String jobParameter() default "";
    
    /**
     * Monitor job execution status.
     * 
     * @return monitor execution
     */
    boolean monitorExecution() default true;
    
    /**
     * Enable or disable job failover.
     * 
     * @return failover
     */
    boolean failover() default false;
    
    /**
     * Enable or disable the missed task to re-execute.
     * 
     * @return misfire
     */
    boolean misfire() default true;
    
    /**
     * The maximum value for time difference between server and registry center in seconds.
     * 
     * @return max time diff seconds
     */
    int maxTimeDiffSeconds() default -1;
    
    /**
     * Service scheduling interval in minutes for repairing job server inconsistent state.
     * 
     * @return reconcile interval minutes
     */
    int reconcileIntervalMinutes() default 10;
    
    /**
     * Job sharding strategy type.
     * 
     * @return job sharding strategy type
     */
    String jobShardingStrategyType() default "";
    
    /**
     * Job executor thread pool size provider type.
     * 
     * @return job executor thread pool size provider type
     */
    String jobExecutorThreadPoolSizeProviderType() default "";
    
    /**
     * Job error handler type.
     * 
     * <p>
     * Multiple types can be separated by commas, such as {@code EMAIL,DINGTALK,THROW}.
     * They are invoked one by one in the declared order, and all of them are invoked even if some fail.
     * </p>
     * 
     * @return job error handler type, multiple types are separated by commas
     */
    String jobErrorHandlerType() default "";
    
    /**
     * Job listener types.
     * 
     * @return job listener types
     */
    String[] jobListenerTypes() default {};
    
    /**
     * Extra configurations.
     * 
     * @return extra configurations
     */
    Class<? extends JobExtraConfigurationFactory>[] extraConfigurations() default {};
    
    /**
     * Job description.
     * 
     * @return description
     */
    String description() default "";
    
    /**
     * Job properties.
     * 
     * @return properties
     */
    ElasticJobProp[] props() default {};
    
    /**
     * Enable or disable start the job.
     * 
     * @return disabled
     */
    boolean disabled() default false;
    
    /**
     * Enable or disable local configuration override registry center configuration.
     * 
     * @return overwrite
     */
    boolean overwrite() default false;
    
    /**
     * Job label.
     * 
     * <p>
     * A job with a label only runs on the job instances which have the label in their instance labels,
     * which are set by the system property {@code elasticjob.instance.labels} or the environment variable {@code ELASTICJOB_INSTANCE_LABELS}.
     * A job without a label runs on every job instance.
     * </p>
     *
     * @return label, which is a single label
     */
    String label() default "";
    
    /**
     * Enable or disable static sharding.
     *
     * @return static sharding
     */
    boolean staticSharding() default false;
    
    /**
     * Maximum time in milliseconds that the coordination wait loops, such as sharding and leader election, block before giving up.
     *
     * @return max wait milliseconds
     */
    long maxWaitMillis() default 60_000L;
    
    /**
     * Shut down the job on the local instance after its cron expression has fired for the last time.
     *
     * <p>
     * It only takes effect for a job scheduled by a cron expression that has a last fire time, such as one that specifies the year.
     * </p>
     *
     * @return shutdown after last fire
     */
    boolean shutdownAfterLastFire() default false;
    
    /**
     * Execution timeout in milliseconds of each sharding item, 0 means no timeout.
     *
     * @return execution timeout milliseconds
     */
    long executionTimeoutMillis() default 0L;
    
    /**
     * Names of the upstream jobs which this job depends on.
     *
     * @return names of the upstream jobs
     */
    String[] dependsOn() default {};
    
    /**
     * Dependency mode, which takes effect only for a job which depends on other jobs.
     *
     * @return dependency mode
     */
    JobDependencyMode dependencyMode() default JobDependencyMode.JOB;
}
