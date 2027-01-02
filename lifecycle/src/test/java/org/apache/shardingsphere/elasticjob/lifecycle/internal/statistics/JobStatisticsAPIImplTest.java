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

package org.apache.shardingsphere.elasticjob.lifecycle.internal.statistics;

import org.apache.shardingsphere.elasticjob.lifecycle.api.JobStatisticsAPI;
import org.apache.shardingsphere.elasticjob.lifecycle.domain.JobBriefInfo;
import org.apache.shardingsphere.elasticjob.lifecycle.fixture.LifecycleYamlConstants;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobStatisticsAPIImplTest {
    
    private JobStatisticsAPI jobStatisticsAPI;
    
    // TODO We should not use `Mock.Strictness.LENIENT` here, but the default. This is a flaw in the unit test design.
    @Mock(strictness = Mock.Strictness.LENIENT)
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        jobStatisticsAPI = new JobStatisticsAPIImpl(regCenter);
    }
    
    @Test
    void assertGetJobsTotalCount() {
        when(regCenter.getChildrenKeys("/")).thenReturn(Arrays.asList("test_job_1", "test_job_2"));
        assertThat(jobStatisticsAPI.getJobsTotalCount(), is(2));
    }
    
    @Test
    void assertDefaultGetAllJobNamesForExistingImplementations() {
        JobStatisticsAPI api = mock(JobStatisticsAPI.class);
        JobBriefInfo first = new JobBriefInfo();
        first.setJobName("first");
        JobBriefInfo second = new JobBriefInfo();
        second.setJobName("second");
        when(api.getAllJobsBriefInfo()).thenReturn(Arrays.asList(second, first));
        when(api.getAllJobNames()).thenCallRealMethod();
        assertThat(api.getAllJobNames(), is(Arrays.asList("first", "second")));
    }
    
    @Test
    void assertGetAllJobNamesWithOneRegistryRead() {
        when(regCenter.getChildrenKeys("/")).thenReturn(Arrays.asList("test_job_2", "elasticjob-probe", "test_job_1"));
        Collection<String> actual = jobStatisticsAPI.getAllJobNames();
        assertThat(actual, is(Arrays.asList("test_job_1", "test_job_2")));
        verify(regCenter).getChildrenKeys("/");
        verifyNoMoreInteractions(regCenter);
        assertThat(actual.size(), is(jobStatisticsAPI.getJobsTotalCount()));
        assertNull(jobStatisticsAPI.getJobBriefInfo("test_job_1"));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"label: ''", "label: '   '", "label: \"\\xA0\""})
    void assertGetJobBriefInfoWithBlankLabel(final String labelYaml) {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job", "desc") + labelYaml + "\n");
        assertNull(jobStatisticsAPI.getJobBriefInfo("test_job").getLabel());
    }
    
    @Test
    void assertGetJobBriefInfoWithNonBlankLabel() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job", "desc") + "label: ' batch '\n");
        assertThat(jobStatisticsAPI.getJobBriefInfo("test_job").getLabel(), is(" batch "));
    }
    
    @Test
    void assertGetJobBriefInfoStopsAtFirstEnabledServerAndStaleAssignment() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job", "desc") + "label: batch\n");
        when(regCenter.getChildrenKeys("/test_job/instances")).thenReturn(Collections.singletonList("live"));
        when(regCenter.getChildrenKeys("/test_job/servers")).thenReturn(Arrays.asList("ip1", "ip2", "ip3"));
        when(regCenter.getDirectly("/test_job/servers/ip1")).thenReturn("DISABLED");
        when(regCenter.getDirectly("/test_job/servers/ip2")).thenReturn("");
        when(regCenter.getChildrenKeys("/test_job/sharding")).thenReturn(Arrays.asList("0", "1", "2"));
        when(regCenter.getDirectly("/test_job/sharding/0/instance")).thenReturn("");
        when(regCenter.getDirectly("/test_job/sharding/1/instance")).thenReturn("stale");
        JobBriefInfo actual = jobStatisticsAPI.getJobBriefInfo("test_job");
        assertThat(actual.getLabel(), is("batch"));
        assertThat(actual.getStatus(), is(JobBriefInfo.JobStatus.SHARDING_FLAG));
        verify(regCenter).getDirectly("/test_job/config");
        verify(regCenter).getChildrenKeys("/test_job/instances");
        verify(regCenter).getDirectly("/test_job/servers/ip2");
        verify(regCenter, never()).getDirectly("/test_job/servers/ip3");
        verify(regCenter).getDirectly("/test_job/sharding/1/instance");
        verify(regCenter, never()).getDirectly("/test_job/sharding/2/instance");
    }
    
    @Test
    void assertGetOKJobBriefInfo() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job", "desc"));
        when(regCenter.getChildrenKeys("/test_job/servers")).thenReturn(Arrays.asList("ip1", "ip2"));
        when(regCenter.getChildrenKeys("/test_job/instances")).thenReturn(Arrays.asList("ip1@-@defaultInstance", "ip2@-@defaultInstance"));
        when(regCenter.getChildrenKeys("/test_job/sharding")).thenReturn(Arrays.asList("0", "1", "2"));
        when(regCenter.get("/test_job/sharding/0/instance")).thenReturn("ip3@-@oldInstance");
        when(regCenter.getDirectly("/test_job/sharding/0/instance")).thenReturn("ip1@-@defaultInstance");
        when(regCenter.getDirectly("/test_job/sharding/1/instance")).thenReturn("ip1@-@defaultInstance");
        when(regCenter.getDirectly("/test_job/sharding/2/instance")).thenReturn("ip2@-@defaultInstance");
        when(regCenter.getChildrenKeys("/test_job/instances")).thenReturn(Arrays.asList("ip1@-@defaultInstance", "ip2@-@defaultInstance"));
        JobBriefInfo jobBrief = jobStatisticsAPI.getJobBriefInfo("test_job");
        assertThat(jobBrief.getJobName(), is("test_job"));
        assertThat(jobBrief.getDescription(), is("desc"));
        assertThat(jobBrief.getCron(), is("0/1 * * * * ?"));
        assertThat(jobBrief.getInstanceCount(), is(2));
        assertThat(jobBrief.getShardingTotalCount(), is(3));
        assertThat(jobBrief.getStatus(), is(JobBriefInfo.JobStatus.OK));
        assertNull(jobBrief.getLabel());
        verify(regCenter).getChildrenKeys("/test_job/instances");
        verify(regCenter).getDirectly("/test_job/servers/ip1");
        verify(regCenter, never()).getDirectly("/test_job/servers/ip2");
    }
    
    @Test
    void assertGetJobBriefInfoWithCronHasNoFixedRate() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job", "desc"));
        JobBriefInfo jobBrief = jobStatisticsAPI.getJobBriefInfo("test_job");
        assertThat(jobBrief.getCron(), is("0/1 * * * * ?"));
        assertThat(jobBrief.getFixedRateMillis(), is(0L));
    }
    
    @Test
    void assertGetJobBriefInfoWithFixedRate() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleFixedRateJobYaml("test_job", "desc"));
        when(regCenter.getChildrenKeys("/test_job/instances")).thenReturn(Arrays.asList("ip1@-@defaultInstance", "ip2@-@defaultInstance"));
        JobBriefInfo jobBrief = jobStatisticsAPI.getJobBriefInfo("test_job");
        assertThat(jobBrief.getJobName(), is("test_job"));
        assertThat(jobBrief.getDescription(), is("desc"));
        assertNull(jobBrief.getCron());
        assertThat(jobBrief.getFixedRateMillis(), is(500L));
        assertThat(jobBrief.getInstanceCount(), is(2));
        assertThat(jobBrief.getShardingTotalCount(), is(3));
    }
    
    @Test
    void assertGetOKJobBriefInfoWithPartialDisabledServer() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job", "desc"));
        when(regCenter.getChildrenKeys("/test_job/servers")).thenReturn(Arrays.asList("ip1", "ip2"));
        when(regCenter.getDirectly("/test_job/servers/ip1")).thenReturn("DISABLED");
        when(regCenter.getChildrenKeys("/test_job/instances")).thenReturn(Arrays.asList("ip1@-@defaultInstance", "ip2@-@defaultInstance"));
        when(regCenter.getChildrenKeys("/test_job/sharding")).thenReturn(Arrays.asList("0", "1"));
        when(regCenter.getDirectly("/test_job/sharding/0/instance")).thenReturn("ip1@-@defaultInstance");
        when(regCenter.getDirectly("/test_job/sharding/1/instance")).thenReturn("ip2@-@defaultInstance");
        JobBriefInfo jobBrief = jobStatisticsAPI.getJobBriefInfo("test_job");
        assertThat(jobBrief.getStatus(), is(JobBriefInfo.JobStatus.OK));
    }
    
    @Test
    void assertGetDisabledJobBriefInfo() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job", "desc"));
        when(regCenter.getChildrenKeys("/test_job/servers")).thenReturn(Arrays.asList("ip1", "ip2"));
        when(regCenter.get("/test_job/servers/ip1")).thenReturn("ENABLED");
        when(regCenter.get("/test_job/servers/ip2")).thenReturn("ENABLED");
        when(regCenter.getDirectly("/test_job/servers/ip1")).thenReturn("DISABLED");
        when(regCenter.getDirectly("/test_job/servers/ip2")).thenReturn("DISABLED");
        when(regCenter.getChildrenKeys("/test_job/instances")).thenReturn(Arrays.asList("ip1@-@defaultInstance", "ip2@-@defaultInstance"));
        JobBriefInfo jobBrief = jobStatisticsAPI.getJobBriefInfo("test_job");
        assertThat(jobBrief.getStatus(), is(JobBriefInfo.JobStatus.DISABLED));
    }
    
    @Test
    void assertGetJobBriefInfoWithoutAssignedItems() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job", "desc"));
        when(regCenter.getChildrenKeys("/test_job/instances")).thenReturn(Collections.singletonList("live"));
        when(regCenter.getChildrenKeys("/test_job/servers")).thenReturn(Collections.singletonList("ip1"));
        when(regCenter.getChildrenKeys("/test_job/sharding")).thenReturn(Arrays.asList("0", "1"));
        when(regCenter.getDirectly("/test_job/sharding/0/instance")).thenReturn("");
        assertThat(jobStatisticsAPI.getJobBriefInfo("test_job").getStatus(), is(JobBriefInfo.JobStatus.SHARDING_FLAG));
    }
    
    @Test
    void assertGetShardingErrorJobBriefInfo() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job", "desc"));
        when(regCenter.getChildrenKeys("/test_job/servers")).thenReturn(Arrays.asList("ip1", "ip2"));
        when(regCenter.getChildrenKeys("/test_job/instances")).thenReturn(Arrays.asList("ip1@-@defaultInstance", "ip2@-@defaultInstance"));
        when(regCenter.getChildrenKeys("/test_job/sharding")).thenReturn(Arrays.asList("0", "1", "2"));
        when(regCenter.getDirectly("/test_job/sharding/0/instance")).thenReturn("ip1@-@defaultInstance");
        when(regCenter.getDirectly("/test_job/sharding/1/instance")).thenReturn("ip2@-@defaultInstance");
        when(regCenter.getDirectly("/test_job/sharding/2/instance")).thenReturn("ip3@-@defaultInstance");
        JobBriefInfo jobBrief = jobStatisticsAPI.getJobBriefInfo("test_job");
        assertThat(jobBrief.getStatus(), is(JobBriefInfo.JobStatus.SHARDING_FLAG));
    }
    
    @Test
    void assertGetCrashedJobBriefInfo() {
        when(regCenter.getDirectly("/test_job/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job", "desc"));
        JobBriefInfo jobBrief = jobStatisticsAPI.getJobBriefInfo("test_job");
        assertThat(jobBrief.getStatus(), is(JobBriefInfo.JobStatus.CRASHED));
    }
    
    @Test
    void assertGetAllJobsBriefInfoWithoutNamespace() {
        when(regCenter.getChildrenKeys("/")).thenReturn(Arrays.asList("test_job_1", "test_job_2"));
        assertThat(jobStatisticsAPI.getAllJobsBriefInfo().size(), is(0));
    }
    
    // The node which tells an empty registry center from an unreachable one is listed with the jobs for a moment.
    @Test
    void assertGetJobsTotalCountWithoutProbe() {
        when(regCenter.getChildrenKeys("/")).thenReturn(Arrays.asList("test_job", "elasticjob-probe"));
        assertThat(jobStatisticsAPI.getJobsTotalCount(), is(1));
    }
    
    @Test
    void assertGetAllJobsBriefInfo() {
        when(regCenter.getChildrenKeys("/")).thenReturn(Arrays.asList("test_job_1", "test_job_2"));
        when(regCenter.getDirectly("/test_job_1/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job_1", "desc1"));
        when(regCenter.getDirectly("/test_job_2/config")).thenReturn(LifecycleYamlConstants.getSimpleJobYaml("test_job_2", "desc2"));
        when(regCenter.getChildrenKeys("/test_job_1/servers")).thenReturn(Arrays.asList("ip1", "ip2"));
        when(regCenter.getChildrenKeys("/test_job_2/servers")).thenReturn(Arrays.asList("ip3", "ip4"));
        when(regCenter.getChildrenKeys("/test_job_1/sharding")).thenReturn(Arrays.asList("0", "1"));
        when(regCenter.getDirectly("/test_job_1/sharding/0/instance")).thenReturn("ip1@-@defaultInstance");
        when(regCenter.getDirectly("/test_job_1/sharding/1/instance")).thenReturn("ip2@-@defaultInstance");
        when(regCenter.getChildrenKeys("/test_job_2/sharding")).thenReturn(Arrays.asList("0", "1"));
        when(regCenter.getDirectly("/test_job_2/sharding/0/instance")).thenReturn("ip3@-@defaultInstance");
        when(regCenter.getDirectly("/test_job_2/sharding/1/instance")).thenReturn("ip4@-@defaultInstance");
        when(regCenter.getChildrenKeys("/test_job_1/instances")).thenReturn(Arrays.asList("ip1@-@defaultInstance", "ip2@-@defaultInstance"));
        when(regCenter.getChildrenKeys("/test_job_2/instances")).thenReturn(Arrays.asList("ip3@-@defaultInstance", "ip4@-@defaultInstance"));
        int i = 0;
        for (JobBriefInfo each : jobStatisticsAPI.getAllJobsBriefInfo()) {
            i++;
            assertThat(each.getJobName(), is("test_job_" + i));
            assertThat(each.getDescription(), is("desc" + i));
            assertThat(each.getCron(), is("0/1 * * * * ?"));
            assertThat(each.getInstanceCount(), is(2));
            assertThat(each.getShardingTotalCount(), is(3));
            assertThat(each.getStatus(), is(JobBriefInfo.JobStatus.OK));
        }
    }
    
    @Test
    void assertGetJobsBriefInfoByIp() {
        when(regCenter.getChildrenKeys("/")).thenReturn(Arrays.asList("test_job_1", "test_job_2", "test_job_3"));
        when(regCenter.isExisted("/test_job_1/servers/ip1")).thenReturn(true);
        when(regCenter.isExisted("/test_job_2/servers/ip1")).thenReturn(true);
        when(regCenter.get("/test_job_2/servers/ip1")).thenReturn("ENABLED");
        when(regCenter.getDirectly("/test_job_2/servers/ip1")).thenReturn("DISABLED");
        when(regCenter.getChildrenKeys("/test_job_1/instances")).thenReturn(Collections.singletonList("ip1@-@defaultInstance"));
        when(regCenter.getDirectly("/test_job_1/instances/ip1@-@defaultInstance")).thenReturn("jobInstanceId: ip1@-@defaultInstance\nserverIp: ip1\n");
        int i = 0;
        for (JobBriefInfo each : jobStatisticsAPI.getJobsBriefInfo("ip1")) {
            assertThat(each.getJobName(), is("test_job_" + ++i));
            if (i == 1) {
                assertThat(each.getInstanceCount(), is(1));
                assertThat(each.getStatus(), is(JobBriefInfo.JobStatus.OK));
            } else if (i == 2) {
                assertThat(each.getInstanceCount(), is(0));
                assertThat(each.getStatus(), is(JobBriefInfo.JobStatus.DISABLED));
            }
        }
    }
    
    @Test
    void assertGetJobsBriefInfoByIpv6InAnotherForm() {
        when(regCenter.getChildrenKeys("/")).thenReturn(Collections.singletonList("test_job"));
        when(regCenter.isExisted("/test_job/servers/2001:db8::1")).thenReturn(true);
        when(regCenter.getChildrenKeys("/test_job/instances")).thenReturn(Collections.singletonList("2001:db8::1@-@defaultInstance"));
        when(regCenter.getDirectly("/test_job/instances/2001:db8::1@-@defaultInstance")).thenReturn("jobInstanceId: 2001:db8::1@-@defaultInstance\nserverIp: 2001:db8::1\n");
        assertThat(jobStatisticsAPI.getJobsBriefInfo("2001:DB8:0:0:0:0:0:1").iterator().next().getInstanceCount(), is(1));
    }
    
    @Test
    void assertGetJobsBriefInfoByIpWhenInstanceDisappears() {
        when(regCenter.getChildrenKeys("/")).thenReturn(Collections.singletonList("test_job"));
        when(regCenter.isExisted("/test_job/servers/ip1")).thenReturn(true);
        when(regCenter.getChildrenKeys("/test_job/instances")).thenReturn(Collections.singletonList("ip1@-@defaultInstance"));
        when(regCenter.get("/test_job/instances/ip1@-@defaultInstance")).thenReturn("jobInstanceId: ip1@-@defaultInstance\nserverIp: ip1\n");
        JobBriefInfo actual = jobStatisticsAPI.getJobsBriefInfo("ip1").iterator().next();
        assertThat(actual.getInstanceCount(), is(0));
    }
    
    @Test
    void assertGetJobBriefInfoOfJobStoredUnderRejectedName() {
        when(regCenter.getDirectly("/test@-@job/config")).thenReturn("jobName: test@-@job\nshardingTotalCount: 3\ncron: 0/1 * * * * ?\n");
        assertThat(jobStatisticsAPI.getJobBriefInfo("test@-@job").getShardingTotalCount(), is(3));
    }
}
