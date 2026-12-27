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

import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class JobRegistryTest {
    
    @Test
    void assertRegisterJob() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        JobRegistry.getInstance().registerJob("test_job_scheduler_for_add", jobScheduleController);
        assertThat(JobRegistry.getInstance().getJobScheduleController("test_job_scheduler_for_add"), is(jobScheduleController));
    }
    
    @Test
    void assertGetJobInstance() {
        JobRegistry.getInstance().addJobInstance("exist_job_instance", new JobInstance("127.0.0.1@-@0"));
        assertThat(JobRegistry.getInstance().getJobInstance("exist_job_instance"), is(new JobInstance("127.0.0.1@-@0")));
    }
    
    @Test
    void assertGetRegCenter() {
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class);
        JobRegistry.getInstance().registerRegistryCenter("test_job_scheduler_for_add", regCenter);
        assertThat(JobRegistry.getInstance().getRegCenter("test_job_scheduler_for_add"), is(regCenter));
    }
    
    @Test
    void assertIsJobRunningIfNull() {
        assertFalse(JobRegistry.getInstance().isJobRunning("null_job_instance"));
    }
    
    @Test
    void assertIsJobRunningIfNotNull() {
        JobRegistry.getInstance().setJobRunning("exist_job_instance", true);
        assertTrue(JobRegistry.getInstance().isJobRunning("exist_job_instance"));
    }
    
    @Test
    void assertGetCurrentShardingTotalCountIfNull() {
        assertThat(JobRegistry.getInstance().getCurrentShardingTotalCount("exist_job_instance"), is(0));
    }
    
    @Test
    void assertGetCurrentShardingTotalCountIfNotNull() {
        JobRegistry.getInstance().setCurrentShardingTotalCount("exist_job_instance", 10);
        assertThat(JobRegistry.getInstance().getCurrentShardingTotalCount("exist_job_instance"), is(10));
        ReflectionUtils.setFieldValue(JobRegistry.getInstance(), "instance", null);
    }
    
    @Test
    void assertGetCurrentLabelIfNull() {
        assertThat(JobRegistry.getInstance().getCurrentLabel("job_without_current_label"), is(""));
    }
    
    @Test
    void assertGetCurrentLabelIfNotNull() {
        JobRegistry.getInstance().setCurrentLabel("job_with_current_label", "gray");
        assertThat(JobRegistry.getInstance().getCurrentLabel("job_with_current_label"), is("gray"));
        JobRegistry.getInstance().shutdown("job_with_current_label");
    }
    
    @Test
    void assertSetCurrentLabelWithNull() {
        JobRegistry.getInstance().setCurrentLabel("job_with_null_current_label", "gray");
        JobRegistry.getInstance().setCurrentLabel("job_with_null_current_label", null);
        assertThat(JobRegistry.getInstance().getCurrentLabel("job_with_null_current_label"), is(""));
        JobRegistry.getInstance().shutdown("job_with_null_current_label");
    }
    
    @Test
    void assertShutdownWithCurrentLabel() {
        JobRegistry.getInstance().setCurrentLabel("job_for_shutdown_current_label", "gray");
        JobRegistry.getInstance().shutdown("job_for_shutdown_current_label");
        assertThat(JobRegistry.getInstance().getCurrentLabel("job_for_shutdown_current_label"), is(""));
    }
    
    @Test
    void assertFindAvailableRegistryCenterConnectionVersionIfNull() {
        assertThat(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job_for_reg_center_connection_null"), is(OptionalLong.of(0L)));
    }
    
    @Test
    void assertMarkRegistryCenterUnavailable() {
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job_for_reg_center_unavailable");
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job_for_reg_center_unavailable").isPresent());
        JobRegistry.getInstance().shutdown("test_job_for_reg_center_unavailable");
    }
    
    @Test
    void assertBeginRegistryCenterRestoration() {
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job_for_reg_center_reconnected");
        JobRegistry.getInstance().beginRegistryCenterRestoration("test_job_for_reg_center_reconnected").run();
        assertThat(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job_for_reg_center_reconnected"), is(OptionalLong.of(2L)));
        JobRegistry.getInstance().shutdown("test_job_for_reg_center_reconnected");
    }
    
    @Test
    void assertShutdownWithRegistryCenterConnectionVersion() {
        JobRegistry.getInstance().markRegistryCenterUnavailable("test_job_for_shutdown_reg_center_connection");
        JobRegistry.getInstance().shutdown("test_job_for_shutdown_reg_center_connection");
        assertThat(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion("test_job_for_shutdown_reg_center_connection"), is(OptionalLong.of(0L)));
    }
    
    @Test
    void assertShutdown() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class);
        JobRegistry.getInstance().registerRegistryCenter("test_job_for_shutdown", regCenter);
        JobRegistry.getInstance().registerJob("test_job_for_shutdown", jobScheduleController);
        JobRegistry.getInstance().shutdown("test_job_for_shutdown");
        verify(jobScheduleController).shutdown();
        verify(regCenter).evictCacheData("/test_job_for_shutdown");
    }
    
    @Test
    void assertIsShutdownForJobSchedulerNull() {
        assertTrue(JobRegistry.getInstance().isShutdown("test_job_for_job_scheduler_null"));
    }
    
    @Test
    void assertIsShutdownForJobInstanceNull() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class);
        JobRegistry.getInstance().registerRegistryCenter("test_job_for_job_instance_null", regCenter);
        JobRegistry.getInstance().registerJob("test_job_for_job_instance_null", jobScheduleController);
        assertTrue(JobRegistry.getInstance().isShutdown("test_job_for_job_instance_null"));
    }
    
    @Test
    void assertIsNotShutdown() {
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class);
        JobRegistry.getInstance().registerRegistryCenter("test_job_for_job_not_shutdown", regCenter);
        JobRegistry.getInstance().registerJob("test_job_for_job_not_shutdown", jobScheduleController);
        JobRegistry.getInstance().addJobInstance("test_job_for_job_not_shutdown", new JobInstance("127.0.0.1@-@0"));
        assertFalse(JobRegistry.getInstance().isShutdown("test_job_for_job_not_shutdown"));
    }
    
    @Test
    void assertRunsAwaitReconnectionUntilEveryRestorationIsEnded() {
        String jobName = "test_job_for_restorations";
        JobRegistry.getInstance().markRegistryCenterUnavailable(jobName);
        List<Runnable> restorations = Arrays.asList(JobRegistry.getInstance().beginRegistryCenterRestoration(jobName), JobRegistry.getInstance().beginRegistryCenterRestoration(jobName));
        restorations.get(0).run();
        // Ending a restoration again does not end another one.
        restorations.get(0).run();
        assertTrue(JobRegistry.getInstance().isAwaitingRegistryCenterReconnection(jobName, 0L));
        assertTrue(JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent());
        restorations.get(1).run();
        assertFalse(JobRegistry.getInstance().isAwaitingRegistryCenterReconnection(jobName, 0L));
        JobRegistry.getInstance().shutdown(jobName);
    }
    
    @Test
    void assertRunUnlessRegisteredAgain() {
        String jobName = "test_job_for_registered_again";
        JobScheduleController jobScheduleController = mock(JobScheduleController.class);
        AtomicInteger runs = new AtomicInteger();
        JobRegistry.getInstance().runUnlessRegisteredAgain(jobName, jobScheduleController, runs::incrementAndGet);
        JobRegistry.getInstance().registerJob(jobName, jobScheduleController);
        JobRegistry.getInstance().runUnlessRegisteredAgain(jobName, jobScheduleController, runs::incrementAndGet);
        assertThat(runs.get(), is(2));
        JobRegistry.getInstance().registerJob(jobName, mock(JobScheduleController.class));
        JobRegistry.getInstance().runUnlessRegisteredAgain(jobName, jobScheduleController, runs::incrementAndGet);
        assertThat(runs.get(), is(2));
        JobRegistry.getInstance().shutdown(jobName);
    }
    
    @Test
    void assertExecutionOfLostSessionIsNotReportedAsInterrupted() {
        String jobName = "test_job_for_lost_session";
        JobRegistry.getInstance().markRegistryCenterSessionLost(jobName);
        assertTrue(JobRegistry.getInstance().isAwaitingRegistryCenterReconnection(jobName, 1L));
        assertFalse(JobRegistry.getInstance().isAwaitingRegistryCenterReconnection(jobName, 0L));
        assertFalse(JobRegistry.getInstance().findAvailableRegistryCenterSessionVersion(jobName).isPresent());
        JobRegistry.getInstance().beginRegistryCenterRestoration(jobName).run();
        assertThat(JobRegistry.getInstance().findAvailableRegistryCenterSessionVersion(jobName), is(OptionalLong.of(1L)));
        JobRegistry.getInstance().shutdown(jobName);
    }
}
