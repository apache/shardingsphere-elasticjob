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

package org.apache.shardingsphere.elasticjob.kernel.internal.config;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.fixture.YamlConstants;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RescheduleListenerManagerTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private JobScheduleController jobScheduleController;
    
    private final RescheduleListenerManager rescheduleListenerManager = new RescheduleListenerManager(null, "test_job");
    
    @BeforeEach
    void setUp() {
        ReflectionUtils.setSuperclassFieldValue(rescheduleListenerManager, "jobNodeStorage", jobNodeStorage);
    }
    
    @Test
    void assertStart() {
        rescheduleListenerManager.start();
        verify(jobNodeStorage).addDataListener(ArgumentMatchers.<RescheduleListenerManager.CronSettingAndJobEventChangedJobListener>any());
    }
    
    @Test
    void assertCronSettingChangedJobListenerWhenIsNotCronPath() {
        rescheduleListenerManager.new CronSettingAndJobEventChangedJobListener().onChange(new DataChangedEvent(DataChangedEvent.Type.ADDED, "/test_job/config/other", YamlConstants.getJobYaml()));
        verify(jobScheduleController, times(0)).rescheduleJob(any());
    }
    
    @Test
    void assertCronSettingChangedJobListenerWhenIsCronPathButNotUpdate() {
        rescheduleListenerManager.new CronSettingAndJobEventChangedJobListener().onChange(new DataChangedEvent(DataChangedEvent.Type.ADDED, "/test_job/config", YamlConstants.getJobYaml()));
        verify(jobScheduleController, times(0)).rescheduleJob(any());
    }
    
    @Test
    void assertCronSettingChangedJobListenerWhenIsCronPathAndUpdateButCannotFindJob() {
        rescheduleListenerManager.new CronSettingAndJobEventChangedJobListener().onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, "/test_job/config", YamlConstants.getJobYaml()));
        verify(jobScheduleController, times(0)).rescheduleJob(any());
    }
    
    @Test
    void assertCronSettingChangedJobListenerWhenIsCronPathAndUpdateAndFindJob() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        rescheduleListenerManager.new CronSettingAndJobEventChangedJobListener().onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, "/test_job/config", YamlConstants.getJobYaml()));
        JobConfiguration actual = captureRescheduledJobConfiguration();
        assertThat(actual.getCron(), is("0/1 * * * * ?"));
        assertNull(actual.getTimeZone());
        assertThat(actual.getFixedRateMillis(), is(0L));
        assertTrue(actual.isSchedule());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertCronSettingChangedJobListenerWhenJobHasFixedRate() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 3).fixedRateMillis(500L).build()));
        rescheduleListenerManager.new CronSettingAndJobEventChangedJobListener().onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, "/test_job/config", yaml));
        JobConfiguration actual = captureRescheduledJobConfiguration();
        assertNull(actual.getCron());
        assertThat(actual.getFixedRateMillis(), is(500L));
        assertTrue(actual.isSchedule());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertCronSettingChangedJobListenerWhenJobIsOneOff() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 3).build()));
        rescheduleListenerManager.new CronSettingAndJobEventChangedJobListener().onChange(new DataChangedEvent(DataChangedEvent.Type.UPDATED, "/test_job/config", yaml));
        JobConfiguration actual = captureRescheduledJobConfiguration();
        assertNull(actual.getCron());
        assertThat(actual.getFixedRateMillis(), is(0L));
        assertFalse(actual.isSchedule());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertReplayCronSettingOfRegistryCenterWhenItWasChangedWhileListenerWasRemoved() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(regCenter.get("/test_job/config")).thenReturn(YamlConstants.getJobYaml());
        rescheduleListenerManager.replayChanges();
        JobConfiguration actual = captureRescheduledJobConfiguration();
        assertThat(actual.getCron(), is("0/1 * * * * ?"));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertNotReplayCronSettingWhenRegistryCenterHasNoConfiguration() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        rescheduleListenerManager.replayChanges();
        verify(jobScheduleController, never()).rescheduleJob(ArgumentMatchers.any());
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertNotReplayCronSettingWhenRegistryCenterOfJobIsReleased() {
        JobRegistry.getInstance().shutdown("test_job");
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        try {
            assertDoesNotThrow(rescheduleListenerManager::replayChanges);
            verify(jobScheduleController, never()).rescheduleJob(ArgumentMatchers.any());
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    void assertCronSettingChangedJobListenerWhenJobIsShutdownWhileConfigurationIsParsed() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        DataChangedEvent event = mock(DataChangedEvent.class);
        when(event.getKey()).thenReturn("/test_job/config");
        when(event.getType()).thenReturn(DataChangedEvent.Type.UPDATED);
        // The job is shut down when the value is read, which is the first thing which the listener does after it has checked the job.
        when(event.getValue()).thenAnswer(invocation -> {
            JobRegistry.getInstance().shutdown("test_job");
            return YamlConstants.getJobYaml();
        });
        assertDoesNotThrow(() -> rescheduleListenerManager.new CronSettingAndJobEventChangedJobListener().onChange(event));
        verify(jobScheduleController, times(0)).rescheduleJob(any());
    }
    
    private JobConfiguration captureRescheduledJobConfiguration() {
        ArgumentCaptor<JobConfiguration> captor = ArgumentCaptor.forClass(JobConfiguration.class);
        verify(jobScheduleController).rescheduleJob(captor.capture());
        return captor.getValue();
    }
}
