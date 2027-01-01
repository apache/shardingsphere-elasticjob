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

package org.apache.shardingsphere.elasticjob.kernel.executor;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.fixture.executor.ClassedFooJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent.ExecutionSource;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Arrays;
import java.util.Collections;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ElasticJobExecutorManualTriggerTest {
    
    @Mock
    private JobFacade jobFacade;
    
    private ElasticJobExecutor elasticJobExecutor;
    
    @BeforeEach
    void setUp() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 1).cron("0/1 * * * * ?").build();
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(jobConfig);
        when(jobFacade.registerRunningNode(anyInt(), any())).thenReturn(true);
        elasticJobExecutor = new ElasticJobExecutor(mock(FooJob.class), jobConfig, jobFacade);
        ReflectionUtils.setFieldValue(elasticJobExecutor, "jobItemExecutor", mock(ClassedFooJobExecutor.class));
    }
    
    @AfterEach
    void tearDown() {
        elasticJobExecutor.shutdown();
    }
    
    @Test
    void assertExecuteWithManualTriggerExecutionSource() {
        when(jobFacade.getShardingContexts()).thenReturn(createShardingContexts(ExecutionType.READY));
        elasticJobExecutor.executeManually();
        assertPostedExecutionSources(ExecutionSource.MANUAL_TRIGGER, ExecutionSource.MANUAL_TRIGGER);
    }
    
    @Test
    void assertExecuteWithManualTriggerExecutionSourceOfFixedRateJob() {
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(JobConfiguration.newBuilder("test_job", 1).fixedRateMillis(1000L).build());
        when(jobFacade.getShardingContexts()).thenReturn(createShardingContexts(ExecutionType.READY));
        elasticJobExecutor.executeManually();
        assertPostedExecutionSources(ExecutionSource.MANUAL_TRIGGER, ExecutionSource.MANUAL_TRIGGER);
    }
    
    @Test
    void assertExecuteWithNormalTriggerExecutionSourceOfOneOffJob() {
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(JobConfiguration.newBuilder("test_job", 1).build());
        when(jobFacade.getShardingContexts()).thenReturn(createShardingContexts(ExecutionType.READY));
        elasticJobExecutor.executeManually();
        assertPostedExecutionSources(ExecutionSource.NORMAL_TRIGGER, ExecutionSource.NORMAL_TRIGGER);
    }
    
    @Test
    void assertExecuteWithFailoverExecutionSourceWhenManualTriggered() {
        when(jobFacade.getShardingContexts()).thenReturn(createShardingContexts(ExecutionType.FAILOVER));
        elasticJobExecutor.executeManually();
        assertPostedExecutionSources(ExecutionSource.FAILOVER, ExecutionSource.FAILOVER);
    }
    
    @Test
    void assertExecuteWithMisfireExecutionSourceAfterManualTrigger() {
        final ShardingContexts shardingContexts = createShardingContexts(ExecutionType.READY);
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        elasticJobExecutor.executeManually();
        assertPostedExecutionSources(ExecutionSource.MANUAL_TRIGGER, ExecutionSource.MANUAL_TRIGGER, ExecutionSource.MISFIRE, ExecutionSource.MISFIRE);
    }
    
    private ShardingContexts createShardingContexts(final ExecutionType executionType) {
        return new ShardingContexts("test_job@-@0@-@" + executionType.name() + "@-@127.0.0.1@-@1", "test_job", 1, "", Collections.singletonMap(0, "A"));
    }
    
    private void assertPostedExecutionSources(final ExecutionSource... expected) {
        ArgumentCaptor<JobExecutionEvent> eventCaptor = ArgumentCaptor.forClass(JobExecutionEvent.class);
        verify(jobFacade, times(expected.length)).postJobExecutionEvent(eventCaptor.capture());
        assertThat(eventCaptor.getAllValues().stream().map(JobExecutionEvent::getSource).collect(Collectors.toList()), is(Arrays.asList(expected)));
    }
}
