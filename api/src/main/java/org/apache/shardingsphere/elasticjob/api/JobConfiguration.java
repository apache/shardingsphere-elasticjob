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

package org.apache.shardingsphere.elasticjob.api;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.Properties;

/**
 * ElasticJob configuration.
 */
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Getter
public final class JobConfiguration {
    
    private final String jobName;
    
    private final String cron;
    
    private final String timeZone;
    
    private final long fixedRateMillis;
    
    private final int shardingTotalCount;
    
    private final String shardingItemParameters;
    
    private final String jobParameter;
    
    private final boolean monitorExecution;
    
    private final boolean failover;
    
    private final boolean misfire;
    
    private final int maxTimeDiffSeconds;
    
    private final int reconcileIntervalMinutes;
    
    private final String jobShardingStrategyType;
    
    private final String jobExecutorThreadPoolSizeProviderType;
    
    private final String jobErrorHandlerType;
    
    private final Collection<String> jobListenerTypes;
    
    private final Collection<JobExtraConfiguration> extraConfigurations;
    
    private final String description;
    
    private final Properties props;
    
    private final boolean disabled;
    
    private final boolean overwrite;
    
    private final String label;
    
    private final boolean staticSharding;
    
    private final long maxWaitMillis;
    
    private final boolean shutdownAfterLastFire;
    
    private final long executionTimeoutMillis;
    
    private final Collection<String> dependsOn;
    
    private final JobDependencyMode dependencyMode;
    
    /**
     * Create ElasticJob configuration builder.
     *
     * @param jobName job name
     * @param shardingTotalCount sharding total count
     * @return ElasticJob configuration builder
     */
    public static Builder newBuilder(final String jobName, final int shardingTotalCount) {
        return new Builder(jobName, shardingTotalCount);
    }
    
    /**
     * Judge whether the job is triggered periodically by a CRON expression or a fixed rate.
     *
     * <p>
     * A job without a CRON expression and a fixed rate is a one-off job, it only runs when it is triggered manually.
     * </p>
     *
     * @return true if the job has a CRON expression or a fixed rate, false if the job is a one-off job
     */
    public boolean isSchedule() {
        return !Strings.isNullOrEmpty(cron) || fixedRateMillis > 0;
    }
    
    /**
     * Judge whether the job depends on other jobs, so that it runs for the completed rounds of its upstream jobs.
     *
     * @return true if the job depends on other jobs, false otherwise
     */
    public boolean isDependent() {
        return !dependsOn.isEmpty();
    }
    
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static class Builder {
        
        private final String jobName;
        
        private String cron;
        
        private String timeZone;
        
        private long fixedRateMillis;
        
        private final int shardingTotalCount;
        
        private String shardingItemParameters = "";
        
        private String jobParameter = "";
        
        private boolean monitorExecution = true;
        
        private boolean failover;
        
        private boolean misfire = true;
        
        private int maxTimeDiffSeconds = -1;
        
        private int reconcileIntervalMinutes = 10;
        
        private String jobShardingStrategyType;
        
        private String jobExecutorThreadPoolSizeProviderType;
        
        private String jobErrorHandlerType;
        
        private final Collection<String> jobListenerTypes = new ArrayList<>();
        
        private final Collection<JobExtraConfiguration> extraConfigurations = new LinkedList<>();
        
        private String description = "";
        
        private final Properties props = new Properties();
        
        private boolean disabled;
        
        private boolean overwrite;
        
        private String label;
        
        private boolean staticSharding;
        
        private long maxWaitMillis = 60_000L;
        
        private boolean shutdownAfterLastFire;
        
        private long executionTimeoutMillis;
        
        private final Collection<String> dependsOn = new LinkedHashSet<>();
        
        private JobDependencyMode dependencyMode = JobDependencyMode.JOB;
        
        /**
         * Cron expression.
         *
         * @param cron cron expression
         * @return job configuration builder
         */
        public Builder cron(final String cron) {
            if (null != cron) {
                this.cron = cron;
            }
            return this;
        }
        
        /**
         * time zone.
         *
         * @param timeZone the time zone
         * @return job configuration builder
         */
        public Builder timeZone(final String timeZone) {
            if (null != timeZone) {
                this.timeZone = timeZone;
            }
            return this;
        }
        
        /**
         * Set fixed rate in milliseconds, an alternative to CRON expression to control the job trigger time.
         *
         * <p>
         * The job is triggered at every integer multiple of the fixed rate, counted from the epoch.
         * So all job instances are triggered at the same moments, as long as the clocks of the servers are synchronized.
         * A trigger missed because the previous execution is still running is skipped, and handled by misfire if it is enabled.
         * Time zone does not take effect on fixed rate.
         * Fixed rate and CRON expression are mutually exclusive, 0 means the fixed rate is not set.
         * </p>
         *
         * @param fixedRateMillis fixed rate in milliseconds
         * @return job configuration builder
         */
        public Builder fixedRateMillis(final long fixedRateMillis) {
            this.fixedRateMillis = fixedRateMillis;
            return this;
        }
        
        /**
         * Set mapper of sharding items and sharding parameters.
         *
         * <p>
         * sharding item and sharding parameter split by =, multiple sharding items and sharding parameters split by comma, just like map.
         * Sharding item start from zero, cannot equal to great than sharding total count.
         * For example:
         * 0=a,1=b,2=c
         * </p>
         *
         * @param shardingItemParameters mapper of sharding items and sharding parameters
         * @return job configuration builder
         */
        public Builder shardingItemParameters(final String shardingItemParameters) {
            if (null != shardingItemParameters) {
                this.shardingItemParameters = shardingItemParameters;
            }
            return this;
        }
        
        /**
         * Set job parameter.
         *
         * @param jobParameter job parameter
         *
         * @return job configuration builder
         */
        public Builder jobParameter(final String jobParameter) {
            if (null != jobParameter) {
                this.jobParameter = jobParameter;
            }
            return this;
        }
        
        /**
         * Set enable or disable monitor execution.
         *
         * <p>
         * For short interval job, it is better to disable monitor execution to improve performance. 
         * It can't guarantee repeated data fetch and can't failover if disable monitor execution, please keep idempotence in job.
         * For long interval job, it is better to enable monitor execution to guarantee fetch data exactly once.
         * </p>
         *
         * @param monitorExecution monitor job execution status 
         * @return ElasticJob configuration builder
         */
        public Builder monitorExecution(final boolean monitorExecution) {
            this.monitorExecution = monitorExecution;
            return this;
        }
        
        /**
         * Set enable failover.
         *
         * <p>
         * Only for `monitorExecution` enabled.
         * </p> 
         *
         * @param failover enable or disable failover
         * @return job configuration builder
         */
        public Builder failover(final boolean failover) {
            this.failover = failover;
            return this;
        }
        
        /**
         * Set enable misfire.
         *
         * @param misfire enable or disable misfire
         * @return job configuration builder
         */
        public Builder misfire(final boolean misfire) {
            this.misfire = misfire;
            return this;
        }
        
        /**
         * Set max tolerate time different seconds between job server and registry center.
         *
         * <p>
         * ElasticJob will throw exception if exceed max tolerate time different seconds.
         * -1 means do not check.
         * </p>
         *
         * @param maxTimeDiffSeconds max tolerate time different seconds between job server and registry center
         * @return ElasticJob configuration builder
         */
        public Builder maxTimeDiffSeconds(final int maxTimeDiffSeconds) {
            this.maxTimeDiffSeconds = maxTimeDiffSeconds;
            return this;
        }
        
        /**
         * Set reconcile interval minutes for job sharding status.
         *
         * <p>
         * Monitor the status of the job server at regular intervals, and resharding if incorrect.
         * </p>
         *
         * @param reconcileIntervalMinutes reconcile interval minutes for job sharding status
         * @return ElasticJob configuration builder
         */
        public Builder reconcileIntervalMinutes(final int reconcileIntervalMinutes) {
            this.reconcileIntervalMinutes = reconcileIntervalMinutes;
            return this;
        }
        
        /**
         * Set job sharding strategy type.
         *
         * <p>
         * Default for {@code AverageAllocationJobShardingStrategy}.
         * </p>
         *
         * @param jobShardingStrategyType job sharding strategy type
         * @return ElasticJob configuration builder
         */
        public Builder jobShardingStrategyType(final String jobShardingStrategyType) {
            if (null != jobShardingStrategyType) {
                this.jobShardingStrategyType = jobShardingStrategyType;
            }
            return this;
        }
        
        /**
         * Set job executor thread pool size provider type.
         *
         * @param jobExecutorThreadPoolSizeProviderType job executor thread pool size provider type
         * @return job configuration builder
         */
        public Builder jobExecutorThreadPoolSizeProviderType(final String jobExecutorThreadPoolSizeProviderType) {
            this.jobExecutorThreadPoolSizeProviderType = jobExecutorThreadPoolSizeProviderType;
            return this;
        }
        
        /**
         * Set job error handler type.
         *
         * <p>
         * Multiple types can be separated by commas, such as {@code EMAIL,DINGTALK,THROW}.
         * They are invoked one by one in the declared order, and all of them are invoked even if some fail.
         * The default job error handler is used if no type is specified.
         * </p>
         *
         * @param jobErrorHandlerType job error handler type, multiple types are separated by commas
         * @return job configuration builder
         */
        public Builder jobErrorHandlerType(final String jobErrorHandlerType) {
            this.jobErrorHandlerType = jobErrorHandlerType;
            return this;
        }
        
        /**
         * Set job listener types.
         *
         * @param jobListenerTypes job listener types
         * @return ElasticJob configuration builder
         */
        public Builder jobListenerTypes(final String... jobListenerTypes) {
            this.jobListenerTypes.addAll(Arrays.asList(jobListenerTypes));
            return this;
        }
        
        /**
         * Add extra configurations.
         *
         * @param extraConfig job extra configuration
         * @return job configuration builder
         */
        public Builder addExtraConfigurations(final JobExtraConfiguration extraConfig) {
            extraConfigurations.add(extraConfig);
            return this;
        }
        
        /**
         * Set job description.
         *
         * @param description job description
         * @return job configuration builder
         */
        public Builder description(final String description) {
            if (null != description) {
                this.description = description;
            }
            return this;
        }
        
        /**
         * Set property.
         *
         * @param key property key
         * @param value property value
         * @return job configuration builder
         */
        public Builder setProperty(final String key, final String value) {
            props.setProperty(key, value);
            return this;
        }
        
        /**
         * Set whether disable job when start.
         * 
         * <p>
         * Using in job deploy, start job together after deploy.
         * </p>
         *
         * @param disabled whether disable job when start
         * @return ElasticJob configuration builder
         */
        public Builder disabled(final boolean disabled) {
            this.disabled = disabled;
            return this;
        }
        
        /**
         * Set whether overwrite local configuration to registry center when job startup. 
         * 
         * <p>
         *  If overwrite enabled, every startup will use local configuration.
         * </p>
         *
         * @param overwrite whether overwrite local configuration to registry center when job startup
         * @return ElasticJob configuration builder
         */
        public Builder overwrite(final boolean overwrite) {
            this.overwrite = overwrite;
            return this;
        }
        
        /**
         * Set label.
         * 
         * <p>
         * A job with a label only runs on the job instances which have the label in their instance labels,
         * which are set by the system property {@code elasticjob.instance.labels} or the environment variable {@code ELASTICJOB_INSTANCE_LABELS}.
         * A job without a label, that is a null or blank one, runs on every job instance.
         * </p>
         *
         * @param label label, which is a single label
         * @return ElasticJob configuration builder
         */
        public Builder label(final String label) {
            this.label = label;
            return this;
        }
        
        /**
         * Set static sharding.
         *
         * @param staticSharding static sharding
         * @return ElasticJob configuration builder
         */
        public Builder staticSharding(final boolean staticSharding) {
            this.staticSharding = staticSharding;
            return this;
        }
        
        /**
         * Set max wait milliseconds for coordination wait loops (e.g. sharding, leader election) to give up instead of blocking indefinitely.
         *
         * <p>
         * Each wait is bounded separately. When the limit elapses or the waiting thread is interrupted, the wait stops, the situation is reported to the job error handler,
         * and the caller continues without the awaited state having been reached.
         * </p>
         *
         * @param maxWaitMillis max wait milliseconds
         * @return ElasticJob configuration builder
         */
        public Builder maxWaitMillis(final long maxWaitMillis) {
            this.maxWaitMillis = maxWaitMillis;
            return this;
        }
        
        /**
         * Set whether to shut down the job on the local instance after its cron expression has fired for the last time.
         *
         * <p>
         * It only takes effect for a job scheduled by a cron expression that has a last fire time, such as one that specifies the year.
         * When the cron expression has no more fire times, that is, when its last fire has completed or has been missed,
         * the job is shut down on this instance and can no longer be triggered, manually or by failover.
         * The job configuration and the other data in the registry center are kept.
         * A job without a cron expression, such as a one-off job, ignores it.
         * </p>
         *
         * @param shutdownAfterLastFire whether to shut down the job after its cron expression has fired for the last time
         * @return ElasticJob configuration builder
         */
        public Builder shutdownAfterLastFire(final boolean shutdownAfterLastFire) {
            this.shutdownAfterLastFire = shutdownAfterLastFire;
            return this;
        }
        
        /**
         * Set execution timeout milliseconds of each sharding item.
         *
         * <p>
         * The timeout is measured for each sharding item separately, from the time the sharding item starts to execute.
         * When a sharding item is still running after the timeout, the thread executing it is interrupted,
         * the sharding item is reported as failed to the event tracing and to the job error handler, and the job stops waiting for it.
         * Interruption is cooperative: the job has to respond to it to stop, otherwise it keeps running and occupying its executor thread.
         * 0 means no timeout.
         * </p>
         *
         * @param executionTimeoutMillis execution timeout milliseconds of each sharding item
         * @return ElasticJob configuration builder
         */
        public Builder executionTimeoutMillis(final long executionTimeoutMillis) {
            this.executionTimeoutMillis = executionTimeoutMillis;
            return this;
        }
        
        /**
         * Set the upstream jobs which this job depends on, the names are added to the ones already set.
         *
         * <p>
         * A dependent job has no CRON expression and no fixed rate, it runs for each round of its upstream jobs which has not run yet, once they have completed it.
         * A round is completed when a sharding item has completed successfully, and a failed sharding item is retried for the next completed round.
         * Triggering a dependent job manually runs only the sharding items which are ready, and a job runs nothing while none of its sharding items is ready.
         * The upstream jobs must be in the same namespace of the registry center, and a cycle of dependencies is rejected when the job starts.
         * </p>
         *
         * @param dependsOn names of the upstream jobs
         * @return job configuration builder
         */
        public Builder dependsOn(final String... dependsOn) {
            this.dependsOn.addAll(Arrays.asList(dependsOn));
            return this;
        }
        
        /**
         * Set dependency mode, which takes effect only for a job which depends on other jobs.
         *
         * @param dependencyMode dependency mode, {@link JobDependencyMode#JOB} if null
         * @return job configuration builder
         */
        public Builder dependencyMode(final JobDependencyMode dependencyMode) {
            if (null != dependencyMode) {
                this.dependencyMode = dependencyMode;
            }
            return this;
        }
        
        /**
         * Build ElasticJob configuration.
         * 
         * @return ElasticJob configuration
         */
        public final JobConfiguration build() {
            Preconditions.checkArgument(!Strings.isNullOrEmpty(jobName), "jobName can not be empty.");
            Preconditions.checkArgument(shardingTotalCount > 0, "shardingTotalCount should larger than zero.");
            Preconditions.checkArgument(executionTimeoutMillis >= 0L, "executionTimeoutMillis can not be negative.");
            Preconditions.checkArgument(fixedRateMillis >= 0, "fixedRateMillis should not be negative, but was %s.", fixedRateMillis);
            Preconditions.checkArgument(0 == fixedRateMillis || Strings.isNullOrEmpty(cron),
                    "cron and fixedRateMillis are mutually exclusive, but cron was '%s' and fixedRateMillis was %s.", cron, fixedRateMillis);
            Preconditions.checkArgument(dependsOn.stream().noneMatch(Strings::isNullOrEmpty), "Names of upstream jobs can not be empty.");
            Preconditions.checkArgument(!dependsOn.contains(jobName), "Job '%s' can not depend on itself.", jobName);
            boolean scheduled = !Strings.isNullOrEmpty(cron) || 0 != fixedRateMillis;
            Preconditions.checkArgument(dependsOn.isEmpty() || !scheduled,
                    "Job '%s' depends on other jobs, so it can not set cron or fixedRateMillis, but cron was '%s' and fixedRateMillis was %s.", jobName, cron, fixedRateMillis);
            // The task ID joins the job name with other parts by "@-@", and the name has to be read back from it.
            Preconditions.checkArgument((jobName + "@-@").indexOf("@-@") == jobName.length(), "jobName can not contain '@-@' or end with '@-', but was '%s'.", jobName);
            return new JobConfiguration(jobName, cron, timeZone, fixedRateMillis, shardingTotalCount, shardingItemParameters, jobParameter,
                    monitorExecution, failover, misfire, maxTimeDiffSeconds, reconcileIntervalMinutes,
                    jobShardingStrategyType, jobExecutorThreadPoolSizeProviderType, jobErrorHandlerType, jobListenerTypes,
                    extraConfigurations, description, props, disabled, overwrite, label, staticSharding, maxWaitMillis, shutdownAfterLastFire, executionTimeoutMillis,
                    dependsOn, dependencyMode);
        }
    }
}
