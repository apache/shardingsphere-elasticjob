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

package org.apache.shardingsphere.elasticjob.kernel.internal.sharding;

import com.google.common.base.Strings;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;

/**
 * Tolerance when comparing the scheduled fire times of the job instances of a job.
 */
public final class FireTimeTolerance {
    
    /**
     * The tolerance is not known from the trigger and is read from the job configuration.
     */
    public static final long UNRESOLVED = -1L;
    
    // A CRON expression fires at least one second apart, so fires within this window are the same fire.
    private static final long CRON_MILLISECONDS = 500L;
    
    // Manual triggers and one-off jobs give each job instance its own fire time, so clocks of the job instances can differ.
    // The window stays below the one-second retry wait, so the next fire of a job is not taken for the same fire.
    private static final long MANUAL_MILLISECONDS = 900L;
    
    private FireTimeTolerance() {
    }
    
    /**
     * Get the tolerance of a fire which a CRON trigger caused.
     *
     * @return tolerance in milliseconds
     */
    public static long forCron() {
        return CRON_MILLISECONDS;
    }
    
    /**
     * Get the tolerance of a fire which a fixed rate trigger caused.
     *
     * @param fixedRateMillis fixed rate in milliseconds
     * @return tolerance in milliseconds
     */
    public static long forFixedRate(final long fixedRateMillis) {
        return Math.min(CRON_MILLISECONDS, fixedRateMillis / 2L);
    }
    
    /**
     * Get the tolerance of a fire which a manual trigger or a one-off trigger caused.
     *
     * @return tolerance in milliseconds
     */
    public static long forManual() {
        return MANUAL_MILLISECONDS;
    }
    
    /**
     * Get the tolerance from the job configuration, for a fire whose trigger is not known.
     *
     * @param jobConfig job configuration, or null if there is none
     * @return tolerance in milliseconds
     */
    public static long fromJobConfiguration(final JobConfiguration jobConfig) {
        if (null == jobConfig) {
            return forCron();
        }
        long fixedRateMillis = jobConfig.getFixedRateMillis();
        if (fixedRateMillis > 0L) {
            return forFixedRate(fixedRateMillis);
        }
        return Strings.isNullOrEmpty(jobConfig.getCron()) ? forManual() : forCron();
    }
}
