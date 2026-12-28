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
 * With dynamic sharding, an instance which goes offline causes a reshard, and the item it held, or the item it had taken over by failover, is executed by
 * another instance within a bounded time, without waiting for the reconciliation of the job.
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
        joinOtherInstance();
        assignItem(0, localInstanceId);
        assignItem(ITEM, OTHER_INSTANCE_ID);
        final int marker = job.size();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> countItem(job.getExecutionsSince(marker), 0) >= 2);
        assertEquals(0L, countItem(job.getExecutionsSince(marker), ITEM), "The local instance executes an item which the other instance holds.");
        final int offlineMarker = job.size();
        getRegistryCenter().remove(getJobPath("instances/" + OTHER_INSTANCE_ID));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> countItem(job.getExecutionsSince(offlineMarker), ITEM) > 0L);
        assertEquals(localInstanceId, getRegistryCenter().get(getJobPath(instancePath())));
    }
    
    @Test
    void assertFailedOverItemExecutedByLocalInstanceWithinBoundedTimeAfterOtherInstanceGoesOffline() {
        final ExecutionRecordingJob job = (ExecutionRecordingJob) getElasticJob();
        final String localInstanceId = JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
        joinOtherInstance();
        assignItem(0, localInstanceId);
        assignItem(ITEM, OTHER_INSTANCE_ID);
        // The other instance has taken the item over by failover: its failover node is ephemeral to its session, and its failovering node is persistent.
        getRegistryCenter().persistEphemeral(getJobPath(failoverPath()), OTHER_INSTANCE_ID);
        getRegistryCenter().persist(getJobPath(failoveringPath()), OTHER_INSTANCE_ID);
        final int marker = job.size();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> countItem(job.getExecutionsSince(marker), 0) >= 2);
        assertEquals(0L, countItem(job.getExecutionsSince(marker), ITEM), "The local instance executes an item which the other instance has taken over.");
        // The session of the other instance expires, which removes its instance node and its failover node.
        final int offlineMarker = job.size();
        getRegistryCenter().remove(getJobPath(failoverPath()));
        getRegistryCenter().remove(getJobPath("instances/" + OTHER_INSTANCE_ID));
        // The item is taken over by failover, not only assigned by the resharding which the removal of the instance causes.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> job.getFailedOverItems().contains(ITEM));
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> countItem(job.getExecutionsSince(offlineMarker), ITEM) > 0L);
    }
    
    private void joinOtherInstance() {
        // The sharding creates the fences before it adds the instance nodes and removes the sharding flag in one transaction, and reads both back before it removes the processing node.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> getRegistryCenter().isExisted(getJobPath("sharding/" + ITEM + "/fence"))
                && !getRegistryCenter().isExisted(getJobPath("leader/sharding/necessary")) && !getRegistryCenter().isExisted(getJobPath("leader/sharding/processing")));
        getRegistryCenter().persist(getJobPath("servers/" + OTHER_SERVER_IP), "ENABLED");
        getRegistryCenter().persist(getJobPath("instances/" + OTHER_INSTANCE_ID), "jobInstanceId: " + OTHER_INSTANCE_ID + "\nserverIp: " + OTHER_SERVER_IP + "\n");
        // The reshard which the other instance causes assigns items to both instances, so wait until the other instance holds one of them.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> (OTHER_INSTANCE_ID.equals(getShardingInstance(0)) || OTHER_INSTANCE_ID.equals(getShardingInstance(ITEM)))
                && !getRegistryCenter().isExisted(getJobPath("leader/sharding/necessary")) && !getRegistryCenter().isExisted(getJobPath("leader/sharding/processing")));
    }
    
    private void assignItem(final int item, final String instanceId) {
        final long token = Long.parseLong(getRegistryCenter().getDirectly(getJobPath("leader/sharding/fencing-token"))) + 1L;
        getRegistryCenter().update(getJobPath("leader/sharding/fencing-token"), String.valueOf(token));
        getRegistryCenter().update(getJobPath("sharding/" + item + "/instance"), instanceId);
        getRegistryCenter().update(getJobPath("sharding/" + item + "/fence"), token + ":" + instanceId);
    }
    
    private String getShardingInstance(final int item) {
        return getRegistryCenter().get(getJobPath(instancePath(item)));
    }
    
    private String instancePath() {
        return instancePath(ITEM);
    }
    
    private String instancePath(final int item) {
        return "sharding/" + item + "/instance";
    }
    
    private String failoverPath() {
        return "sharding/" + ITEM + "/failover";
    }
    
    private String failoveringPath() {
        return "sharding/" + ITEM + "/failovering";
    }
    
    private long countItem(final List<Integer> executedItems, final int item) {
        return executedItems.stream().filter(each -> item == each).count();
    }
    
    private String getJobPath(final String node) {
        return "/" + getJobName() + "/" + node;
    }
    
    static final class ExecutionRecordingJob implements SimpleJob {
        
        private final List<Integer> executedItems = new CopyOnWriteArrayList<>();
        
        private final List<Integer> failedOverItems = new CopyOnWriteArrayList<>();
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            executedItems.add(shardingContext.getShardingItem());
            if (shardingContext.getTaskId().contains("@-@FAILOVER@-@")) {
                failedOverItems.add(shardingContext.getShardingItem());
            }
        }
        
        List<Integer> getFailedOverItems() {
            return failedOverItems;
        }
        
        int size() {
            return executedItems.size();
        }
        
        List<Integer> getExecutionsSince(final int marker) {
            return new ArrayList<>(executedItems.subList(marker, executedItems.size()));
        }
    }
}
