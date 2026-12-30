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

package org.apache.shardingsphere.elasticjob.kernel.internal.failover;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.fixture.YamlConstants;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FailoverListenerManagerTest {
    
    // The character is not written as an escape sequence, which the code style does not allow.
    private static final String NON_BREAKING_SPACE = String.valueOf((char) 0x00A0);
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private JobScheduleController jobScheduleController;
    
    @Mock
    private ConfigurationService configService;
    
    @Mock
    private ShardingService shardingService;
    
    @Mock
    private FailoverService failoverService;
    
    @Mock
    private InstanceService instanceService;
    
    @Mock
    private ExecutionService executionService;
    
    @Mock
    private InstanceNode instanceNode;
    
    private final FailoverListenerManager failoverListenerManager = new FailoverListenerManager(null, "test_job");
    
    @BeforeEach
    void setUp() {
        // Other tests leave "test_job" registered, and the tests of this class which expect the job to be absent would then fail.
        JobRegistry.getInstance().shutdown("test_job");
        ReflectionUtils.setSuperclassFieldValue(failoverListenerManager, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(failoverListenerManager, "configService", configService);
        ReflectionUtils.setFieldValue(failoverListenerManager, "shardingService", shardingService);
        ReflectionUtils.setFieldValue(failoverListenerManager, "failoverService", failoverService);
        ReflectionUtils.setFieldValue(failoverListenerManager, "instanceService", instanceService);
        ReflectionUtils.setFieldValue(failoverListenerManager, "executionService", executionService);
        ReflectionUtils.setFieldValue(failoverListenerManager, "instanceNode", instanceNode);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertStart() {
        failoverListenerManager.start();
        verify(jobNodeStorage, times(6)).addDataListener(ArgumentMatchers.any(DataChangedEventListener.class));
    }
    
    @Test
    void assertJobCrashedJobListenerWhenFailoverDisabled() {
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@0", ""));
        verify(failoverService, times(0)).failoverIfNecessary();
    }
    
    @Test
    void assertJobCrashedJobListenerWhenIsConfigurationRemoved() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenThrow(new JobConfigurationException("Job configuration not found"));
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, times(0)).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenIsNotNodeRemoved() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@0", ""));
        verify(failoverService, times(0)).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenIsNotInstancesPath() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/other/127.0.0.1@-@0", ""));
        verify(failoverService, times(0)).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenIsSameInstance() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@0")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@0", ""));
        verifyNoInteractions(shardingService);
        verify(failoverService, times(0)).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenJobInstanceIsOnlineAgain() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        // The event is handled after the job instance has been written again, so the job instance is not gone.
        when(instanceService.isJobInstanceOnline("127.0.0.1@-@1")).thenReturn(true);
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(instanceService, never()).getGracefulShutdownItems(anyString());
        verifyNoInteractions(shardingService, failoverService);
    }
    
    @Test
    void assertJobCrashedJobListenerWhenJobInstanceIsOnlineAgainAndJobHasLabel() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label("gray").build());
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        when(instanceService.isJobInstanceOnline("127.0.0.1@-@1")).thenReturn(true);
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        // The job instance is not gone, so a job with a label does not take over the sharding items which others have flagged on its account either.
        verifyNoInteractions(shardingService, failoverService);
    }
    
    @Test
    void assertJobCrashedJobListenerWhenJobIsShutdownWhileConfigurationIsLoaded() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenAnswer(invocation -> {
            JobRegistry.getInstance().shutdown("test_job");
            return JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build();
        });
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verifyNoInteractions(shardingService);
        verify(failoverService, times(0)).failoverIfNecessary();
    }
    
    @Test
    void assertJobCrashedJobListenerWhenIsOtherInstanceCrashed() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(shardingService.getCrashedShardingItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(0, 2));
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService).setCrashedFailoverFlag(0, "127.0.0.1@-@1");
        verify(failoverService).setCrashedFailoverFlag(2, "127.0.0.1@-@1");
        verify(failoverService, times(2)).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenOtherInstanceShutsDownGracefully() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(shardingService.getCrashedShardingItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(0, 2));
        // The instance which shuts down gracefully still executes sharding item 0, but sharding item 2 has not started.
        when(instanceService.getGracefulShutdownItems("127.0.0.1@-@1")).thenReturn(Collections.singletonList(0));
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, times(0)).setCrashedFailoverFlag(0, "127.0.0.1@-@1");
        verify(failoverService).setCrashedFailoverFlag(2, "127.0.0.1@-@1");
        verify(failoverService).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenOtherInstanceShutsDownGracefullyWithItemsTakenOver() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        // Sharding item 1 was taken over by the instance which shuts down gracefully, and it still executes it; item 2 is taken over by it but has not started.
        when(failoverService.getFailoveringItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(1, 2));
        when(instanceService.getGracefulShutdownItems("127.0.0.1@-@1")).thenReturn(Collections.singletonList(1));
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, times(0)).setCrashedFailoverFlagOfFailoveringItem(1, "127.0.0.1@-@1");
        verify(failoverService).setCrashedFailoverFlagOfFailoveringItem(2, "127.0.0.1@-@1");
        verify(failoverService).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerFailsOverRunningItemsOfInstanceWhichHasFailoveringItem() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 2).cron("0/1 * * * * ?").failover(true).build());
        when(failoverService.getFailoveringItems("127.0.0.1@-@1")).thenReturn(Collections.singletonList(0));
        when(shardingService.getCrashedShardingItems("127.0.0.1@-@1")).thenReturn(Collections.singletonList(1));
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService).setCrashedFailoverFlagOfFailoveringItem(0, "127.0.0.1@-@1");
        verify(failoverService).setCrashedFailoverFlag(1, "127.0.0.1@-@1");
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenOtherInstanceShutsDownGracefullyWithAllItemsTakenOverExecutingAndJobHasLabel() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label("gray").build());
        // The instance which shuts down gracefully still executes every sharding item which it has taken over, so none of them is taken over now.
        // A job instance without the label may have flagged the items of other job instances before this one looked at them.
        when(failoverService.getFailoveringItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(1, 2));
        when(instanceService.getGracefulShutdownItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(1, 2));
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, times(0)).setCrashedFailoverFlagOfFailoveringItem(anyInt(), anyString());
        verify(failoverService).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenOtherInstanceShutsDownGracefullyWithAllItemsTakenOverExecutingAndJobHasNoLabel() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(failoverService.getFailoveringItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(1, 2));
        when(instanceService.getGracefulShutdownItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(1, 2));
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, times(0)).setCrashedFailoverFlagOfFailoveringItem(anyInt(), anyString());
        verify(failoverService, times(0)).failoverIfNecessary();
        verify(failoverService).failoverIfNoneClaimed();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenIsOtherInstanceCrashedAndItsItemsAreFlaggedByOthersAlreadyAndJobHasLabel() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label("gray").build());
        when(shardingService.getCrashedShardingItems("127.0.0.1@-@1")).thenReturn(Collections.emptyList());
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenIsOtherInstanceCrashedAndItsItemsAreFlaggedByOthersAlreadyAndJobHasNoLabel() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(shardingService.getCrashedShardingItems("127.0.0.1@-@1")).thenReturn(Collections.emptyList());
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, times(0)).failoverIfNecessary();
        verify(failoverService).failoverIfNoneClaimed();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenIsOtherInstanceCrashedAndItsItemsAreFlaggedByOthersAlreadyAndJobLabelIsNonBreakingSpace() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label(NON_BREAKING_SPACE).build());
        when(shardingService.getCrashedShardingItems("127.0.0.1@-@1")).thenReturn(Collections.emptyList());
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, times(0)).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertJobCrashedJobListenerWhenIsOtherFailoverInstanceCrashed() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(failoverService.getFailoveringItems("127.0.0.1@-@1")).thenReturn(Collections.singletonList(1));
        when(instanceNode.isInstancePath("/test_job/instances/127.0.0.1@-@1")).thenReturn(true);
        when(instanceNode.getInstanceFullPath()).thenReturn("/test_job/instances");
        failoverListenerManager.new JobCrashedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService).setCrashedFailoverFlagOfFailoveringItem(1, "127.0.0.1@-@1");
        verify(failoverService).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertFailoverSettingsChangedJobListenerWhenIsNotFailoverPath() {
        failoverListenerManager.new FailoverSettingsChangedJobListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/other", YamlConstants.getJobYaml()));
        verify(failoverService, times(0)).removeFailoverInfo();
    }
    
    @Test
    void assertFailoverSettingsChangedJobListenerWhenIsFailoverPathButNotUpdate() {
        failoverListenerManager.new FailoverSettingsChangedJobListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/config", ""));
        verify(failoverService, times(0)).removeFailoverInfo();
    }
    
    @Test
    void assertFailoverSettingsChangedJobListenerWhenIsFailoverPathAndUpdateButEnableFailover() {
        failoverListenerManager.new FailoverSettingsChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", YamlConstants.getJobYaml()));
        verify(failoverService, times(0)).removeFailoverInfo();
    }
    
    @Test
    void assertFailoverSettingsChangedJobListenerWhenIsFailoverPathAndUpdateButDisableFailover() {
        failoverListenerManager.new FailoverSettingsChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", YamlConstants.getJobYamlWithFailover(false)));
        verify(failoverService).removeFailoverInfo();
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenRunningItemsArePresent() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(jobInstance));
        Map<Integer, JobInstance> allRunningItems = new LinkedHashMap<>(2, 1);
        allRunningItems.put(0, new JobInstance("127.0.0.1@-@2"));
        allRunningItems.put(1, new JobInstance("127.0.0.1@-@2"));
        when(executionService.getAllRunningItems()).thenReturn(allRunningItems);
        when(failoverService.getAllFailoveringItems()).thenReturn(Collections.singletonMap(1, new JobInstance("127.0.0.1@-@2")));
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService).setCrashedFailoverFlagDirectly(1);
        verify(failoverService).clearFailoveringItem(1);
        verify(failoverService).removeRunningNodeOwnedBy(1, "127.0.0.1@-@2");
        verify(failoverService).setCrashedFailoverFlag(0, "127.0.0.1@-@2");
        verify(failoverService).removeRunningNodeOwnedBy(0, "127.0.0.1@-@2");
        verify(failoverService).failoverIfNecessary();
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenItemsAreExecutingOnGracefulShutdown() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(jobInstance));
        // Item 0 is still executed by the instance which shuts down gracefully, so it is not taken over, while item 1 is.
        when(instanceService.getGracefulShutdownItems("127.0.0.1@-@2")).thenReturn(Collections.singletonList(0));
        Map<Integer, JobInstance> allRunningItems = new LinkedHashMap<>(2, 1);
        allRunningItems.put(0, new JobInstance("127.0.0.1@-@2"));
        allRunningItems.put(1, new JobInstance("127.0.0.1@-@2"));
        when(executionService.getAllRunningItems()).thenReturn(allRunningItems);
        when(failoverService.getAllFailoveringItems()).thenReturn(Collections.emptyMap());
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, never()).setCrashedFailoverFlag(0, "127.0.0.1@-@2");
        verify(failoverService, never()).removeRunningNodeOwnedBy(0, "127.0.0.1@-@2");
        verify(failoverService).setCrashedFailoverFlag(1, "127.0.0.1@-@2");
        verify(failoverService).removeRunningNodeOwnedBy(1, "127.0.0.1@-@2");
        verify(failoverService).failoverIfNecessary();
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenOwnerIsOnDisabledServer() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
        // The server of instance 127.0.0.1@-@2 is disabled, so the instance is not an available one, but its instance node still exists.
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(jobInstance));
        when(instanceService.isJobInstanceOnline("127.0.0.1@-@2")).thenReturn(true);
        Map<Integer, JobInstance> allRunningItems = new LinkedHashMap<>(2, 1);
        allRunningItems.put(0, new JobInstance("127.0.0.1@-@2"));
        when(executionService.getAllRunningItems()).thenReturn(allRunningItems);
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, never()).setCrashedFailoverFlag(anyInt(), anyString());
        verify(failoverService, never()).removeRunningNodeOwnedBy(anyInt(), anyString());
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenFailoveringItemOwnerIsOnDisabledServer() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        try {
            when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
            when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
            when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(jobInstance));
            // The server of instance 127.0.0.1@-@2 is disabled, so the instance is not an available one, but its instance node still exists.
            when(instanceService.isJobInstanceOnline("127.0.0.1@-@2")).thenReturn(true);
            JobInstance owner = new JobInstance("127.0.0.1@-@2");
            when(failoverService.getAllFailoveringItems()).thenReturn(Collections.singletonMap(1, owner));
            when(executionService.getAllRunningItems()).thenReturn(new LinkedHashMap<>(Collections.singletonMap(1, owner)));
            failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
            verify(failoverService, never()).setCrashedFailoverFlagDirectly(anyInt());
            verify(failoverService, never()).clearFailoveringItem(anyInt());
            verify(failoverService, never()).setCrashedFailoverFlag(anyInt(), anyString());
            verify(failoverService, never()).removeRunningNodeOwnedBy(anyInt(), anyString());
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenFailoveringItemIsExecutingOnGracefulShutdown() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        try {
            when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
            when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
            when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(jobInstance));
            // Instance 127.0.0.1@-@2 took over items 1 and 2, and shuts down gracefully while it still executes item 1, so item 1 is not taken over, while item 2 is.
            when(instanceService.getGracefulShutdownItems("127.0.0.1@-@2")).thenReturn(Collections.singletonList(1));
            Map<Integer, JobInstance> allFailoveringItems = new LinkedHashMap<>(2, 1);
            allFailoveringItems.put(1, new JobInstance("127.0.0.1@-@2"));
            allFailoveringItems.put(2, new JobInstance("127.0.0.1@-@2"));
            when(failoverService.getAllFailoveringItems()).thenReturn(allFailoveringItems);
            when(executionService.getAllRunningItems()).thenReturn(new LinkedHashMap<>(allFailoveringItems));
            failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
            verify(failoverService, never()).setCrashedFailoverFlagDirectly(1);
            verify(failoverService, never()).clearFailoveringItem(1);
            verify(failoverService, never()).removeRunningNodeOwnedBy(1, "127.0.0.1@-@2");
            verify(failoverService).setCrashedFailoverFlagDirectly(2);
            verify(failoverService).clearFailoveringItem(2);
            verify(failoverService).removeRunningNodeOwnedBy(2, "127.0.0.1@-@2");
            // The failover items taken over are not taken over a second time as running items, and the item which is still executed is not either.
            verify(failoverService, never()).setCrashedFailoverFlag(anyInt(), anyString());
            verify(failoverService).failoverIfNecessary();
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenOtherInstancesAreOnlineAndJobHasLabel() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label("gray").build());
        when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(jobInstance, new JobInstance("127.0.0.1@-@2")));
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService).failoverIfNecessary();
        verifyNoInteractions(executionService);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenOtherInstancesAreOnlineAndJobHasNoLabel() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label(" ").build());
        when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(jobInstance, new JobInstance("127.0.0.1@-@2")));
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
        verifyNoInteractions(failoverService, executionService);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenOtherInstancesAreOnlineAndJobLabelIsNonBreakingSpace() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label(NON_BREAKING_SPACE).build());
        when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(jobInstance, new JobInstance("127.0.0.1@-@2")));
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
        verifyNoInteractions(failoverService, executionService);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenOtherInstancesAreOnlineAndJobConfigurationIsRemoved() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label("gray").build())
                .thenThrow(new JobConfigurationException("Job configuration not found"));
        when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Arrays.asList(jobInstance, new JobInstance("127.0.0.1@-@2")));
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
        verifyNoInteractions(failoverService, executionService);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenIsTheOnlyInstanceAndNoItemIsRunningOrFailoveringAndJobHasLabel() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1", "gray", "127.0.0.1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label("gray").build());
        when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(jobInstance));
        when(executionService.getAllRunningItems()).thenReturn(Collections.emptyMap());
        when(failoverService.getAllFailoveringItems()).thenReturn(Collections.emptyMap());
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService).failoverIfNecessary();
        verify(failoverService).getAllFailoveringItems();
        verifyNoMoreInteractions(failoverService);
        verify(executionService).getAllRunningItems();
        verifyNoMoreInteractions(executionService);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenIsTheOnlyInstanceAndNoItemIsRunningOrFailoveringAndJobHasNoLabel() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(jobInstance));
        when(executionService.getAllRunningItems()).thenReturn(Collections.emptyMap());
        when(failoverService.getAllFailoveringItems()).thenReturn(Collections.emptyMap());
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, times(0)).failoverIfNecessary();
        verify(failoverService).getAllFailoveringItems();
        verifyNoMoreInteractions(failoverService);
        verify(executionService).getAllRunningItems();
        verifyNoMoreInteractions(executionService);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenIsTheOnlyInstanceAndNoItemIsRunningOrFailoveringAndJobConfigurationIsRemoved() {
        JobInstance jobInstance = new JobInstance("127.0.0.1@-@1", "gray", "127.0.0.1");
        JobRegistry.getInstance().registerJob("test_job", mock(JobScheduleController.class));
        JobRegistry.getInstance().addJobInstance("test_job", jobInstance);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label("gray").build())
                .thenThrow(new JobConfigurationException("Job configuration not found"));
        when(instanceNode.getLocalInstancePath()).thenReturn("instances/127.0.0.1@-@1");
        when(instanceService.getAvailableJobInstances()).thenReturn(Collections.singletonList(jobInstance));
        when(executionService.getAllRunningItems()).thenReturn(Collections.emptyMap());
        when(failoverService.getAllFailoveringItems()).thenReturn(Collections.emptyMap());
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/127.0.0.1@-@1", ""));
        verify(failoverService, times(0)).failoverIfNecessary();
        verify(failoverService).getAllFailoveringItems();
        verifyNoMoreInteractions(failoverService);
        verify(executionService).getAllRunningItems();
        verifyNoMoreInteractions(executionService);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLegacyCrashedRunningItemListenerWhenJobInstanceAbsent() {
        failoverListenerManager.new LegacyCrashedRunningItemListener().onChange(new DataChangedEvent(Type.ADDED, "", ""));
        verifyNoInteractions(instanceNode);
    }
    
    @Test
    void assertReplayChangesWhenJobIsShutdown() {
        JobRegistry.getInstance().shutdown("test_job");
        failoverListenerManager.replayChanges();
        verifyNoInteractions(configService, failoverService, instanceService, shardingService, executionService);
    }
    
    @Test
    void assertReplayChangesWhenFailoverIsDisabled() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        failoverListenerManager.replayChanges();
        verifyNoInteractions(failoverService, instanceService, shardingService, executionService);
    }
    
    @Test
    void assertReplayChangesWhenConfigurationIsRemoved() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenThrow(new JobConfigurationException("Job configuration not found"));
        failoverListenerManager.replayChanges();
        verifyNoInteractions(failoverService, instanceService, shardingService, executionService);
    }
    
    @Test
    void assertReplayChangesFailsOverOnlyInstanceWhichCrashedWhileListenerWasRemoved() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        // The local instance and a registered instance own sharding items too, but only the instance whose node is removed has crashed.
        when(instanceService.getRegisteredJobInstanceIds()).thenReturn(new HashSet<>(Arrays.asList("127.0.0.1@-@0", "127.0.0.1@-@2")));
        when(failoverService.getOwnerJobInstanceIds()).thenReturn(new LinkedHashSet<>(Arrays.asList("127.0.0.1@-@0", "127.0.0.1@-@1", "127.0.0.1@-@2")));
        when(shardingService.getCrashedShardingItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(0, 2));
        failoverListenerManager.replayChanges();
        verify(failoverService).setCrashedFailoverFlag(0, "127.0.0.1@-@1");
        verify(failoverService).setCrashedFailoverFlag(2, "127.0.0.1@-@1");
        verify(failoverService, times(2)).failoverIfNecessary();
        verify(failoverService, never()).getFailoveringItems("127.0.0.1@-@0");
        verify(failoverService, never()).getFailoveringItems("127.0.0.1@-@2");
        verify(shardingService, never()).getCrashedShardingItems("127.0.0.1@-@0");
        verify(shardingService, never()).getCrashedShardingItems("127.0.0.1@-@2");
    }
    
    @Test
    void assertReplayChangesKeepsInstanceWhichComesOnlineAfterRegisteredInstancesWereRead() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(instanceService.getRegisteredJobInstanceIds()).thenReturn(Collections.singleton("127.0.0.1@-@0"));
        when(failoverService.getOwnerJobInstanceIds()).thenReturn(new LinkedHashSet<>(Arrays.asList("127.0.0.1@-@0", "127.0.0.1@-@1", "127.0.0.1@-@2")));
        // The instance 1 registered its node after the registered instances were read, the instance 2 is gone.
        when(instanceService.isJobInstanceOnline("127.0.0.1@-@1")).thenReturn(true);
        when(shardingService.getCrashedShardingItems("127.0.0.1@-@2")).thenReturn(Collections.singletonList(1));
        failoverListenerManager.replayChanges();
        verify(failoverService).setCrashedFailoverFlag(1, "127.0.0.1@-@2");
        verify(failoverService, times(1)).setCrashedFailoverFlag(anyInt(), anyString());
        verify(failoverService, never()).getFailoveringItems("127.0.0.1@-@1");
        verify(shardingService, never()).getCrashedShardingItems("127.0.0.1@-@1");
        verify(instanceService, never()).getGracefulShutdownItems("127.0.0.1@-@1");
    }
    
    @Test
    void assertReplayChangesTakesOverRunningNodesOfGoneInstanceWhoseItemsAreAssignedAgain() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 4).cron("0/1 * * * * ?").failover(true).build());
        when(instanceService.getRegisteredJobInstanceIds()).thenReturn(Collections.singleton("127.0.0.1@-@0"));
        when(failoverService.getOwnerJobInstanceIds()).thenReturn(Collections.singleton("127.0.0.1@-@0"));
        Map<Integer, JobInstance> runningItems = new LinkedHashMap<>();
        // Item 0 has been assigned to the local instance since, item 1 is still assigned to the gone instance, item 2 is still executed by it on its graceful
        // shutdown, and the running node of item 3 has changed since it was listed. Only item 0 is left to take over here.
        for (int i = 0; i < 4; i++) {
            runningItems.put(i, new JobInstance("127.0.0.1@-@1"));
        }
        when(executionService.getAllRunningItems()).thenReturn(runningItems);
        when(instanceService.getGracefulShutdownItems("127.0.0.1@-@1")).thenReturn(Collections.singletonList(2));
        when(shardingService.isAssignedTo(0, "127.0.0.1@-@1")).thenReturn(false);
        when(shardingService.isAssignedTo(1, "127.0.0.1@-@1")).thenReturn(true);
        when(shardingService.isAssignedTo(3, "127.0.0.1@-@1")).thenReturn(false);
        when(executionService.isRunningOwnedBy(0, "127.0.0.1@-@1")).thenReturn(true);
        when(executionService.isRunningOwnedBy(3, "127.0.0.1@-@1")).thenReturn(false);
        failoverListenerManager.replayChanges();
        verify(failoverService).setCrashedFailoverFlag(0, "127.0.0.1@-@1");
        verify(failoverService, times(1)).setCrashedFailoverFlag(anyInt(), anyString());
        // Once after the takeover of the gone instance, and once for the items which were offered or released while the listeners were removed.
        verify(failoverService, times(2)).failoverIfNoneClaimed();
    }
    
    @Test
    void assertReplayChangesKeepsItemsWhichInstanceStillExecutesOnGracefulShutdown() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(instanceService.getRegisteredJobInstanceIds()).thenReturn(Collections.singleton("127.0.0.1@-@0"));
        when(failoverService.getOwnerJobInstanceIds()).thenReturn(new LinkedHashSet<>(Arrays.asList("127.0.0.1@-@0", "127.0.0.1@-@1")));
        when(shardingService.getCrashedShardingItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(0, 2));
        // The instance shut down gracefully while the listener was removed. It still executes sharding item 0, but sharding item 2 has not started.
        when(instanceService.getGracefulShutdownItems("127.0.0.1@-@1")).thenReturn(Collections.singletonList(0));
        failoverListenerManager.replayChanges();
        verify(failoverService, never()).setCrashedFailoverFlag(0, "127.0.0.1@-@1");
        verify(failoverService).setCrashedFailoverFlag(2, "127.0.0.1@-@1");
        verify(failoverService).failoverIfNecessary();
    }
    
    @Test
    void assertReplayChangesKeepsFailoveringItemsWhichInstanceStillExecutesOnGracefulShutdown() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(instanceService.getRegisteredJobInstanceIds()).thenReturn(Collections.singleton("127.0.0.1@-@0"));
        when(failoverService.getOwnerJobInstanceIds()).thenReturn(new LinkedHashSet<>(Arrays.asList("127.0.0.1@-@0", "127.0.0.1@-@1")));
        // Sharding item 1 was taken over by the instance which shut down gracefully, and it still executes it. Item 2 is taken over by it but has not started.
        when(failoverService.getFailoveringItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(1, 2));
        when(instanceService.getGracefulShutdownItems("127.0.0.1@-@1")).thenReturn(Collections.singletonList(1));
        failoverListenerManager.replayChanges();
        verify(failoverService, never()).setCrashedFailoverFlagOfFailoveringItem(1, "127.0.0.1@-@1");
        verify(failoverService).setCrashedFailoverFlagOfFailoveringItem(2, "127.0.0.1@-@1");
        verify(failoverService).failoverIfNecessary();
        verify(shardingService).getCrashedShardingItems("127.0.0.1@-@1");
    }
    
    @Test
    void assertReplayChangesTakesFlaggedItemsOverWhenAllItemsAreStillExecutedAndJobHasLabel() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label("gray").build());
        when(instanceService.getRegisteredJobInstanceIds()).thenReturn(Collections.singleton("127.0.0.1@-@0"));
        when(failoverService.getOwnerJobInstanceIds()).thenReturn(new LinkedHashSet<>(Arrays.asList("127.0.0.1@-@0", "127.0.0.1@-@1")));
        when(failoverService.getFailoveringItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(1, 2));
        when(instanceService.getGracefulShutdownItems("127.0.0.1@-@1")).thenReturn(Arrays.asList(1, 2));
        failoverListenerManager.replayChanges();
        // Every item is still executed, so none is taken over now, but a job instance without the label may have flagged the items of others before this one looked at them.
        verify(failoverService, never()).setCrashedFailoverFlagOfFailoveringItem(anyInt(), anyString());
        verify(failoverService).failoverIfNecessary();
    }
    
    @Test
    void assertGracefulShutdownJobListenerTakesOverItemsWhichDeletedInstanceStillRuns() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        when(executionService.isRunningOwnedBy(0, "127.0.0.1@-@1")).thenReturn(true);
        when(executionService.isRunningOwnedBy(1, "127.0.0.1@-@1")).thenReturn(false);
        when(executionService.isRunningOwnedBy(2, "127.0.0.1@-@1")).thenReturn(true);
        failoverListenerManager.new GracefulShutdownJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/graceful-shutdown/127.0.0.1@-@1", ""));
        verify(failoverService).setCrashedFailoverFlag(0, "127.0.0.1@-@1");
        verify(failoverService).setCrashedFailoverFlag(2, "127.0.0.1@-@1");
        verify(failoverService, times(2)).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGracefulShutdownJobListenerKeepsItemsReleasedByDeletedInstance() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        failoverListenerManager.new GracefulShutdownJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/graceful-shutdown/127.0.0.1@-@1", ""));
        verify(failoverService, never()).setCrashedFailoverFlag(anyInt(), anyString());
        verify(failoverService, never()).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGracefulShutdownJobListenerTakesOverItemsFlaggedByJobInstanceWhichCannotRunJob() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label("gray").build());
        // A job instance without the label has flagged the items and removed their running nodes already, so none is left here, and the flagged items wait for this job instance.
        failoverListenerManager.new GracefulShutdownJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/graceful-shutdown/127.0.0.1@-@1", ""));
        verify(failoverService, never()).setCrashedFailoverFlag(anyInt(), anyString());
        verify(failoverService).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGracefulShutdownJobListenerTakesOverItemsWhichDeletedInstanceStillRunsWhenJobHasLabel() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0", "gray", "127.0.0.1"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).label("gray").build());
        when(executionService.isRunningOwnedBy(0, "127.0.0.1@-@1")).thenReturn(true);
        when(executionService.isRunningOwnedBy(1, "127.0.0.1@-@1")).thenReturn(false);
        when(executionService.isRunningOwnedBy(2, "127.0.0.1@-@1")).thenReturn(true);
        failoverListenerManager.new GracefulShutdownJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/graceful-shutdown/127.0.0.1@-@1", ""));
        verify(failoverService).setCrashedFailoverFlag(0, "127.0.0.1@-@1");
        verify(failoverService).setCrashedFailoverFlag(2, "127.0.0.1@-@1");
        // Once for each item which is flagged, and once for the items which a job instance without the label has flagged.
        verify(failoverService, times(3)).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGracefulShutdownJobListenerWhenJobIsShutdownWhileEventIsRead() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        // The job is shut down after it has been found running, and then it has no job instance any more.
        DataChangedEvent event = mock(DataChangedEvent.class);
        when(event.getType()).thenReturn(Type.DELETED);
        when(event.getKey()).thenAnswer(invocation -> {
            JobRegistry.getInstance().shutdown("test_job");
            return "/test_job/graceful-shutdown/127.0.0.1@-@1";
        });
        failoverListenerManager.new GracefulShutdownJobListener().onChange(event);
        verifyNoInteractions(configService, failoverService, executionService);
    }
    
    @Test
    void assertGracefulShutdownJobListenerWhenJobInstanceIsOnlineAgain() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(instanceService.isJobInstanceOnline("127.0.0.1@-@1")).thenReturn(true);
        failoverListenerManager.new GracefulShutdownJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/graceful-shutdown/127.0.0.1@-@1", ""));
        verifyNoInteractions(configService, failoverService, executionService);
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGracefulShutdownJobListenerWhenFailoverDisabled() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").build());
        failoverListenerManager.new GracefulShutdownJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/graceful-shutdown/127.0.0.1@-@1", ""));
        verify(failoverService, never()).failoverIfNecessary();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGracefulShutdownJobListenerIgnoresDeletedNodeOfLocalInstance() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        try {
            lenient().when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
            lenient().when(executionService.isRunningOwnedBy(anyInt(), anyString())).thenReturn(true);
            // The node which an earlier scheduler of the same job in this JVM left is removed when the job is online again, but the local sharding items are not taken over.
            failoverListenerManager.new GracefulShutdownJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/graceful-shutdown/127.0.0.1@-@0", ""));
            verify(failoverService, never()).setCrashedFailoverFlag(anyInt(), anyString());
            verify(failoverService, never()).failoverIfNecessary();
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    void assertGracefulShutdownJobListenerWhenJobConfigurationIsRemoved() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        try {
            when(configService.load(true)).thenThrow(new JobConfigurationException("Job configuration not found"));
            lenient().when(executionService.isRunningOwnedBy(anyInt(), anyString())).thenReturn(true);
            failoverListenerManager.new GracefulShutdownJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/graceful-shutdown/127.0.0.1@-@1", ""));
            verify(failoverService, never()).setCrashedFailoverFlag(anyInt(), anyString());
            verify(failoverService, never()).failoverIfNecessary();
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    void assertGracefulShutdownJobListenerIgnoresOtherEvents() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        try {
            lenient().when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
            lenient().when(executionService.isRunningOwnedBy(anyInt(), anyString())).thenReturn(true);
            DataChangedEventListener listener = failoverListenerManager.new GracefulShutdownJobListener();
            // The node is written and updated by the instance which shuts down, and only its removal means that the instance is gone.
            listener.onChange(new DataChangedEvent(Type.ADDED, "/test_job/graceful-shutdown/127.0.0.1@-@1", "0,1"));
            listener.onChange(new DataChangedEvent(Type.UPDATED, "/test_job/graceful-shutdown/127.0.0.1@-@1", "0,1"));
            listener.onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/127.0.0.1@-@1", ""));
            listener.onChange(new DataChangedEvent(Type.DELETED, "/other_job/graceful-shutdown/127.0.0.1@-@1", ""));
            verify(failoverService, never()).setCrashedFailoverFlag(anyInt(), anyString());
            verify(failoverService, never()).failoverIfNecessary();
        } finally {
            JobRegistry.getInstance().shutdown("test_job");
        }
    }
    
    @Test
    void assertGracefulShutdownJobListenerWhenJobIsShutdown() {
        JobRegistry.getInstance().shutdown("test_job");
        lenient().when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        lenient().when(executionService.isRunningOwnedBy(anyInt(), anyString())).thenReturn(true);
        failoverListenerManager.new GracefulShutdownJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/graceful-shutdown/127.0.0.1@-@1", ""));
        verify(failoverService, never()).setCrashedFailoverFlag(anyInt(), anyString());
        verify(failoverService, never()).failoverIfNecessary();
    }
    
    @Test
    void assertReleasedRunningItemListenerChecksFailoverWhenOwnerIsNotOnline() {
        registerJobWithFailover();
        when(executionService.isRunningNodePath("/test_job/sharding/0/running")).thenReturn(true);
        failoverListenerManager.new ReleasedRunningItemListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/sharding/0/running", "127.0.0.1@-@1"));
        verify(failoverService).failoverIfNoneClaimed();
    }
    
    @Test
    void assertReleasedRunningItemListenerLeavesItemOfOnlineOwnerToIt() {
        registerJobWithFailover();
        when(executionService.isRunningNodePath("/test_job/sharding/0/running")).thenReturn(true);
        when(instanceService.isJobInstanceOnlineAsCached("127.0.0.1@-@1")).thenReturn(true);
        failoverListenerManager.new ReleasedRunningItemListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/sharding/0/running", "127.0.0.1@-@1"));
        verify(failoverService, never()).failoverIfNoneClaimed();
    }
    
    @Test
    void assertReleasedRunningItemListenerIgnoresOtherEvents() {
        registerJobWithFailover();
        lenient().when(executionService.isRunningNodePath("/test_job/sharding/0/running")).thenReturn(true);
        DataChangedEventListener listener = failoverListenerManager.new ReleasedRunningItemListener();
        listener.onChange(new DataChangedEvent(Type.ADDED, "/test_job/sharding/0/running", "127.0.0.1@-@1"));
        listener.onChange(new DataChangedEvent(Type.UPDATED, "/test_job/sharding/0/running", "127.0.0.1@-@1"));
        listener.onChange(new DataChangedEvent(Type.DELETED, "/test_job/sharding/0/misfire", "127.0.0.1@-@1"));
        // A running node which an earlier version has written has no value.
        listener.onChange(new DataChangedEvent(Type.DELETED, "/test_job/sharding/0/running", ""));
        verify(failoverService, never()).failoverIfNoneClaimed();
    }
    
    @Test
    void assertOfferedFailoverItemListenerChecksFailoverWhenFlagIsWrittenAgain() {
        registerJobWithFailover();
        failoverListenerManager.new OfferedFailoverItemListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/leader/failover/items/0", "1"));
        verify(failoverService).failoverIfNoneClaimed();
    }
    
    @Test
    void assertOfferedFailoverItemListenerChecksFailoverWhenCreationAndOfferAreReportedAsOne() {
        registerJobWithFailover();
        failoverListenerManager.new OfferedFailoverItemListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/leader/failover/items/0", "1"));
        verify(failoverService).failoverIfNoneClaimed();
    }
    
    @Test
    void assertOfferedFailoverItemListenerIgnoresOtherEvents() {
        registerJobWithFailover();
        DataChangedEventListener listener = failoverListenerManager.new OfferedFailoverItemListener();
        listener.onChange(new DataChangedEvent(Type.ADDED, "/test_job/leader/failover/items/0", ""));
        listener.onChange(new DataChangedEvent(Type.UPDATED, "/test_job/leader/failover/items/0", ""));
        listener.onChange(new DataChangedEvent(Type.DELETED, "/test_job/leader/failover/items/0", ""));
        listener.onChange(new DataChangedEvent(Type.UPDATED, "/test_job/sharding/0/failover", "127.0.0.1@-@1"));
        verify(failoverService, never()).failoverIfNoneClaimed();
    }
    
    @Test
    void assertReleasedAndOfferedFailoverItemListenersIgnoreShutDownJob() {
        lenient().when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
        lenient().when(executionService.isRunningNodePath("/test_job/sharding/0/running")).thenReturn(true);
        failoverListenerManager.new ReleasedRunningItemListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/sharding/0/running", "127.0.0.1@-@1"));
        failoverListenerManager.new OfferedFailoverItemListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/leader/failover/items/0", "1"));
        verify(failoverService, never()).failoverIfNoneClaimed();
    }
    
    @Test
    void assertReleasedAndOfferedFailoverItemListenersDoNothingWithoutFailover() {
        registerJobWithFailover();
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(false).build());
        when(executionService.isRunningNodePath("/test_job/sharding/0/running")).thenReturn(true);
        failoverListenerManager.new ReleasedRunningItemListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/sharding/0/running", "127.0.0.1@-@1"));
        failoverListenerManager.new OfferedFailoverItemListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/leader/failover/items/0", "1"));
        verify(failoverService, never()).failoverIfNoneClaimed();
    }
    
    private void registerJobWithFailover() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        lenient().when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").failover(true).build());
    }
}
