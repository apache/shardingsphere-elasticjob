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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * With dynamic sharding, an instance which goes offline while it holds a sharding item causes a reshard, and the item is then executed by another instance
 * within a bounded time, without waiting for the reconciliation of the job.
 */
class DynamicShardingInstanceOfflineE2ETest extends BaseE2ETest {
    
    private static final int ITEM = 1;
    
    private static final String OTHER_SERVER_IP = "10.0.0.2";
    
    private static final String OTHER_INSTANCE_ID = OTHER_SERVER_IP + "@-@other";
    
    DynamicShardingInstanceOfflineE2ETest() {
        super(TestType.SCHEDULE, new ExecutionRecordingJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 2).cron("0/1 * * * * ?").failover(true).overwrite(true).build();
    }
    
    @Test
    void assertItemExecutedByLocalInstanceWithinBoundedTimeAfterOtherInstanceGoesOffline() {
        final ExecutionRecordingJob job = (ExecutionRecordingJob) getElasticJob();
        final String localInstanceId = JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> getRegistryCenter().isExisted(getJobPath("sharding/" + ITEM + "/fence")));
        // The other instance comes online, and the reshard which it causes assigns items to both instances.
        getRegistryCenter().persist(getJobPath("servers/" + OTHER_SERVER_IP), "ENABLED");
        getRegistryCenter().persist(getJobPath("instances/" + OTHER_INSTANCE_ID), "jobInstanceId: " + OTHER_INSTANCE_ID + "\nserverIp: " + OTHER_SERVER_IP + "\n");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> OTHER_INSTANCE_ID.equals(getShardingInstance(0)) || OTHER_INSTANCE_ID.equals(getShardingInstance(ITEM)));
        // The item is held by the other instance, and the local instance keeps the other item.
        assignItem(ITEM, OTHER_INSTANCE_ID);
        assignItem(0, localInstanceId);
        final int marker = job.size();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> countItem(job.getExecutionsSince(marker), 0) >= 2);
        assertEquals(0L, countItem(job.getExecutionsSince(marker), ITEM), "The local instance executes an item which the other instance holds.");
        // The other instance goes offline, which causes a reshard, and the local instance executes the item within the bounded time.
        final int offlineMarker = job.size();
        getRegistryCenter().remove(getJobPath("instances/" + OTHER_INSTANCE_ID));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> countItem(job.getExecutionsSince(offlineMarker), ITEM) > 0L);
        assertEquals(localInstanceId, getShardingInstance(ITEM));
    }
    
    private void assignItem(final int item, final String instanceId) {
        long token = Long.parseLong(getRegistryCenter().get(getJobPath("leader/sharding/fencing-token"))) + 1L;
        getRegistryCenter().update(getJobPath("leader/sharding/fencing-token"), String.valueOf(token));
        getRegistryCenter().update(getJobPath("sharding/" + item + "/instance"), instanceId);
        getRegistryCenter().update(getJobPath("sharding/" + item + "/fence"), token + ":" + instanceId);
    }
    
    private String getShardingInstance(final int item) {
        return getRegistryCenter().get(getJobPath("sharding/" + item + "/instance"));
    }
    
    private long countItem(final List<Integer> executedItems, final int item) {
        return executedItems.stream().filter(each -> item == each).count();
    }
    
    private String getJobPath(final String node) {
        return "/" + getJobName() + "/" + node;
    }
    
    static final class ExecutionRecordingJob implements SimpleJob {
        
        private final List<Integer> executedItems = new CopyOnWriteArrayList<>();
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            executedItems.add(shardingContext.getShardingItem());
        }
        
        int size() {
            return executedItems.size();
        }
        
        List<Integer> getExecutionsSince(final int marker) {
            return new ArrayList<>(executedItems.subList(marker, executedItems.size()));
        }
    }
}
