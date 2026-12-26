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
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The round of a sharding item is completed for the jobs which depend on its job, once, and only when the sharding item has run to completion.
 *
 * <p>
 * The sharding items which are fenced or not started are covered by {@link ElasticJobExecutorFencingTest}, and the ones which time out by
 * {@link ElasticJobExecutorTest}.
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ElasticJobExecutorRoundCompletionTest {
    
    @Mock
    private FooJob fooJob;
    
    private JobConfiguration jobConfig;
    
    @Mock
    private JobFacade jobFacade;
    
    @Mock
    private JobRuntimeService jobRuntimeService;
    
    @Mock
    private ClassedFooJobExecutor jobItemExecutor;
    
    private ElasticJobExecutor elasticJobExecutor;
    
    @BeforeEach
    void setUp() {
        // The registry of the jobs is static, and a job instance which another test has left in it would make the job write running nodes, so none is registered.
        JobRegistry.getInstance().shutdown("test_job");
        jobConfig = createJobConfiguration();
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(jobConfig);
        when(jobFacade.getJobRuntimeService()).thenReturn(jobRuntimeService);
        lenient().when(jobFacade.registerRunningNode(anyInt(), any())).thenReturn(true);
        elasticJobExecutor = new ElasticJobExecutor(fooJob, jobConfig, jobFacade);
        ReflectionUtils.setFieldValue(elasticJobExecutor, "jobItemExecutor", jobItemExecutor);
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    private JobConfiguration createJobConfiguration() {
        return JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").jobParameter("param").failover(true).misfire(false).jobErrorHandlerType("FOO").description("desc").build();
    }
    
    @Test
    void assertExecuteRegistersSucceededShardingItemsOnce() {
        prepareForIsNotMisfire(jobFacade, createMultipleShardingContexts());
        elasticJobExecutor.execute();
        // The round of each sharding item which has succeeded is completed once, for the jobs which depend on it.
        verify(jobFacade).registerShardingItemSucceeded(0);
        verify(jobFacade).registerShardingItemSucceeded(1);
        verify(jobFacade, times(2)).registerShardingItemSucceeded(anyInt());
    }
    
    @Test
    void assertExecuteRegistersSucceededShardingItemsOfMisfiredExecutionAgain() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(true, false);
        elasticJobExecutor.execute();
        // The misfired execution is a round of its own, which is completed when it succeeds.
        verify(jobItemExecutor, times(2)).process(any(), any(), any(), any());
        verify(jobFacade, times(2)).registerShardingItemSucceeded(0);
    }
    
    @Test
    void assertExecuteDoesNotRegisterFailedShardingItemAsSucceeded() {
        prepareForIsNotMisfire(jobFacade, createMultipleShardingContexts());
        doAnswer(invocation -> {
            if (0 == ((ShardingContext) invocation.getArgument(3)).getShardingItem()) {
                throw new IllegalStateException("The sharding item has failed.");
            }
            return null;
        }).when(jobItemExecutor).process(any(), any(), any(), any());
        elasticJobExecutor.execute();
        // The round of a sharding item which has failed is not completed, so it runs again at the next trigger.
        verify(jobFacade, never()).registerShardingItemSucceeded(0);
        verify(jobFacade).registerShardingItemSucceeded(1);
    }
    
    @Test
    void assertMisfiredExecutionOfDependentJobCarriesFencingTokenOfTheTimeItRuns() {
        ShardingContexts shardingContexts = createSingleShardingContexts();
        shardingContexts.setFencingTokens(Collections.singletonMap(0, 3L));
        // No job instance is registered for the job, so no running node is written, and the fence is checked once for each token.
        JobConfiguration dependentJobConfig = JobConfiguration.newBuilder("test_job", 1).dependsOn("upstream_job").build();
        when(jobFacade.loadJobConfiguration(anyBoolean())).thenReturn(dependentJobConfig);
        ElasticJobExecutor executor = new ElasticJobExecutor(fooJob, dependentJobConfig, jobFacade);
        ReflectionUtils.setFieldValue(executor, "jobItemExecutor", jobItemExecutor);
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false);
        when(jobFacade.isExecuteMisfired(any())).thenReturn(true, false);
        // The sharding items which are still ready are returned as new sharding contexts, which carry the tokens of the ones they were taken from.
        ShardingContexts readyShardingContexts = new ShardingContexts(shardingContexts.getTaskId(), "test_job", 1, "", shardingContexts.getShardingItemParameters());
        readyShardingContexts.setFencingTokens(Collections.singletonMap(0, 3L));
        when(jobFacade.retainReadyShardingContexts(shardingContexts)).thenReturn(readyShardingContexts);
        when(jobFacade.getFencingTokens(readyShardingContexts.getShardingItemParameters().keySet())).thenReturn(Collections.singletonMap(0, 5L));
        executor.execute();
        // The sharding items may have been assigned again since the trigger, so the misfired execution is checked with the token of the time it runs, not with the
        // one of the sharding contexts which the ready sharding items were taken from.
        verify(jobFacade).isExecutionFenced(anyLong(), eq(0), eq(3L));
        verify(jobFacade).isExecutionFenced(anyLong(), eq(0), eq(5L));
        verify(jobItemExecutor, times(2)).process(any(), any(), any(), any());
    }
    
    private ShardingContexts createSingleShardingContexts() {
        Map<Integer, String> map = new HashMap<>(1, 1);
        map.put(0, "A");
        return new ShardingContexts("test_job@-@0@-@" + ExecutionType.READY.name() + "@-@127.0.0.1@-@1", "test_job", 1, "", map);
    }
    
    private ShardingContexts createMultipleShardingContexts() {
        Map<Integer, String> map = new HashMap<>(2, 1);
        map.put(0, "A");
        map.put(1, "B");
        return new ShardingContexts("test_job@-@0,1@-@READY@-@127.0.0.1@-@1", "test_job", 2, "", map);
    }
    
    private void prepareForIsNotMisfire(final JobFacade jobFacade, final ShardingContexts shardingContexts) {
        when(jobFacade.getShardingContexts()).thenReturn(shardingContexts);
        when(jobFacade.misfireIfRunning(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false);
        lenient().when(jobFacade.isExecuteMisfired(shardingContexts.getShardingItemParameters().keySet())).thenReturn(false);
    }
}
