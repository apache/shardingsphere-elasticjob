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
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ItemFence;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

class AssignmentWithoutFenceE2ETest extends BaseE2ETest {
    
    AssignmentWithoutFenceE2ETest() {
        super(TestType.SCHEDULE, new CountingJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").overwrite(true).build();
    }
    
    @Test
    void assertShardingItemRunsAfterVersionWithoutFencesHasAssignedIt() {
        CountingJob job = (CountingJob) getElasticJob();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> job.getCount() >= 1);
        String itemPath = "/" + getJobName() + "/sharding/0";
        long fencingToken = ItemFence.parse(getRegistryCenter().get(itemPath + "/fence")).getFencingToken();
        // The item was assigned to an instance which has left, and a version without fences, such as the one of a leader during a rolling upgrade, has assigned it to this
        // instance since: it has written the instance node again, without the fence marker below it, and left the fence as it was.
        String fenceLeftBehind = ItemFence.format(fencingToken, "127.0.0.1@-@departed");
        getRegistryCenter().persist(itemPath + "/fence", fenceLeftBehind);
        getRegistryCenter().remove(itemPath + "/instance");
        getRegistryCenter().persist(itemPath + "/instance", JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId());
        int executionsBefore = job.getCount();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> job.getCount() >= executionsBefore + 3);
        // The fence is left as it is: the item runs as assigned by the instance node, rather than being taken back, which would assign it again.
        assertThat(getRegistryCenter().get(itemPath + "/fence"), is(fenceLeftBehind));
    }
    
    private static final class CountingJob implements SimpleJob {
        
        private final AtomicInteger count = new AtomicInteger();
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            count.incrementAndGet();
        }
        
        int getCount() {
            return count.get();
        }
    }
}
