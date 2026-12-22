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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.timeout;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

class ScheduleKeptShardingItemE2ETest extends BaseE2ETest {
    
    ScheduleKeptShardingItemE2ETest() {
        super(TestType.SCHEDULE, new IgnoreInterruptionOnceJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").overwrite(true).executionTimeoutMillis(200L).build();
    }
    
    @Test
    void assertTimedOutShardingItemIsNotRunAgainWhileItsThreadRuns() {
        IgnoreInterruptionOnceJob job = (IgnoreInterruptionOnceJob) getElasticJob();
        Awaitility.await().atMost(15L, TimeUnit.SECONDS).until(() -> 1 == job.getExecutionCount());
        // The execution times out, but its thread ignores the interruption, so the triggers which fire meanwhile are missed and nothing runs the sharding item again.
        Awaitility.await().during(3L, TimeUnit.SECONDS).atMost(10L, TimeUnit.SECONDS).until(() -> 1 == job.getExecutionCount());
        job.release();
        // The next execution after the thread has returned runs the regular round, and then the missed one right after it, as misfire is enabled.
        Awaitility.await().atMost(15L, TimeUnit.SECONDS).until(() -> hasBackToBackExecutions(job.getStartMillis()));
    }
    
    // Regular rounds are a second apart, so two executions which start less than half a second apart are a regular round and the misfired execution after it.
    private static boolean hasBackToBackExecutions(final List<Long> startMillis) {
        for (int i = 1; i < startMillis.size(); i++) {
            if (500L > startMillis.get(i) - startMillis.get(i - 1)) {
                return true;
            }
        }
        return false;
    }
}
