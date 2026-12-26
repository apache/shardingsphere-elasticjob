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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.shutdown;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import com.google.common.util.concurrent.Uninterruptibles;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A graceful shutdown, such as the one when the JVM exits, completes although the execution which it waits for finds a sharding item to take over by failover.
 */
class GracefulShutdownWithFailoverE2ETest extends BaseE2ETest {
    
    private Thread shutdown;
    
    GracefulShutdownWithFailoverE2ETest() {
        super(TestType.ONE_OFF, new BlockingJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 2).failover(true).monitorExecution(true).overwrite(true).build();
    }
    
    @Test
    void assertGracefulShutdownCompletesWhenExecutionHasShardingItemToTakeOver() throws InterruptedException {
        BlockingJob job = (BlockingJob) getElasticJob();
        assertTrue(Uninterruptibles.awaitUninterruptibly(job.started, 10L, TimeUnit.SECONDS));
        // The sharding item which the other job instance, which has crashed, was executing.
        getRegistryCenter().persist("/" + getJobName() + "/leader/failover/items/1", "");
        shutdown = new Thread(() -> JobRegistry.getInstance().getJobScheduleController(getJobName()).shutdown(true));
        shutdown.setDaemon(true);
        shutdown.start();
        // The shutdown waits for the execution.
        shutdown.join(1000L);
        assertTrue(shutdown.isAlive());
        job.released.countDown();
        shutdown.join(10000L);
        assertFalse(shutdown.isAlive(), "The graceful shutdown does not complete.");
    }
    
    // A graceful shutdown which does not complete holds the lock which the shutdown of the job needs too, so the job is left as it is then, and the test fails
    // instead of hanging.
    @Override
    protected void shutDownJob() {
        if (null == shutdown || !shutdown.isAlive()) {
            super.shutDownJob();
        }
    }
    
    static final class BlockingJob implements SimpleJob {
        
        private final CountDownLatch started = new CountDownLatch(1);
        
        private final CountDownLatch released = new CountDownLatch(1);
        
        @Override
        public void execute(final ShardingContext shardingContext) {
            if (0 != shardingContext.getShardingItem()) {
                return;
            }
            started.countDown();
            Uninterruptibles.awaitUninterruptibly(released);
        }
    }
}
