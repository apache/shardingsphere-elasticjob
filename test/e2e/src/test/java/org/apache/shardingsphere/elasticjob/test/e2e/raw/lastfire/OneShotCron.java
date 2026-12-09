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
     * @param delaySeconds seconds from now to the only fire time
     * @return cron expression
     */
    static String createFiringAfterSeconds(final int delaySeconds) {
        LocalDateTime fireTime = LocalDateTime.now().plusSeconds(delaySeconds);
        return String.format("%d %d %d %d %d ? %d", fireTime.getSecond(), fireTime.getMinute(), fireTime.getHour(), fireTime.getDayOfMonth(), fireTime.getMonthValue(), fireTime.getYear());
    }
}
