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
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThanOrEqualTo;

class ItemModeDependencyE2ETest extends BaseE2ETest {
    
    ItemModeDependencyE2ETest() {
        super(TestType.SCHEDULE, new CountingJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 2).cron("0/1 * * * * ?").overwrite(true).build();
    }
    
    @Test
    void assertEachDependentItemRunsAtMostOncePerCompletedRoundOfSameIndexUpstreamItem() {
        CountingJob downstreamJob = new CountingJob();
        OneOffJobBootstrap downstream = new OneOffJobBootstrap(getRegistryCenter(), downstreamJob,
                JobConfiguration.newBuilder(getJobName() + "_downstream", 2).dependsOn(getJobName()).dependencyMode(JobDependencyMode.ITEM).overwrite(true).build());
        try {
            CountingJob upstreamJob = (CountingJob) getElasticJob();
            Awaitility.await().atMost(60L, TimeUnit.SECONDS).untilAsserted(() -> {
                assertThat(downstreamJob.getExecutionCount(0), greaterThanOrEqualTo(3));
                assertThat(downstreamJob.getExecutionCount(1), greaterThanOrEqualTo(3));
            });
            for (int item = 0; item < 2; item++) {
                assertThat(downstreamJob.getExecutionCount(item), lessThanOrEqualTo(upstreamJob.getExecutionCount(item)));
            }
        } finally {
            downstream.shutdown();
        }
    }
}
