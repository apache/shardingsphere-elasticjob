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

import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.context.TaskContext;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.lifecycle.internal.operate.JobOperateAPIImpl;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A failover skips a flagged item which is running. The item is failed over once its running node is released, also if the one which releases it does not check
 * the failover at the end of a run.
 */
class FailoverSkippedItemE2ETest extends BaseE2ETest {
    
    private static final String OTHER_INSTANCE_ID = "10.0.0.3@-@other";
    
    private static final String RUNNING_NODE = "sharding/0/running";
    
    private static final String FAILOVER_FLAG_NODE = "leader/failover/items/0";
    
    FailoverSkippedItemE2ETest() {
        super(TestType.SCHEDULE, new BlockingJob());
    }
    
    // The cron expression does not fire while the test runs, so only the test triggers the job.
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").failover(true).monitorExecution(true).executionTimeoutMillis(2000L).overwrite(true).build();
    }
    
    // The execution which times out keeps running, and keeps its running node. It returns after its run is over, so nothing checks the failover but the return.
    @Test
    void assertSkippedItemIsFailedOverOnceExecutionWhichTimedOutReturns() {
        final BlockingJob job = (BlockingJob) getElasticJob();
        job.blockNextExecution();
        try {
            new JobOperateAPIImpl(getRegistryCenter()).trigger(getJobName());
            job.awaitInterrupted();
            // The run which the execution belongs to ends without it, once it has timed out.
            Uninterruptibles.sleepUninterruptibly(3L, TimeUnit.SECONDS);
            // The item of an instance which has crashed is flagged while this instance executes it.
            getRegistryCenter().persist(getJobPath(FAILOVER_FLAG_NODE), "");
        } finally {
            job.release();
        }
        awaitExecutions(job, Arrays.asList("0 READY", "0 FAILOVER"));
    }
    
    // An instance which shuts down gracefully goes offline first, and releases the running node of an item once the item has returned. It claims nothing then.
    @Test
    void assertSkippedItemIsFailedOverOnceInstanceWhichShutsDownReleasesIt() {
        final BlockingJob job = (BlockingJob) getElasticJob();
        new JobOperateAPIImpl(getRegistryCenter()).trigger(getJobName());
        awaitExecutions(job, Collections.singletonList("0 READY"));
        getRegistryCenter().persist(getJobPath(RUNNING_NODE), OTHER_INSTANCE_ID);
        getRegistryCenter().persist(getJobPath(FAILOVER_FLAG_NODE), "");
        // The listeners are only told about the removal of a node once they have seen the node.
        Uninterruptibles.sleepUninterruptibly(1L, TimeUnit.SECONDS);
        getRegistryCenter().remove(getJobPath(RUNNING_NODE));
        awaitExecutions(job, Arrays.asList("0 READY", "0 FAILOVER"));
    }
    
    private void awaitExecutions(final BlockingJob job, final List<String> expected) {
        Awaitility.await().atMost(20L, TimeUnit.SECONDS)
                .untilAsserted(() -> assertEquals(expected, job.getExecutions()));
        Awaitility.await().atMost(20L, TimeUnit.SECONDS)
                .until(() -> !JobRegistry.getInstance().isJobRunning(getJobName()) && !getRegistryCenter().isExisted(getJobPath(RUNNING_NODE)));
    }
    
    private String getJobPath(final String node) {
        return "/" + getJobName() + "/" + node;
    }
    
    static final class BlockingJob implements SimpleJob {
        
        private final List<String> executions = new CopyOnWriteArrayList<>();
        
        private final AtomicBoolean blockNext = new AtomicBoolean();
        
        private final CountDownLatch interrupted = new CountDownLatch(1);
        
        private final CountDownLatch released = new CountDownLatch(1);
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            executions.add(shardingContext.getShardingItem() + " " + TaskContext.from(shardingContext.getTaskId()).getType());
            if (blockNext.compareAndSet(true, false)) {
                awaitReleaseIgnoringInterrupts();
            }
        }
        
        private void awaitReleaseIgnoringInterrupts() {
            while (true) {
                try {
                    released.await();
                    return;
                } catch (final InterruptedException ignored) {
                    // The timeout of the execution interrupts it.
                    interrupted.countDown();
                }
            }
        }
        
        void blockNextExecution() {
            blockNext.set(true);
        }
        
        void awaitInterrupted() {
            Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> 0L == interrupted.getCount());
        }
        
        void release() {
            released.countDown();
        }
        
        List<String> getExecutions() {
            return executions;
        }
    }
}
