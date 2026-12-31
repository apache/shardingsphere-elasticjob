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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.common.collect.Lists;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExecutionContextServiceTest {
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Mock
    private ConfigurationService configService;
    
    private final ExecutionContextService executionContextService = new ExecutionContextService(null, "test_job");
    
    @BeforeEach
    void setUp() {
        ReflectionUtils.setFieldValue(executionContextService, "jobNodeStorage", jobNodeStorage);
        ReflectionUtils.setFieldValue(executionContextService, "configService", configService);
        JobRegistry.getInstance().addJobInstance("test_job", new JobInstance("127.0.0.1@-@0"));
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown("test_job");
    }
    
    @Test
    void assertGetShardingContextWhenNotAssignShardingItem() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?").setProperty("streaming.process", Boolean.TRUE.toString()).monitorExecution(false).build());
        ShardingContexts shardingContexts = executionContextService.getJobShardingContext(Collections.emptyList());
        assertThat(shardingContexts.getTaskId(), is("test_job@-@@-@READY@-@127.0.0.1@-@0"));
        assertThat(shardingContexts.getShardingTotalCount(), is(3));
    }
    
    @Test
    void assertGetShardingContextWhenAssignConsecutiveShardingItems() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 100).cron("0/1 * * * * ?").monitorExecution(false).build());
        ShardingContexts actual = executionContextService.getJobShardingContext(IntStream.range(0, 100).boxed().collect(Collectors.toList()));
        assertThat(actual.getTaskId(), is("test_job@-@0-99@-@READY@-@127.0.0.1@-@0"));
        assertThat(actual.getShardingItemParameters().size(), is(100));
    }
    
    @Test
    void assertGetShardingContextWhenAssignNonConsecutiveShardingItems() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 10).cron("0/1 * * * * ?").monitorExecution(false).build());
        ShardingContexts actual = executionContextService.getJobShardingContext(Arrays.asList(0, 1, 2, 3, 5, 7, 8, 9));
        assertThat(actual.getTaskId(), is("test_job@-@0-3,5,7-9@-@READY@-@127.0.0.1@-@0"));
    }
    
    @Test
    void assertGetShardingContextWhenAssignShardingItems() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").setProperty("streaming.process", Boolean.TRUE.toString()).monitorExecution(false).build());
        Map<Integer, String> map = new HashMap<>(3);
        map.put(0, "A");
        map.put(1, "B");
        ShardingContexts expected = new ShardingContexts("fake_task_id", "test_job", 3, "", map);
        assertShardingContext(executionContextService.getJobShardingContext(Arrays.asList(0, 1)), expected);
    }
    
    @Test
    void assertGetShardingContextWhenHasRunningItems() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").setProperty("streaming.process", Boolean.TRUE.toString()).monitorExecution(true).build());
        when(jobNodeStorage.isJobNodeExisted("sharding/0/running")).thenReturn(false);
        when(jobNodeStorage.isJobNodeExisted("sharding/1/running")).thenReturn(true);
        Map<Integer, String> map = new HashMap<>(1, 1);
        map.put(0, "A");
        ShardingContexts expected = new ShardingContexts("fake_task_id", "test_job", 3, "", map);
        assertShardingContext(executionContextService.getJobShardingContext(Lists.newArrayList(0, 1)), expected);
    }
    
    @Test
    void assertRepeatedExecutionsKeepTaskIdFormatStable() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).cron("0/1 * * * * ?").monitorExecution(false).build());
        String first = executionContextService.getJobShardingContext(Collections.singletonList(0)).getTaskId();
        String second = executionContextService.getJobShardingContext(Collections.singletonList(0)).getTaskId();
        assertThat(first, is(second));
    }
    
    @Test
    void assertGetShardingContextForFailover() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").setProperty("streaming.process", Boolean.TRUE.toString()).monitorExecution(false).build());
        final ShardingContexts actual = executionContextService.getJobShardingContext(Lists.newArrayList(1), ExecutionType.FAILOVER);
        assertThat(actual.getTaskId().split("@-@")[2], is(ExecutionType.FAILOVER.name()));
        assertThat(actual.getShardingItemParameters(), is(Collections.singletonMap(1, "B")));
    }
    
    @Test
    void assertGetShardingContextWithFencingTokensOfShardingItems() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").monitorExecution(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/0/fence")).thenReturn("5:127.0.0.1@-@0");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/fence")).thenReturn("8:127.0.0.1@-@0");
        ShardingContexts actual = executionContextService.getJobShardingContext(Lists.newArrayList(0, 1), ExecutionType.READY);
        // The sharding items were assigned at different times, so each carries the token of its own assignment.
        assertThat(actual.getFencingToken(0), is(5L));
        assertThat(actual.getFencingToken(1), is(8L));
        assertThat(actual.createShardingContext(0).getFencingToken(), is(5L));
        assertThat(actual.createShardingContext(1).getFencingToken(), is(8L));
    }
    
    @Test
    void assertGetShardingContextDoesNotCarryFencingTokenOfJobWhichIsNotAssignedYet() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").monitorExecution(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/fence")).thenReturn("5:127.0.0.1@-@0");
        // An assignment of the sharding items increases the token of the job before it writes the fences, so the token of the job is ahead of them in between.
        lenient().when(jobNodeStorage.getJobNodeDataDirectly("leader/sharding/fencing-token")).thenReturn("6");
        ShardingContexts actual = executionContextService.getJobShardingContext(Lists.newArrayList(1), ExecutionType.READY);
        assertThat(actual.getFencingToken(1), is(5L));
        verify(jobNodeStorage, never()).getJobNodeDataDirectly("leader/sharding/fencing-token");
    }
    
    @Test
    void assertGetShardingContextWithoutFence() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3)
                .cron("0/1 * * * * ?").shardingItemParameters("0=A,1=B,2=C").monitorExecution(false).build());
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/fence")).thenReturn("");
        ShardingContexts actual = executionContextService.getJobShardingContext(Lists.newArrayList(1), ExecutionType.READY);
        // A job which was sharded before fences existed has no fence, so its sharding items carry the token zero.
        assertThat(actual.getFencingToken(1), is(0L));
        assertThat(actual.createShardingContext(1).getFencingToken(), is(0L));
    }
    
    private void assertShardingContext(final ShardingContexts actual, final ShardingContexts expected) {
        assertThat(actual.getJobName(), is(expected.getJobName()));
        assertThat(actual.getShardingTotalCount(), is(expected.getShardingTotalCount()));
        assertThat(actual.getJobParameter(), is(expected.getJobParameter()));
        assertThat(actual.getShardingItemParameters().size(), is(expected.getShardingItemParameters().size()));
        for (int i = 0; i < expected.getShardingItemParameters().size(); i++) {
            assertThat(actual.getShardingItemParameters().get(i), is(expected.getShardingItemParameters().get(i)));
        }
    }
    
    @Test
    void assertGetShardingContextWithMalformedShardingItemParametersIsLogged() {
        when(configService.load(false)).thenReturn(JobConfiguration.newBuilder("test_job", 3).shardingItemParameters("0=region=east").monitorExecution(false).build());
        Logger logger = (Logger) LoggerFactory.getLogger(ExecutionContextService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThrows(JobConfigurationException.class, () -> executionContextService.getJobShardingContext(Collections.singletonList(0)));
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list.stream().filter(each -> Level.ERROR == each.getLevel()).count(), is(1L));
    }
}
