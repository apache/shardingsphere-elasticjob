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
 * The taker of a failover loses its session, which removes its ephemeral failover node and its instance node. The failover is then taken over by the local
 * instance by the crashed-instance listener, without waiting for the reconciliation of the job.
 */
class FailoverTakerSessionExpiredE2ETest extends BaseE2ETest {
    
    private static final int FAILED_OVER_ITEM = 1;
    
    private static final String OWNER_INSTANCE_ID = "10.0.0.3@-@owner";
    
    private static final String TAKER_INSTANCE_ID = "10.0.0.2@-@taker";
    
    FailoverTakerSessionExpiredE2ETest() {
        super(TestType.SCHEDULE, new FailoverRecordingJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        // Static sharding keeps the items on their instances when an instance leaves, so the failover is the only way for the local instance to take the item over.
        return JobConfiguration.newBuilder(jobName, 2).cron("0/1 * * * * ?").failover(true).staticSharding(true).overwrite(true).build();
    }
    
    @Test
    void assertItemTakenOverWithoutReconciliationWhenTakerSessionExpires() {
        final String localInstanceId = JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
        // The sharding creates the fences before it adds the instance nodes and removes the sharding flag in one transaction, and reads both back before it removes the processing node.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> getRegistryCenter().isExisted(getJobPath(fencePath(FAILED_OVER_ITEM)))
                && getRegistryCenter().isExisted(getJobPath("leader/sharding/fencing-token")) && !getRegistryCenter().isExisted(getJobPath("leader/sharding/necessary"))
                && !getRegistryCenter().isExisted(getJobPath("leader/sharding/processing")));
        // The job is told of the removal of a node only if its registry cache has read the node before, so the test watches the job as the job does.
        List<String> changedPaths = new CopyOnWriteArrayList<>();
        getRegistryCenter().watch("/" + getJobName(), event -> changedPaths.add(event.getKey()), Runnable::run);
        // The owner of the item has crashed, and the taker has claimed the failover of the item as the failover of a job does: the fence, the failover node
        // which is ephemeral to the session of the taker, and the failovering node.
        getRegistryCenter().update(getJobPath("sharding/" + FAILED_OVER_ITEM + "/instance"), OWNER_INSTANCE_ID);
        getRegistryCenter().persistEphemeral(getJobPath("instances/" + TAKER_INSTANCE_ID), "jobInstanceId: " + TAKER_INSTANCE_ID + "\nserverIp: 10.0.0.2\n");
        long claimedToken = Long.parseLong(getRegistryCenter().get(getJobPath("leader/sharding/fencing-token"))) + 1L;
        getRegistryCenter().update(getJobPath("leader/sharding/fencing-token"), String.valueOf(claimedToken));
        getRegistryCenter().persist(getJobPath(fencePath(FAILED_OVER_ITEM)), claimedToken + ":" + TAKER_INSTANCE_ID);
        getRegistryCenter().persistEphemeral(getJobPath("sharding/" + FAILED_OVER_ITEM + "/failover"), TAKER_INSTANCE_ID);
        getRegistryCenter().persist(getJobPath("sharding/" + FAILED_OVER_ITEM + "/failovering"), TAKER_INSTANCE_ID);
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> changedPaths.contains(getJobPath("instances/" + TAKER_INSTANCE_ID)));
        // The session of the taker expires: its ephemeral failover node and its instance node are removed, and its failovering node is kept, as it is not ephemeral.
        getRegistryCenter().remove(getJobPath("sharding/" + FAILED_OVER_ITEM + "/failover"));
        getRegistryCenter().remove(getJobPath("instances/" + TAKER_INSTANCE_ID));
        FailoverRecordingJob job = (FailoverRecordingJob) getElasticJob();
        // The local instance claims the item with a fencing token larger than the claimed one, and executes it as a failover. The reconciliation of the job runs
        // every 10 minutes by default, so an execution within 10 seconds is not the reconciliation.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> job.getFencingTokens(FAILED_OVER_ITEM).contains(claimedToken + 1L));
        assertTrue(getRegistryCenter().get(getJobPath(fencePath(FAILED_OVER_ITEM))).endsWith(":" + localInstanceId),
                "The fence of the failed over item does not name the local instance after the session of its taker expired.");
    }
    
    private String fencePath(final int item) {
        return "sharding/" + item + "/fence";
    }
    
    private String getJobPath(final String node) {
        return "/" + getJobName() + "/" + node;
    }
    
    static final class FailoverRecordingJob implements SimpleJob {
        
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
