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

import java.time.ZoneId;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * Validator of the schedule of a job.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JobScheduleValidator {
    
    private static final Set<String> ZONE_IDS = ZoneId.getAvailableZoneIds();
    
    private static final String INVALID_TIME_ZONE = "Invalid time zone specification '%s'. Expected GMT, a GMT offset such as GMT+08:00 or a region ID such as America/New_York.";
    
    /**
     * Check that a job with a CRON expression can be scheduled, so that a configuration which cannot be is not stored.
     *
     * @param jobConfig job configuration
     * @throws IllegalArgumentException if the CRON expression or the time zone is invalid
     * @throws IllegalStateException if Quartz cannot schedule any CRON expression in this JVM
     */
    public static void validate(final JobConfiguration jobConfig) {
        if (Strings.isNullOrEmpty(jobConfig.getCron())) {
            return;
        }
        // Checked first, as Quartz rejects every expression without a year then.
        checkCronSupported();
        Preconditions.checkArgument(CronExpression.isValidExpression(jobConfig.getCron()), "Invalid cron expression '%s'.", jobConfig.getCron());
        parseTimeZone(jobConfig.getTimeZone());
    }
    
    /**
     * Check that Quartz can schedule CRON expressions in this JVM.
     *
     * <p>
     * Quartz takes the current year from the calendar of the default locale when it is loaded. With a calendar which counts the years of an era, such as the Japanese
     * imperial calendar, that year is far in the past, so Quartz rejects expressions without a year and never fires the other ones.
     * </p>
     *
     * @throws IllegalStateException if Quartz has been loaded with such a calendar
     */
    public static void checkCronSupported() {
        checkCronSupported(CronExpression.MAX_YEAR);
    }
    
    static void checkCronSupported(final int quartzMaxYear) {
        Preconditions.checkState(quartzMaxYear >= new GregorianCalendar().get(Calendar.YEAR),
                "Quartz cannot schedule CRON expressions, as the calendar of the default locale was not Gregorian when Quartz was loaded, the default format locale is '%s'. "
                        + "Start the JVM with a Gregorian calendar, for example with -Duser.extensions=u-ca-gregory on JDK 11 or later.",
                Locale.getDefault(Locale.Category.FORMAT));
    }
    
    /**
     * Parse the time zone of a CRON expression.
     *
     * @param timeZone region ID, GMT or a GMT offset such as GMT+08:00, or null or empty for the JVM default
     * @return time zone
     * @throws IllegalArgumentException if the region ID is unknown or the GMT offset cannot be parsed
     */
    public static TimeZone parseTimeZone(final String timeZone) {
        if (Strings.isNullOrEmpty(timeZone)) {
            return TimeZone.getDefault();
        }
        if (!timeZone.startsWith("GMT")) {
            Preconditions.checkArgument(ZONE_IDS.contains(timeZone), INVALID_TIME_ZONE, timeZone);
            return TimeZone.getTimeZone(ZoneId.of(timeZone));
        }
        TimeZone result = TimeZone.getTimeZone(timeZone);
        // An ID which cannot be parsed gives the zone GMT instead of an error, while an offset of zero keeps an ID such as GMT+00:00.
        Preconditions.checkArgument(!"GMT".equals(result.getID()) || "GMT".equals(timeZone), INVALID_TIME_ZONE, timeZone);
        return result;
    }
}
