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
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@ExtendWith(MockitoExtension.class)
class JobSchedulerTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    @Mock
    private FooJob fooJob;
    
    @Test
    void assertNewInstanceWithInvalidPropertiesOfFirstJobErrorHandlerType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 1).jobErrorHandlerType("FOO,BAR").build();
        jobConfig.getProps().setProperty("bar.required", "bar");
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> new JobScheduler(regCenter, fooJob, jobConfig));
        assertThat(actual.getMessage(), is("The property `foo.required` is required."));
    }
    
    @Test
    void assertNewInstanceWithInvalidPropertiesOfLaterJobErrorHandlerType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 1).jobErrorHandlerType("FOO,BAR").build();
        jobConfig.getProps().setProperty("foo.required", "foo");
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> new JobScheduler(regCenter, fooJob, jobConfig));
        assertThat(actual.getMessage(), is("The property `bar.required` is required."));
    }
    
    @Test
    void assertNewInstanceWithDuplicatedJobErrorHandlerTypes() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("test_job", 1).jobErrorHandlerType("FOO,foo").build();
        assertThrows(JobConfigurationException.class, () -> new JobScheduler(regCenter, fooJob, jobConfig));
    }
}
