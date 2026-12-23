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

import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.JobExecutionContext;
import org.quartz.Trigger;

import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SchedulerFacadeTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private JobScheduleController jobScheduleController;
    
    @Mock
    private LeaderService leaderService;
    
    @Mock
    private ShardingService shardingService;
    
    @Mock
    private InstanceService instanceService;
    
    private SchedulerFacade schedulerFacade;
    
    @BeforeEach
    void setUp() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        schedulerFacade = new SchedulerFacade(null, "test_job");
        ReflectionUtils.setFieldValue(schedulerFacade, "leaderService", leaderService);
        ReflectionUtils.setFieldValue(schedulerFacade, "shardingService", shardingService);
        ReflectionUtils.setFieldValue(schedulerFacade, "instanceService", instanceService);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertSetFinishedFlag() {
        schedulerFacade.setFinishedFlag("0/1 * * * * ?");
        verify(shardingService).setFinishedFlag("0/1 * * * * ?");
    }
    
    @Test
    void assertNotSetFinishedFlagOfReplacedScheduler() {
        SchedulerFacade replacedFacade = new SchedulerFacade(null, "test_job", () -> false);
        ReflectionUtils.setFieldValue(replacedFacade, "shardingService", shardingService);
        replacedFacade.setFinishedFlag("0/1 * * * * ?");
        verify(shardingService, never()).setFinishedFlag("0/1 * * * * ?");
    }
    
    @Test
    void assertShutdownInstanceIfNotLeaderAndReconcileServiceIsNotRunning() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        schedulerFacade.shutdownInstance();
        verify(leaderService, times(0)).removeLeader();
        verify(instanceService).removeInstance();
        verify(jobScheduleController).shutdown();
    }
    
    @Test
    void assertShutdownInstanceOfReplacedSchedulerKeepsNewScheduler() {
        JobScheduleController replacedController = mock(JobScheduleController.class);
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        schedulerFacade.shutdownInstance(replacedController);
        verify(leaderService, never()).isLeader();
        verify(leaderService, never()).removeLeader();
        verify(replacedController, never()).shutdown();
        verify(jobScheduleController, never()).shutdown();
    }
    
    @Test
    void assertShutdownInstanceIfLeaderAndReconcileServiceIsRunning() {
        when(leaderService.isLeader()).thenReturn(true);
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        schedulerFacade.shutdownInstance();
        verify(leaderService).removeLeader();
        verify(jobScheduleController).shutdown();
    }
    
    @Test
    void assertVetoJobExecutionOfReplacedScheduler() {
        JobTriggerListener actual = schedulerFacade.newJobTriggerListener(() -> false);
        assertTrue(actual.vetoJobExecution(mock(Trigger.class), mock(JobExecutionContext.class)));
    }
    
    @Test
    void assertNotVetoJobExecutionOfCurrentScheduler() {
        JobTriggerListener actual = schedulerFacade.newJobTriggerListener(() -> true);
        assertFalse(actual.vetoJobExecution(mock(Trigger.class), mock(JobExecutionContext.class)));
    }
    
    @Test
    void assertShutdownInstanceWhenRegistryCenterFails() {
        when(leaderService.isLeader()).thenThrow(new RegException(new IllegalStateException("Registry center is unavailable.")));
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        // The leader and the instance are ephemeral, so the job is released even though they cannot be removed.
        assertDoesNotThrow(() -> schedulerFacade.shutdownInstance());
        verify(jobScheduleController).shutdown();
        assertThat(JobRegistry.getInstance().getJobScheduleController("test_job"), nullValue());
        assertTrue(JobRegistry.getInstance().isShutdown("test_job"));
        verify(regCenter).evictCacheData("/test_job");
        // The instance is removed although it cannot be told whether the job instance is the leader.
        verify(instanceService).removeInstance();
    }
    
    @Test
    void assertShutdownInstanceRemovesInstanceWhenLeaderCannotBeRemoved() {
        when(leaderService.isLeader()).thenReturn(true);
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(leaderService).removeLeader();
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        assertDoesNotThrow(() -> schedulerFacade.shutdownInstance());
        // The instance which is left behind stays registered while the JVM is alive, and the others assign sharding items to it, so it is removed although the leader is not.
        verify(instanceService).removeInstance();
        verify(jobScheduleController).shutdown();
        assertTrue(JobRegistry.getInstance().isShutdown("test_job"));
    }
    
    @Test
    void assertShutdownInstanceReleasesJobWhenInstanceCannotBeRemoved() {
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(instanceService).removeInstance();
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        // An exception which is not a RegException must not keep the job registered either.
        assertDoesNotThrow(() -> schedulerFacade.shutdownInstance());
        verify(jobScheduleController).shutdown();
        assertThat(JobRegistry.getInstance().getJobScheduleController("test_job"), nullValue());
        assertTrue(JobRegistry.getInstance().isShutdown("test_job"));
    }
}
