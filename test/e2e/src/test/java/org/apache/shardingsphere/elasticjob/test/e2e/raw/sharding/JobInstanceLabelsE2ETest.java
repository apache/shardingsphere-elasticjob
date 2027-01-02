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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.sharding;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.env.IpUtils;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureJobImpl;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.strategy.E2EFixtureJobShardingStrategy;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobInstanceLabelsE2ETest extends BaseE2ETest {
    
    private static final String LABELS = "zone-a," + E2EFixtureJobShardingStrategy.LABEL;
    
    JobInstanceLabelsE2ETest() {
        super(TestType.SCHEDULE, new E2EFixtureJobImpl());
    }
    
    @BeforeAll
    static void setUpLabels() {
        System.setProperty(JobInstance.INSTANCE_LABELS, " zone-a , " + E2EFixtureJobShardingStrategy.LABEL + " ");
    }
    
    @AfterAll
    static void tearDownLabels() {
        System.clearProperty(JobInstance.INSTANCE_LABELS);
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 3).cron("0/1 * * * * ?").jobShardingStrategyType("E2E-LABEL").overwrite(true).build();
    }
    
    @Test
    void assertShardingByJobInstanceLabels() {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertTrue(((E2EFixtureJobImpl) getElasticJob()).isCompleted()));
        JobInstance localJobInstance = JobRegistry.getInstance().getJobInstance(getJobName());
        assertThat(localJobInstance.getLabels(), is(LABELS));
        assertThat(getRegistryCenter().get("/" + getJobName() + "/instances/" + localJobInstance.getJobInstanceId()), containsString("labels: " + LABELS + "\n"));
        List<JobInstance> actual = E2EFixtureJobShardingStrategy.getShardingJobInstances(getJobName());
        assertThat(actual.size(), is(1));
        assertThat(actual.get(0).getJobInstanceId(), is(localJobInstance.getJobInstanceId()));
        assertThat(actual.get(0).getServerIp(), is(IpUtils.getIp()));
        assertThat(actual.get(0).getLabels(), is(LABELS));
    }
}
