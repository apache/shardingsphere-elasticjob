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
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> !job.getTokens(2).isEmpty());
        long maxTokenBeforeResharding = Collections.max(job.getTokens(1));
        long minTokenAfterResharding = Collections.min(job.getTokens(2));
        assertTrue(minTokenAfterResharding > maxTokenBeforeResharding,
                String.format("The fencing token after resharding %d is not greater than %d before it", minTokenAfterResharding, maxTokenBeforeResharding));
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
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            tokensByShardingTotalCount.computeIfAbsent(shardingContext.getShardingTotalCount(), ignored -> new CopyOnWriteArrayList<>())
                    .add(shardingContext.getFencingToken());
        }
        
        List<Long> getTokens(final int shardingTotalCount) {
            return tokensByShardingTotalCount.getOrDefault(shardingTotalCount, Collections.emptyList());
        }
    }
}
