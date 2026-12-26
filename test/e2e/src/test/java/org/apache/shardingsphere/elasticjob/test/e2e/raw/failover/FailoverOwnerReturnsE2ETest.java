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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.failover;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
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

/**
 * Another instance has failed a sharding item of the local instance over, while the local instance was away, and has completed it. A job which is sharded statically is not
 * sharded again when the local instance comes back, so the local instance takes the item back.
 */
class FailoverOwnerReturnsE2ETest extends BaseE2ETest {
    
    private static final int FAILED_OVER_ITEM = 1;
    
    private static final String TAKER_INSTANCE_ID = "10.0.0.2@-@taker";
    
    FailoverOwnerReturnsE2ETest() {
        super(TestType.SCHEDULE, new ExecutionRecordingJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 2).cron("0/1 * * * * ?").failover(true).staticSharding(true).overwrite(true).build();
    }
    
    @Test
    void assertItemTakenBackOnceItsFailoverIsComplete() {
        // The sharding creates the fences before it adds the instance nodes and removes the sharding flag in one transaction, and reads both back before it removes the processing node.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> getRegistryCenter().isExisted(getJobPath(fencePath()))
                && getRegistryCenter().isExisted(getJobPath("leader/sharding/fencing-token")) && !getRegistryCenter().isExisted(getJobPath("leader/sharding/necessary"))
                && !getRegistryCenter().isExisted(getJobPath("leader/sharding/processing")));
        // What the failover of the item leaves behind once it is complete: the fence which the claim has written. Its failover nodes are gone.
        long claimedToken = Long.parseLong(getRegistryCenter().get(getJobPath("leader/sharding/fencing-token"))) + 1L;
        getRegistryCenter().update(getJobPath("leader/sharding/fencing-token"), String.valueOf(claimedToken));
        getRegistryCenter().persist(getJobPath(fencePath()), claimedToken + ":" + TAKER_INSTANCE_ID);
        ExecutionRecordingJob job = (ExecutionRecordingJob) getElasticJob();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> job.getFencingTokens(FAILED_OVER_ITEM).stream().anyMatch(each -> each > claimedToken));
        assertTrue(getRegistryCenter().get(getJobPath(fencePath())).endsWith(":" + JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId()),
                "The fence of the failed over item does not name the local instance after it has taken the item back.");
    }
    
    private String fencePath() {
        return "sharding/" + FAILED_OVER_ITEM + "/fence";
    }
    
    private String getJobPath(final String node) {
        return "/" + getJobName() + "/" + node;
    }
    
    static final class ExecutionRecordingJob implements SimpleJob {
        
        private final Map<Integer, List<Long>> fencingTokens = new ConcurrentHashMap<>();
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            fencingTokens.computeIfAbsent(shardingContext.getShardingItem(), key -> new CopyOnWriteArrayList<>()).add(shardingContext.getFencingToken());
        }
        
        List<Long> getFencingTokens(final int item) {
            return fencingTokens.getOrDefault(item, Collections.emptyList());
        }
    }
}
