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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.lastfire;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShutdownAfterLastFireFailoverE2ETest extends BaseE2ETest {
    
    private static final String OTHER_SERVER_IP = "10.0.0.2";
    
    private static final String OTHER_INSTANCE_ID = OTHER_SERVER_IP + "@-@crashed";
    
    ShutdownAfterLastFireFailoverE2ETest() {
        super(TestType.SCHEDULE, new BlockingFirstExecutionJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 2).cron(OneShotCron.createFiringAfterSeconds(20)).failover(true).shutdownAfterLastFire(true).overwrite(true).build();
    }
    
    @Test
    void assertExecuteFailoverTakenOverInLastFireBeforeShutdown() throws InterruptedException {
        registerOtherInstance();
        BlockingFirstExecutionJob job = (BlockingFirstExecutionJob) getElasticJob();
        assertTrue(job.awaitFirstExecutionStarted());
        int otherItem = 1 - job.getExecutedItems().get(0);
        crashOtherInstanceWhileRunning(otherItem);
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> getRegistryCenter().isExisted(getJobPath("leader/failover/items/" + otherItem)));
        // The failover execution is queued once the running one completes. Pausing, as on a lost registry center connection, keeps it queued.
        ((ScheduleJobBootstrap) getJobBootstrap()).pause();
        job.releaseFirstExecution();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> getRegistryCenter().isExisted(getJobPath("sharding/" + otherItem + "/failover")));
        Awaitility.await().during(2L, TimeUnit.SECONDS).atMost(5L, TimeUnit.SECONDS).until(() -> !JobRegistry.getInstance().isShutdown(getJobName()));
        ((ScheduleJobBootstrap) getJobBootstrap()).resume();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(getJobName()));
        assertThat(job.getExecutedItems(), containsInAnyOrder(0, 1));
        assertFalse(getRegistryCenter().isExisted(getJobPath("sharding/" + otherItem + "/failover")));
    }
    
    private void registerOtherInstance() {
        getRegistryCenter().persist(getJobPath("servers/" + OTHER_SERVER_IP), "ENABLED");
        getRegistryCenter().persist(getJobPath("instances/" + OTHER_INSTANCE_ID), "jobInstanceId: " + OTHER_INSTANCE_ID + "\nserverIp: " + OTHER_SERVER_IP + "\n");
    }
    
    private void crashOtherInstanceWhileRunning(final int item) {
        getRegistryCenter().persist(getJobPath("sharding/" + item + "/running"), OTHER_INSTANCE_ID);
        getRegistryCenter().remove(getJobPath("instances/" + OTHER_INSTANCE_ID));
    }
    
    private String getJobPath(final String node) {
        return "/" + getJobName() + "/" + node;
    }
}
