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

import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;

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
        // The next execution after the thread has returned runs the regular round and then the missed one, as misfire is enabled. A regular round alone gives 2.
        Awaitility.await().atMost(15L, TimeUnit.SECONDS).untilAsserted(() -> assertThat(job.getExecutionCount(), greaterThanOrEqualTo(3)));
    }
}
