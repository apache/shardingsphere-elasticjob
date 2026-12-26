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
import org.apache.shardingsphere.elasticjob.kernel.internal.context.TaskContext;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An item is failed over from its owner to a taker, and the session of the taker expires. A reshard then assigns the item to the local instance, which is the
 * only available instance. The reshard does not cancel the failover, which the taker may not have run: when the local instance registers again, it runs the
 * item as a failover once, and goes on to execute it as its owner.
 */
class FailoverAfterReshardE2ETest extends BaseE2ETest {
    
    private static final int ITEM = 1;
    
    private static final String OWNER_INSTANCE_ID = "10.0.0.3@-@owner";
    
    private static final String TAKER_INSTANCE_ID = "10.0.0.2@-@taker";
    
    private static final String NECESSARY_NODE = "leader/sharding/necessary";
    
    private static final String PROCESSING_NODE = "leader/sharding/processing";
    
    private static final String FENCING_TOKEN_NODE = "leader/sharding/fencing-token";
    
    FailoverAfterReshardE2ETest() {
        super(TestType.SCHEDULE, new ExecutionRecordingJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 2).cron("0/1 * * * * ?").failover(true).overwrite(true).build();
    }
    
    @Test
    void assertFailoverRunsOnceAfterReshardAndReregistration() {
        final ExecutionRecordingJob job = (ExecutionRecordingJob) getElasticJob();
        final String localInstanceId = JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
        // The sharding creates the fences before it adds the instance nodes and removes the sharding flag in one transaction, and reads both back before it removes the processing node.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> getRegistryCenter().isExisted(getJobPath(fencePath())) && !getRegistryCenter().isExisted(getJobPath(NECESSARY_NODE))
                && !getRegistryCenter().isExisted(getJobPath(PROCESSING_NODE)));
        claimItemForTaker();
        // The session of the taker expires, which removes its failover node. The taker has no instance node in the registry center, so the local instance
        // receives no event for it, and the failovering node of the item stays behind.
        getRegistryCenter().remove(getJobPath(failoverPath()));
        // A reshard assigns every item to the only available instance, which is the local one.
        getRegistryCenter().persist(getJobPath(NECESSARY_NODE), "");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !getRegistryCenter().isExisted(getJobPath(NECESSARY_NODE)) && !getRegistryCenter().isExisted(getJobPath(PROCESSING_NODE))
                && localInstanceId.equals(getRegistryCenter().get(getJobPath(instancePath()))));
        assertTrue(getRegistryCenter().isExisted(getJobPath(failoveringPath())), "The reshard has cancelled the failover of the item.");
        int marker = job.size();
        // The local instance registers again as the only instance, which is how it comes back after its registry center connection is re-established.
        InstanceService instanceService = new InstanceService(getRegistryCenter(), getJobName());
        instanceService.removeInstance();
        instanceService.persistOnline();
        Awaitility.await().atMost(15L, TimeUnit.SECONDS).until(() -> countExecutionsOfItemAfterFailover(job.getExecutionsSince(marker)) >= 2);
        assertEquals(1L, job.getExecutionsSince(marker).stream().filter(each -> ExecutionType.FAILOVER == each.getType()).count());
        assertEquals(localInstanceId, getRegistryCenter().get(getJobPath(instancePath())));
        assertTrue(getRegistryCenter().get(getJobPath(fencePath())).endsWith(":" + localInstanceId), "The fence does not name the owner of the item.");
    }
    
    // The owner of the item has crashed, and the taker has claimed the item as the failover of a job does: the fence, the failover node which is ephemeral to
    // the session of the taker, and the failovering node.
    private void claimItemForTaker() {
        getRegistryCenter().update(getJobPath(instancePath()), OWNER_INSTANCE_ID);
        long claimedToken = Long.parseLong(getRegistryCenter().get(getJobPath(FENCING_TOKEN_NODE))) + 1L;
        getRegistryCenter().update(getJobPath(FENCING_TOKEN_NODE), String.valueOf(claimedToken));
        getRegistryCenter().update(getJobPath(fencePath()), claimedToken + ":" + TAKER_INSTANCE_ID);
        getRegistryCenter().persistEphemeral(getJobPath(failoverPath()), TAKER_INSTANCE_ID);
        getRegistryCenter().persist(getJobPath(failoveringPath()), TAKER_INSTANCE_ID);
    }
    
    private long countExecutionsOfItemAfterFailover(final List<Execution> executions) {
        List<ExecutionType> types = executions.stream().filter(each -> ITEM == each.getItem()).map(Execution::getType).collect(Collectors.toList());
        int failover = types.indexOf(ExecutionType.FAILOVER);
        return failover < 0 ? 0L : types.size() - failover - 1L;
    }
    
    private String instancePath() {
        return "sharding/" + ITEM + "/instance";
    }
    
    private String fencePath() {
        return "sharding/" + ITEM + "/fence";
    }
    
    private String failoverPath() {
        return "sharding/" + ITEM + "/failover";
    }
    
    private String failoveringPath() {
        return "sharding/" + ITEM + "/failovering";
    }
    
    private String getJobPath(final String node) {
        return "/" + getJobName() + "/" + node;
    }
    
    static final class ExecutionRecordingJob implements SimpleJob {
        
        private final List<Execution> executions = new CopyOnWriteArrayList<>();
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            executions.add(new Execution(shardingContext.getShardingItem(), TaskContext.from(shardingContext.getTaskId()).getType()));
        }
        
        int size() {
            return executions.size();
        }
        
        List<Execution> getExecutionsSince(final int marker) {
            return new ArrayList<>(executions.subList(marker, executions.size()));
        }
    }
    
    static final class Execution {
        
        private final int item;
        
        private final ExecutionType type;
        
        Execution(final int item, final ExecutionType type) {
            this.item = item;
            this.type = type;
        }
        
        int getItem() {
            return item;
        }
        
        ExecutionType getType() {
            return type;
        }
    }
}
