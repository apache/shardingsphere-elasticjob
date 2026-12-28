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
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A job instance keeps two sharding items which have timed out. When the one which is flagged returns, the instance cannot claim it, as the job is still running
 * on it, so it offers the flag to the other job instances by writing it again.
 */
class FailoverOfferedItemE2ETest extends BaseE2ETest {
    
    private static final String FAILOVER_FLAG_NODE = "leader/failover/items/0";
    
    FailoverOfferedItemE2ETest() {
        super(TestType.SCHEDULE, new BlockingJob());
    }
    
    // The cron expression does not fire while the test runs, so only the test triggers the job.
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 2).cron("0 0 0 1 1 ? 2099").failover(true).monitorExecution(true).executionTimeoutMillis(2000L).overwrite(true).build();
    }
    
    @Test
    void assertFlagOfReturnedItemIsOfferedWhileAnotherItemKeepsJobRunning() {
        final BlockingJob job = (BlockingJob) getElasticJob();
        try {
            new JobOperateAPIImpl(getRegistryCenter()).trigger(getJobName());
            job.awaitInterrupted();
            // The run which the executions belong to ends without them, once they have timed out.
            Uninterruptibles.sleepUninterruptibly(3L, TimeUnit.SECONDS);
            getRegistryCenter().persist(getJobPath(FAILOVER_FLAG_NODE), "");
            job.release(0);
            Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> !getRegistryCenter().getDirectly(getJobPath(FAILOVER_FLAG_NODE)).isEmpty());
            assertTrue(JobRegistry.getInstance().isJobRunning(getJobName()));
        } finally {
            job.release(0);
            job.release(1);
        }
        // The job instance claims the item itself, once the other item has returned too.
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> job.getExecutions().contains("0 FAILOVER"));
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> !JobRegistry.getInstance().isJobRunning(getJobName()));
    }
    
    private String getJobPath(final String node) {
        return "/" + getJobName() + "/" + node;
    }
    
    static final class BlockingJob implements SimpleJob {
        
        private final List<String> executions = new CopyOnWriteArrayList<>();
        
        private final Set<Integer> interrupted = ConcurrentHashMap.newKeySet();
        
        private final Map<Integer, CountDownLatch> released = new ConcurrentHashMap<>();
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            ExecutionType executionType = TaskContext.from(shardingContext.getTaskId()).getType();
            executions.add(shardingContext.getShardingItem() + " " + executionType);
            if (ExecutionType.READY == executionType) {
                awaitReleaseIgnoringInterrupts(shardingContext.getShardingItem());
            }
        }
        
        private void awaitReleaseIgnoringInterrupts(final int item) {
            CountDownLatch latch = released.computeIfAbsent(item, key -> new CountDownLatch(1));
            while (true) {
                try {
                    latch.await();
                    return;
                } catch (final InterruptedException ignored) {
                    // The timeout of the execution interrupts it.
                    interrupted.add(item);
                }
            }
        }
        
        void awaitInterrupted() {
            Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> 2 == interrupted.size());
        }
        
        void release(final int item) {
            released.computeIfAbsent(item, key -> new CountDownLatch(1)).countDown();
        }
        
        List<String> getExecutions() {
            return executions;
        }
    }
}
