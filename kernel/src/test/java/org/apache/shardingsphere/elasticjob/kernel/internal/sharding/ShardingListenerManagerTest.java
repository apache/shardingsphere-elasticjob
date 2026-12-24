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

package org.apache.shardingsphere.elasticjob.kernel.internal.sharding;

import com.google.common.collect.Lists;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.fixture.YamlConstants;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShardingListenerManagerTest {
    
    // The character is not written as an escape sequence, which the code style does not allow.
    private static final String NON_BREAKING_SPACE = String.valueOf((char) 0x00A0);
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private JobScheduleController jobScheduleController;
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private ShardingService shardingService;
    
    @Mock
    private ConfigurationService configService;
    
    private ShardingListenerManager shardingListenerManager;
    
    @BeforeEach
    void setUp() {
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        shardingListenerManager = new ShardingListenerManager(null, "test_job");
        ReflectionUtils.setSuperclassFieldValue(shardingListenerManager, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(shardingListenerManager, "shardingService", shardingService);
        ReflectionUtils.setFieldValue(shardingListenerManager, "configService", configService);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertStart() {
        shardingListenerManager.start();
        verify(jobNodeStorage, times(4)).addDataListener(any(DataChangedEventListener.class));
    }
    
    @Test
    void assertShardingTotalCountChangedJobListenerWhenIsNotConfigPath() {
        shardingListenerManager.new ShardingTotalCountChangedJobListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/config/other", ""));
        verify(shardingService, times(0)).setReshardingFlag();
    }
    
    @Test
    void assertShardingTotalCountChangedJobListenerWhenIsConfigPathButCurrentShardingTotalCountIsZero() {
        shardingListenerManager.new ShardingTotalCountChangedJobListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/config", YamlConstants.getJobYaml()));
        verify(shardingService, times(0)).setReshardingFlag();
    }
    
    @Test
    void assertShardingTotalCountChangedJobListenerWhenIsConfigPathAndCurrentShardingTotalCountIsEqualToNewShardingTotalCount() {
        JobRegistry.getInstance().setCurrentShardingTotalCount("test_job", 3);
        shardingListenerManager.new ShardingTotalCountChangedJobListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/config", YamlConstants.getJobYaml()));
        verify(shardingService, times(0)).setReshardingFlag();
        JobRegistry.getInstance().setCurrentShardingTotalCount("test_job", 0);
    }
    
    @Test
    void assertShardingTotalCountChangedJobListenerWhenIsConfigPathAndCurrentShardingTotalCountIsNotEqualToNewShardingTotalCount() {
        JobRegistry.getInstance().setCurrentShardingTotalCount("test_job", 5);
        shardingListenerManager.new ShardingTotalCountChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", YamlConstants.getJobYaml()));
        verify(shardingService).setReshardingFlag();
        JobRegistry.getInstance().setCurrentShardingTotalCount("test_job", 0);
    }
    
    @Test
    void assertShardingTotalCountChangedJobListenerWhenConfigurationIsRemoved() {
        JobRegistry.getInstance().setCurrentShardingTotalCount("test_job", 3);
        shardingListenerManager.new ShardingTotalCountChangedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/config", ""));
        verify(shardingService, times(0)).setReshardingFlag();
        JobRegistry.getInstance().setCurrentShardingTotalCount("test_job", 0);
    }
    
    @Test
    void assertLabelChangedJobListenerWhenIsNotConfigPath() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config/other", getJobYamlWithLabel("gray")));
        verify(shardingService, times(0)).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenLabelIsNotChanged() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentLabel("test_job", "gray");
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", getJobYamlWithLabel("gray")));
        verify(shardingService, times(0)).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenJobHasNoLabelBefore() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", getJobYamlWithLabel("gray")));
        verify(shardingService).setReshardingFlag();
        assertThat(JobRegistry.getInstance().getCurrentLabel("test_job"), is("gray"));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenLabelIsChanged() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentLabel("test_job", "gray");
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", getJobYamlWithLabel("blue")));
        verify(shardingService).setReshardingFlag();
        assertThat(JobRegistry.getInstance().getCurrentLabel("test_job"), is("blue"));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenLabelIsRemoved() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentLabel("test_job", "gray");
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", getJobYamlWithLabel(null)));
        verify(shardingService).setReshardingFlag();
        assertThat(JobRegistry.getInstance().getCurrentLabel("test_job"), is(""));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenOnlyBlanksAroundLabelAreChanged() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentLabel("test_job", "gray");
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", getJobYamlWithLabel(" gray ")));
        verify(shardingService, times(0)).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenOnlyNonBreakingSpacesAroundLabelAreChanged() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentLabel("test_job", "gray");
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", getJobYamlWithLabel(NON_BREAKING_SPACE + "gray" + NON_BREAKING_SPACE)));
        verify(shardingService, times(0)).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenLabelIsReplacedByNonBreakingSpace() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentLabel("test_job", "gray");
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", getJobYamlWithLabel(NON_BREAKING_SPACE)));
        verify(shardingService).setReshardingFlag();
        assertThat(JobRegistry.getInstance().getCurrentLabel("test_job"), is(""));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenCurrentLabelIsNonBreakingSpaceAndLabelIsRemoved() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentLabel("test_job", NON_BREAKING_SPACE);
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", getJobYamlWithLabel(null)));
        verify(shardingService, times(0)).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenJobIsStaticSharding() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentLabel("test_job", "gray");
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label("blue").staticSharding(true).build()));
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", yaml));
        verify(shardingService).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenConfigurationIsRemoved() {
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentLabel("test_job", "gray");
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/config", ""));
        verify(shardingService, times(0)).setReshardingFlag();
        assertThat(JobRegistry.getInstance().getCurrentLabel("test_job"), is("gray"));
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertLabelChangedJobListenerWhenJobIsShutdown() {
        shardingListenerManager.new LabelChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", getJobYamlWithLabel("gray")));
        verify(shardingService, times(0)).setReshardingFlag();
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenIsNotServerStatusPath() {
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/servers/127.0.0.1/other", ""));
        verify(shardingService, times(0)).setReshardingFlag();
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenIsServerStatusPathButUpdate() {
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/servers/127.0.0.1/status", ""));
        verify(shardingService, times(0)).setReshardingFlag();
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenIsInstanceChangeButJobInstanceIsShutdown() {
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/xxx", ""));
        verify(shardingService, times(0)).setReshardingFlag();
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenFinishedInstanceIsRemoved() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        when(shardingService.isFinished("xxx")).thenReturn(true);
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/xxx", ""));
        verify(shardingService, times(0)).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenUnfinishedInstanceIsRemoved() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.DELETED, "/test_job/instances/xxx", ""));
        verify(shardingService).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenIsInstanceChange() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/instances/xxx", ""));
        verify(shardingService).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenIsServerChange() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/servers/127.0.0.1", ""));
        verify(shardingService).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenIsServerChangeWithIpv6() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/servers/2001:db8::1", ""));
        verify(shardingService).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenIsNotServerStatusPathWithIpv6() {
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.ADDED, "/test_job/servers/2001:db8::1/other", ""));
        verify(shardingService, times(0)).setReshardingFlag();
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenIsConfigurationRemoved() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenThrow(new JobConfigurationException("Job configuration not found"));
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/servers/127.0.0.1", ""));
        verify(shardingService).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenIsStaticSharding() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).staticSharding(true).build());
        when(regCenter.getChildrenKeys("/test_job/sharding")).thenReturn(Lists.newArrayList("0"));
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/servers/127.0.0.1", ""));
        verify(shardingService, times(0)).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenIsStaticShardingButShardingItemsAreNotAssigned() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).staticSharding(true).build());
        when(regCenter.getChildrenKeys("/test_job/sharding")).thenReturn(Lists.newArrayList());
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/servers/127.0.0.1", ""));
        verify(shardingService).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertListenServersChangedJobListenerWhenJobIsShutdownWhileConfigurationIsLoaded() {
        registerJobWhichIsShutdownWhenConfigurationIsLoaded();
        shardingListenerManager.new ListenServersChangedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/servers/127.0.0.1", ""));
        verify(shardingService, times(0)).setReshardingFlag();
    }
    
    @Test
    void assertCronChangedAfterFinishedJobListenerWhenJobIsShutdownWhileConfigurationIsLoaded() {
        registerJobWhichIsShutdownWhenConfigurationIsLoaded();
        shardingListenerManager.new CronChangedAfterFinishedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", ""));
        verify(shardingService, times(0)).hasObsoleteFinishedInstance();
        verify(shardingService, times(0)).setReshardingFlag();
    }
    
    // The job is shut down while its configuration is loaded, after it has been checked, so the registry has no registry center for it any more.
    private void registerJobWhichIsShutdownWhenConfigurationIsLoaded() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenAnswer(invocation -> {
            JobRegistry.getInstance().shutdown("test_job");
            return JobConfiguration.newBuilder("test_job", 1).staticSharding(true).build();
        });
    }
    
    @Test
    void assertCronChangedAfterFinishedJobListenerWhenFinishedInstanceIsObsolete() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        when(shardingService.hasObsoleteFinishedInstance()).thenReturn(true);
        shardingListenerManager.new CronChangedAfterFinishedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", ""));
        verify(shardingService).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertCronChangedAfterFinishedJobListenerWhenIsStaticSharding() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).staticSharding(true).build());
        when(regCenter.getChildrenKeys("/test_job/sharding")).thenReturn(Lists.newArrayList("0"));
        shardingListenerManager.new CronChangedAfterFinishedJobListener().onChange(new DataChangedEvent(Type.UPDATED, "/test_job/config", ""));
        verify(shardingService, times(0)).setReshardingFlag();
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertReplayChangesWithoutJobInstance() {
        JobRegistry.getInstance().shutdown("test_job");
        shardingListenerManager.replayChanges();
        verifyNoInteractions(shardingService, configService);
    }
    
    @Test
    void assertReplayChangesAppliesShardingTotalCountOfConfigurationInRegistryCenter() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentShardingTotalCount("test_job", 5);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        when(regCenter.get("/test_job/config")).thenReturn(YamlConstants.getJobYaml());
        shardingListenerManager.replayChanges();
        // The instance and the server of this JVM are delivered, and the configuration is delivered as changed, whose sharding total count differs from the current one, so
        // the current one is replaced. Each of them marks the job for resharding.
        verify(shardingService, times(3)).setReshardingFlag();
        assertThat(JobRegistry.getInstance().getCurrentShardingTotalCount("test_job"), is(3));
    }
    
    @Test
    void assertReplayChangesAppliesLabelOfConfigurationInRegistryCenter() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentShardingTotalCount("test_job", 3);
        JobRegistry.getInstance().setCurrentLabel("test_job", "gray");
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 3).build());
        when(regCenter.get("/test_job/config")).thenReturn(getJobYamlWithLabel("blue"));
        shardingListenerManager.replayChanges();
        // The instance and the server of this JVM are delivered, and the configuration is delivered as changed, whose label differs from the current one, so the current
        // one is replaced. Each of them marks the job for resharding, while the sharding total count is the same.
        verify(shardingService, times(3)).setReshardingFlag();
        assertThat(JobRegistry.getInstance().getCurrentLabel("test_job"), is("blue"));
    }
    
    @Test
    void assertReplayChangesResetsShardingWithoutConfigurationInRegistryCenter() {
        JobRegistry.getInstance().registerRegistryCenter("test_job", regCenter);
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        JobRegistry.getInstance().setCurrentShardingTotalCount("test_job", 5);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        shardingListenerManager.replayChanges();
        // The configuration node is removed with the job, so nothing of it is delivered and the sharding total count is kept. The instance and the server of this JVM are
        // delivered, and each of them marks the job for resharding.
        verify(shardingService, times(2)).setReshardingFlag();
        assertThat(JobRegistry.getInstance().getCurrentShardingTotalCount("test_job"), is(5));
    }
    
    @Test
    void assertReplayChangesWhenRegistryCenterOfJobIsReleased() {
        JobRegistry.getInstance().shutdown("test_job");
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
        JobRegistry.getInstance().registerJob("test_job", jobScheduleController);
        when(configService.load(true)).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        assertDoesNotThrow(shardingListenerManager::replayChanges);
        // No configuration can be read, but the instance and the server of this JVM are delivered, and each of them marks the job for resharding.
        verify(shardingService, times(2)).setReshardingFlag();
    }
    
    private String getJobYamlWithLabel(final String label) {
        return YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").label(label).build()));
    }
}
