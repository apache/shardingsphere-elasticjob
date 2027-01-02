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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.tracing;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Collections;

class ScheduledExecutionSourceE2ETest extends BaseExecutionSourceE2ETest {
    
    ScheduledExecutionSourceE2ETest() {
        super(TestType.SCHEDULE);
    }
    
    // The job is scheduled once, a few seconds after the test has started, so that the schedule does not run it again next to the manual run.
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        ZonedDateTime fireTime = ZonedDateTime.now().plusSeconds(5L);
        String cron = String.format("%d %d %d %d %d ?", fireTime.getSecond(), fireTime.getMinute(), fireTime.getHour(), fireTime.getDayOfMonth(), fireTime.getMonthValue());
        return trace(JobConfiguration.newBuilder(jobName, 1).cron(cron).overwrite(true).build());
    }
    
    @Test
    void assertExecutionSource() {
        awaitExecutionSources(Collections.singletonList("NORMAL_TRIGGER"));
        triggerByOperateAPI();
        awaitExecutionSources(Arrays.asList("NORMAL_TRIGGER", "MANUAL_TRIGGER"));
    }
}
