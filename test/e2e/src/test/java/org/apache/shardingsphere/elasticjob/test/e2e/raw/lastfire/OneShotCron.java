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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.lastfire;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * One shot cron.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class OneShotCron {
    
    /**
     * Create a cron expression that fires only once, a few seconds from now.
     *
     * <p>
     * The expression specifies the second, minute, hour, day, month and year, so it has no fire time after that one.
     * </p>
     *
     * <p>
     * The delay has to cover the time from creating the configuration to scheduling the job, as the scheduler rejects a trigger whose fire time has
     * passed. That time includes the first use of the job bootstrap and of the spy in a JVM, which is long on a cold Windows runner.
     * </p>
     *
     * @param delaySeconds seconds from now to the only fire time
     * @return cron expression
     */
    static String createFiringAfterSeconds(final int delaySeconds) {
        LocalDateTime fireTime = LocalDateTime.now().plusSeconds(delaySeconds);
        return String.format("%d %d %d %d %d ? %d", fireTime.getSecond(), fireTime.getMinute(), fireTime.getHour(), fireTime.getDayOfMonth(), fireTime.getMonthValue(), fireTime.getYear());
    }
    
    /**
     * Get the time at which a cron expression fires.
     *
     * <p>
     * The seconds field may list several seconds of the same minute, such as {@code 5,7}. The time of the last of them is returned.
     * </p>
     *
     * @param cron cron expression created by {@link #createFiringAfterSeconds(int)}, or one listing several seconds of the same minute
     * @return fire time in milliseconds since the epoch
     */
    static long getFireTimeMillis(final String cron) {
        String[] fields = cron.split(" ");
        String[] seconds = fields[0].split(",");
        LocalDateTime fireTime = LocalDateTime.of(Integer.parseInt(fields[6]), Integer.parseInt(fields[4]), Integer.parseInt(fields[3]),
                Integer.parseInt(fields[2]), Integer.parseInt(fields[1]), Integer.parseInt(seconds[seconds.length - 1]));
        return fireTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
