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

package org.apache.shardingsphere.elasticjob.kernel.internal.config;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.quartz.CronExpression;

import java.util.TimeZone;

/**
 * Validator of the schedule of a job.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JobScheduleValidator {
    
    /**
     * Check that a job with a CRON expression can be scheduled, so that a configuration which cannot be is not stored.
     *
     * @param jobConfig job configuration
     * @throws IllegalArgumentException if the CRON expression or the time zone is invalid
     */
    public static void validate(final JobConfiguration jobConfig) {
        if (Strings.isNullOrEmpty(jobConfig.getCron())) {
            return;
        }
        Preconditions.checkArgument(CronExpression.isValidExpression(jobConfig.getCron()), "Invalid cron expression '%s'.", jobConfig.getCron());
        parseTimeZone(jobConfig.getTimeZone());
    }
    
    /**
     * Parse the time zone of a CRON expression.
     *
     * @param timeZone time zone, which is GMT or a GMT offset such as GMT+08:00, or null or empty for the default one
     * @return time zone
     * @throws IllegalArgumentException if the time zone does not start with GMT or its offset cannot be parsed
     */
    public static TimeZone parseTimeZone(final String timeZone) {
        if (Strings.isNullOrEmpty(timeZone)) {
            return TimeZone.getDefault();
        }
        Preconditions.checkArgument(timeZone.startsWith("GMT"), "Invalid time zone specification '%s'.", timeZone);
        TimeZone result = TimeZone.getTimeZone(timeZone);
        // An ID which cannot be parsed gives the zone GMT instead of an error, while an offset of zero keeps an ID such as GMT+00:00.
        Preconditions.checkArgument(!"GMT".equals(result.getID()) || "GMT".equals(timeZone), "Invalid time zone specification '%s'.", timeZone);
        return result;
    }
}
