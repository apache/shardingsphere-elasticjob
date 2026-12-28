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
import org.apache.shardingsphere.elasticjob.lifecycle.internal.operate.JobOperateAPIImpl;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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
    
    private static final String FENCING_TOKEN_NODE = "leader/sharding/fencing-token";
    
    FailoverAfterReshardE2ETest() {
        super(TestType.SCHEDULE, new ExecutionRecordingJob());
    }
    
    // The cron expression does not fire while the test runs. The test triggers the job itself and waits for each run to end, so that no run overlaps a step of the test.
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 2).cron("0 0 0 1 1 ? 2099").failover(true).overwrite(true).build();
    }
    
    @Test
    void assertFailoverRunsOnceAfterReshardAndReregistration() {
        final ExecutionRecordingJob job = (ExecutionRecordingJob) getElasticJob();
        final String localInstanceId = JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
        // The registry center notifies the listeners in order, so this trigger is handled after the notifications of the start of the job, which would otherwise
        // take over the failover which is set up below.
        assertEquals(Arrays.asList("0 READY", "1 READY"), triggerAndAwaitExecutions(job));
        claimItemForTaker();
        // The session of the taker expires, which removes its failover node. The taker has no instance node in the registry center, so the local instance
        // receives no event for it, and the failovering node of the item stays behind.
        getRegistryCenter().remove(getJobPath(failoverPath()));
        // A reshard assigns every item to the only available instance, which is the local one.
        getRegistryCenter().persist(getJobPath(NECESSARY_NODE), "");
        assertEquals(Arrays.asList("0 READY", "1 READY"), triggerAndAwaitExecutions(job));
        assertEquals(localInstanceId, getRegistryCenter().get(getJobPath(instancePath())));
        assertTrue(getRegistryCenter().isExisted(getJobPath(failoveringPath())), "The reshard has cancelled the failover of the item.");
        int marker = job.size();
        // The local instance registers again as the only instance, which is how it comes back after its registry center connection is re-established.
        InstanceService instanceService = new InstanceService(getRegistryCenter(), getJobName());
        instanceService.removeInstance();
        instanceService.persistOnline();
        assertEquals(Collections.singletonList("1 FAILOVER"), awaitExecutions(job, marker, 1));
        assertEquals(Arrays.asList("0 READY", "1 READY"), triggerAndAwaitExecutions(job));
        assertEquals(localInstanceId, getRegistryCenter().get(getJobPath(instancePath())));
        assertTrue(getRegistryCenter().get(getJobPath(fencePath())).endsWith(":" + localInstanceId), "The fence does not name the owner of the item.");
    }
    
    // The item of an instance which has crashed is flagged, and no job instance has claimed it yet. The reshard assigns it to the local instance and keeps the flag,
    // so that the failover of the item runs after the execution which the reshard has given it to.
    @Test
    void assertReshardKeepsFailoverFlagOfCrashedItem() {
        final ExecutionRecordingJob job = (ExecutionRecordingJob) getElasticJob();
        assertEquals(Arrays.asList("0 READY", "1 READY"), triggerAndAwaitExecutions(job));
        getRegistryCenter().update(getJobPath(instancePath()), OWNER_INSTANCE_ID);
        getRegistryCenter().persist(getJobPath("leader/failover/items/" + ITEM), "");
        getRegistryCenter().persist(getJobPath(NECESSARY_NODE), "");
        int marker = job.size();
        new JobOperateAPIImpl(getRegistryCenter()).trigger(getJobName());
        assertEquals(Arrays.asList("0 READY", "1 FAILOVER", "1 READY"), awaitExecutions(job, marker, 3));
    }
    
    private List<String> triggerAndAwaitExecutions(final ExecutionRecordingJob job) {
        int marker = job.size();
        new JobOperateAPIImpl(getRegistryCenter()).trigger(getJobName());
        return awaitExecutions(job, marker, 2);
    }
    
    // The job is running until the completion of the run is registered, so the next step of the test does not overlap the run.
    private List<String> awaitExecutions(final ExecutionRecordingJob job, final int marker, final int count) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> job.size() >= marker + count && !JobRegistry.getInstance().isJobRunning(getJobName()));
        return job.getExecutionsSince(marker).stream().sorted().collect(Collectors.toList());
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
        
        private final List<String> executions = new CopyOnWriteArrayList<>();
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            executions.add(shardingContext.getShardingItem() + " " + TaskContext.from(shardingContext.getTaskId()).getType());
        }
        
        int size() {
            return executions.size();
        }
        
        List<String> getExecutionsSince(final int marker) {
            return new ArrayList<>(executions.subList(marker, executions.size()));
        }
    }
}
