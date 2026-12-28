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
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FencingTokenE2ETest extends BaseE2ETest {
    
    FencingTokenE2ETest() {
        super(TestType.SCHEDULE, new FencingTokenRecordingJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").overwrite(true).build();
    }
    
    @Test
    void assertFencingTokenIncreasesWhenShardingItemsAreAssignedAgain() {
        FencingTokenRecordingJob job = (FencingTokenRecordingJob) getElasticJob();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> job.getTokens(1).size() >= 2);
        changeShardingTotalCount(2);
        // Only a new assignment gives the job a second sharding item. Until it is made, an execution may carry the new sharding total count already, with the sharding item
        // and the token of the old assignment.
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> !job.getTokensOfSecondItem().isEmpty());
        long maxTokenBeforeResharding = Collections.max(job.getTokens(1));
        long minTokenAfterResharding = Collections.min(job.getTokensOfSecondItem());
        assertTrue(minTokenAfterResharding > maxTokenBeforeResharding,
                String.format("The fencing token after resharding %d is not greater than %d before it", minTokenAfterResharding, maxTokenBeforeResharding));
    }
    
    @Test
    void assertExecutionDoesNotCarryTokenWhichIsNotAssignedYet() {
        FencingTokenRecordingJob job = (FencingTokenRecordingJob) getElasticJob();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> job.getTokens(1).size() >= 2);
        // An assignment of the sharding items increases the token of the job before it writes the fences of the sharding items, so for a moment the token of the job is
        // ahead of every fence. An execution which starts then must carry the token of the assignment which its sharding item is under, and not the one which is to come.
        long tokenNotAssignedYet = new ShardingService(getRegistryCenter(), getJobName()).increaseFencingToken();
        int executionsBefore = job.getTokens(1).size();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> job.getTokens(1).size() >= executionsBefore + 3);
        assertFalse(job.getTokens(1).contains(tokenNotAssignedYet), String.format("An execution carries the token %d, which no sharding item has been assigned with.", tokenNotAssignedYet));
    }
    
    private void changeShardingTotalCount(final int shardingTotalCount) {
        String configPath = "/" + getJobName() + "/config";
        JobConfigurationPOJO jobConfig = YamlEngine.unmarshal(getRegistryCenter().get(configPath), JobConfigurationPOJO.class);
        jobConfig.setShardingTotalCount(shardingTotalCount);
        getRegistryCenter().update(configPath, YamlEngine.marshal(jobConfig));
        // A read of a watched path may come from a cache which the watch updates later, so the update is waited for to be read back.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS)
                .until(() -> shardingTotalCount == YamlEngine.unmarshal(getRegistryCenter().get(configPath), JobConfigurationPOJO.class).getShardingTotalCount());
    }
    
    static final class FencingTokenRecordingJob implements SimpleJob {
        
        private final Map<Integer, List<Long>> tokensByShardingTotalCount = new ConcurrentHashMap<>();
        
        private final List<Long> tokensOfSecondItem = new CopyOnWriteArrayList<>();
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            tokensByShardingTotalCount.computeIfAbsent(shardingContext.getShardingTotalCount(), ignored -> new CopyOnWriteArrayList<>())
                    .add(shardingContext.getFencingToken());
            if (1 == shardingContext.getShardingItem()) {
                tokensOfSecondItem.add(shardingContext.getFencingToken());
            }
        }
        
        List<Long> getTokensOfSecondItem() {
            return tokensOfSecondItem;
        }
        
        List<Long> getTokens(final int shardingTotalCount) {
            return tokensByShardingTotalCount.getOrDefault(shardingTotalCount, Collections.emptyList());
        }
    }
}
