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

package org.apache.shardingsphere.elasticjob.kernel.internal.schedule;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
class JobSchedulerRemoteShutdownTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private FooJob fooJob;
    
    @Test
    void assertJobRunningIsLeftToExecutionAfterSchedulerIsShutDownByOthers() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("remote_job", 1).build();
        lenient().when(regCenter.get("/remote_job/config")).thenReturn(YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
        // The server status is written by compare-and-set, which succeeds unless a test stubs a conflict.
        lenient().when(regCenter.compareAndSet(anyString(), any(), any())).thenReturn(true);
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, jobConfig);
        JobRegistry.getInstance().setJobRunning("remote_job", true);
        // The scheduler is shut down without JobScheduler#shutdown(), as the JVM shutdown hook does.
        jobScheduler.getJobScheduleController().shutdown();
        // The running state is reset by the execution in progress when it ends, so the shutdown of the scheduler leaves it as it is.
        assertTrue(JobRegistry.getInstance().isJobRunning("remote_job"));
        JobRegistry.getInstance().setJobRunning("remote_job", false);
        JobRegistry.getInstance().shutdown("remote_job");
    }
    
    @Test
    void assertExecutorIsShuttingDownAfterSchedulerIsShutDownByOthers() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("remote_shutdown_job", 1).build();
        lenient().when(regCenter.get("/remote_shutdown_job/config")).thenReturn(YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
        // The server status is written by compare-and-set, which succeeds unless a test stubs a conflict.
        lenient().when(regCenter.compareAndSet(anyString(), any(), any())).thenReturn(true);
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, jobConfig);
        ElasticJobExecutor jobExecutor = (ElasticJobExecutor) ReflectionUtils.getFieldValue(jobScheduler, "jobExecutor");
        // A sharding item which is still executing when the scheduler is shut down by others must not reset the running state of a job of the same name
        // which is registered later, so the executor is marked as shutting down, as on shutdown().
        jobScheduler.getJobScheduleController().shutdown();
        assertNotNull(ReflectionUtils.getFieldValue(jobExecutor, "shuttingDownThread"));
        JobRegistry.getInstance().shutdown("remote_shutdown_job");
    }
}
