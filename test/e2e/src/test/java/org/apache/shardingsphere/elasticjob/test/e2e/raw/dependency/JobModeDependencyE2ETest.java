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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.dependency;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThanOrEqualTo;

class JobModeDependencyE2ETest extends BaseE2ETest {
    
    JobModeDependencyE2ETest() {
        super(TestType.SCHEDULE, new CountingJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").overwrite(true).build();
    }
    
    @Test
    void assertDependentJobRunsAtMostOncePerCompletedRoundOfUpstreamJob() {
        CountingJob downstreamJob = new CountingJob();
        OneOffJobBootstrap downstream = new OneOffJobBootstrap(getRegistryCenter(), downstreamJob,
                JobConfiguration.newBuilder(getJobName() + "_downstream", 1).dependsOn(getJobName()).overwrite(true).build());
        try {
            CountingJob upstreamJob = (CountingJob) getElasticJob();
            Awaitility.await().atMost(60L, TimeUnit.SECONDS).untilAsserted(() -> assertThat(downstreamJob.getExecutionCount(0), greaterThanOrEqualTo(3)));
            // The downstream count is read first, so every run it has made is matched by a round of the upstream job completed before it.
            assertThat(downstreamJob.getExecutionCount(0), lessThanOrEqualTo(upstreamJob.getExecutionCount(0)));
        } finally {
            downstream.shutdown();
        }
    }
}
