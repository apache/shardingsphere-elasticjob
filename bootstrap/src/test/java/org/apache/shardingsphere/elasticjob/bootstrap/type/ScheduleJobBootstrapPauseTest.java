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

package org.apache.shardingsphere.elasticjob.bootstrap.type;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.listener.RegistryCenterConnectionStateListener;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScheduleJobBootstrapPauseTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    @Test
    void assertPausedJobStaysPausedAfterRegistryCenterReconnected() {
        EMBED_TESTING_SERVER.start();
        ZookeeperRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), "pause-reconnection"));
        regCenter.init();
        String jobName = "testPauseAcrossReconnection";
        ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
        }, JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").build());
        try {
            bootstrap.schedule();
            bootstrap.pause();
            RegistryCenterConnectionStateListener listener = new RegistryCenterConnectionStateListener(regCenter, jobName);
            listener.onStateChanged(regCenter, State.UNAVAILABLE);
            listener.onStateChanged(regCenter, State.RECONNECTED);
            awaitRestored(jobName);
            assertTrue(JobRegistry.getInstance().getJobScheduleController(jobName).isPaused());
            listener.onStateChanged(regCenter, State.UNAVAILABLE);
            bootstrap.resume();
            assertTrue(JobRegistry.getInstance().getJobScheduleController(jobName).isPaused());
            listener.onStateChanged(regCenter, State.RECONNECTED);
            awaitRestored(jobName);
            assertFalse(JobRegistry.getInstance().getJobScheduleController(jobName).isPaused());
        } finally {
            bootstrap.shutdown();
            regCenter.close();
        }
    }
    
    // The job is restored, and resumed, on a thread of its own.
    private void awaitRestored(final String jobName) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS)
                .until(() -> Thread.getAllStackTraces().keySet().stream().noneMatch(each -> ("elasticjob-reconnection-" + jobName).equals(each.getName())));
    }
}
