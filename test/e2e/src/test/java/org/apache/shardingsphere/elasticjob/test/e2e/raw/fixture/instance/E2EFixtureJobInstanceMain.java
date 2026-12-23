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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.instance;

import com.google.common.io.ByteStreams;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureJobRecords;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureRecordingJob;

import java.io.IOException;

/**
 * Main class of a job instance which runs in its own JVM.
 *
 * <p>
 * The job registry of a JVM only holds one job instance of a job, so job instances which differ from each other, for example in their labels, have to run in their own JVMs.
 * The job instance takes the job configuration which is saved in the registry center, so the job has to be configured by another job instance beforehand.
 * It is stopped gracefully when its standard input is closed, which also happens when the JVM which started it is gone.
 * </p>
 *
 * <p>
 * Arguments: the connect string and the namespace of the registry center, the job name, the name of the job instance, and whether the job blocks when it is executed.
 * </p>
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class E2EFixtureJobInstanceMain {
    
    private static final int SESSION_TIMEOUT_MILLISECONDS = 10000;
    
    // CHECKSTYLE:OFF
    public static void main(final String[] args) {
        // CHECKSTYLE:ON
        ZookeeperConfiguration zkConfig = new ZookeeperConfiguration(args[0], args[1]);
        zkConfig.setSessionTimeoutMilliseconds(SESSION_TIMEOUT_MILLISECONDS);
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(zkConfig);
        regCenter.init();
        String jobName = args[2];
        String instanceName = args[3];
        ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(regCenter, new E2EFixtureRecordingJob(regCenter, instanceName, Boolean.parseBoolean(args[4])),
                JobConfiguration.newBuilder(jobName, 1).cron("0/1 * * * * ?").overwrite(false).build());
        jobBootstrap.schedule();
        E2EFixtureJobRecords.recordJobInstanceId(regCenter, jobName, instanceName, JobRegistry.getInstance().getJobInstance(jobName).getJobInstanceId());
        awaitEndOfStandardInput();
        jobBootstrap.shutdown();
        regCenter.close();
        System.exit(0);
    }
    
    private static void awaitEndOfStandardInput() {
        try {
            ByteStreams.exhaust(System.in);
        } catch (final IOException ex) {
            // Some platforms report the closed end of a pipe as an exception, and it means the same: nobody is going to stop this job instance any more.
            log.info("Standard input is broken, the job instance is going to stop.", ex);
        }
    }
}
