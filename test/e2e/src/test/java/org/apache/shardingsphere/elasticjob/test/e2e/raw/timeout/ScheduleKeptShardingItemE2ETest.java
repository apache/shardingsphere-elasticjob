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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.timeout;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScheduleKeptShardingItemE2ETest extends BaseE2ETest {
    
    ScheduleKeptShardingItemE2ETest() {
        super(TestType.SCHEDULE, new IgnoreInterruptionOnceJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        // The cron expression does not fire while the test runs, the test triggers the job itself, so that the executions do not depend on how fast the machine is.
        // Only the first execution is meant to time out, so the timeout leaves room for a slow registry center.
        return JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").overwrite(true).executionTimeoutMillis(3000L).build();
    }
    
    @Test
    void assertTimedOutShardingItemIsNotRunAgainWhileItsThreadRuns() {
        IgnoreInterruptionOnceJob job = (IgnoreInterruptionOnceJob) getElasticJob();
        // The listeners mark the job as needing sharding once the registry center has notified them of the job instance. A trigger which runs before that finds no sharding
        // item to run, and the schedule does not fire while the test runs, so the test waits for the mark before it triggers the job.
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> getRegistryCenter().isExisted(getShardingNecessaryNode()));
        triggerJob();
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> 1 == job.getExecutionCount());
        // The execution times out and interrupts its thread, which ignores the interruption and goes on executing the sharding item.
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(job::isInterrupted);
        // The trigger runs when the execution which timed out has returned, as the scheduler has a single thread. It is missed, as the thread of the sharding item still executes it.
        triggerJob();
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> getRegistryCenter().isExisted(getMisfireNode()));
        Awaitility.await().during(3L, TimeUnit.SECONDS).atMost(10L, TimeUnit.SECONDS).until(() -> 1 == job.getExecutionCount());
        assertTrue(getRegistryCenter().isExisted(getRunningNode()), "the sharding item is still executing, so its running node is kept");
        job.release();
        // The running node is released once the thread has returned. The next trigger runs the regular round, and the missed one is replayed right after it, once.
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> !getRegistryCenter().isExisted(getRunningNode()));
        triggerJob();
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> 3 == job.getExecutionCount());
        Awaitility.await().during(3L, TimeUnit.SECONDS).atMost(10L, TimeUnit.SECONDS).until(() -> 3 == job.getExecutionCount());
        assertFalse(getRegistryCenter().isExisted(getMisfireNode()), "the missed trigger has been replayed");
    }
    
    private void triggerJob() {
        JobRegistry.getInstance().getJobScheduleController(getJobName()).triggerJob();
    }
    
    private String getShardingNecessaryNode() {
        return "/" + getJobName() + "/leader/sharding/necessary";
    }
    
    private String getRunningNode() {
        return "/" + getJobName() + "/sharding/0/running";
    }
    
    private String getMisfireNode() {
        return "/" + getJobName() + "/sharding/0/misfire";
    }
}
