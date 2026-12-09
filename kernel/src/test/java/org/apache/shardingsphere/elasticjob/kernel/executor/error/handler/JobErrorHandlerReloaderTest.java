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

package org.apache.shardingsphere.elasticjob.kernel.executor.error.handler;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.fixture.BarJobErrorHandlerFixture;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.fixture.DefaultJobErrorHandlerFixture;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.fixture.FooJobErrorHandlerFixture;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.infra.spi.exception.ServiceProviderNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Properties;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.sameInstance;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class JobErrorHandlerReloaderTest {
    
    @Mock
    private JobErrorHandler jobErrorHandler;
    
    @Test
    void assertInitialize() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            JobErrorHandler actual = jobErrorHandlerReloader.getJobErrorHandler();
            assertNotNull(actual);
            assertThat(actual.getType(), is("FOO"));
            assertTrue(actual instanceof FooJobErrorHandlerFixture);
        }
    }
    
    @Test
    void assertInitializeWithMultipleTypes() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO, BAR").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            JobErrorHandler actual = jobErrorHandlerReloader.getJobErrorHandler();
            assertTrue(actual instanceof CompositeJobErrorHandler);
            List<JobErrorHandler> actualHandlers = ((CompositeJobErrorHandler) actual).getHandlers();
            assertThat(actualHandlers.size(), is(2));
            assertTrue(actualHandlers.get(0) instanceof FooJobErrorHandlerFixture);
            assertTrue(actualHandlers.get(1) instanceof BarJobErrorHandlerFixture);
        }
    }
    
    @Test
    void assertInitializeWithoutType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            assertTrue(jobErrorHandlerReloader.getJobErrorHandler() instanceof DefaultJobErrorHandlerFixture);
        }
    }
    
    @Test
    void assertInitializeWithBlankType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType(" ").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            assertTrue(jobErrorHandlerReloader.getJobErrorHandler() instanceof DefaultJobErrorHandlerFixture);
        }
    }
    
    @Test
    void assertInitializeWithDuplicatedTypes() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO,BAR,foo").build();
        assertThrows(JobConfigurationException.class, () -> new JobErrorHandlerReloader(jobConfig));
    }
    
    @Test
    void assertReload() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            ReflectionUtils.setFieldValue(jobErrorHandlerReloader, "jobErrorHandler", jobErrorHandler);
            ReflectionUtils.setFieldValue(jobErrorHandlerReloader, "props", new Properties());
            JobConfiguration newJobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("BAR").build();
            jobErrorHandlerReloader.reloadIfNecessary(newJobConfig);
            verify(jobErrorHandler).close();
            JobErrorHandler actual = jobErrorHandlerReloader.getJobErrorHandler();
            assertThat(actual.getType(), is("BAR"));
            assertTrue(actual instanceof BarJobErrorHandlerFixture);
        }
    }
    
    @Test
    void assertReloadWithMultipleTypes() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            ReflectionUtils.setFieldValue(jobErrorHandlerReloader, "jobErrorHandler", jobErrorHandler);
            JobConfiguration newJobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO,BAR").build();
            jobErrorHandlerReloader.reloadIfNecessary(newJobConfig);
            verify(jobErrorHandler).close();
            JobErrorHandler actual = jobErrorHandlerReloader.getJobErrorHandler();
            assertTrue(actual instanceof CompositeJobErrorHandler);
            assertThat(actual.getType(), is("FOO,BAR"));
        }
    }
    
    @Test
    void assertReloadWhenOrderOfTypesChanged() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO,BAR").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            ReflectionUtils.setFieldValue(jobErrorHandlerReloader, "jobErrorHandler", jobErrorHandler);
            JobConfiguration newJobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("BAR,FOO").build();
            jobErrorHandlerReloader.reloadIfNecessary(newJobConfig);
            verify(jobErrorHandler).close();
            assertThat(jobErrorHandlerReloader.getJobErrorHandler().getType(), is("BAR,FOO"));
        }
    }
    
    @Test
    void assertReloadWhenPropsChanged() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO,BAR").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            JobErrorHandler expected = jobErrorHandlerReloader.getJobErrorHandler();
            JobConfiguration newJobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO,BAR").build();
            newJobConfig.getProps().setProperty("key", "value");
            jobErrorHandlerReloader.reloadIfNecessary(newJobConfig);
            JobErrorHandler actual = jobErrorHandlerReloader.getJobErrorHandler();
            assertThat(actual, not(sameInstance(expected)));
            assertThat(actual.getType(), is("FOO,BAR"));
        }
    }
    
    @Test
    void assertKeepOriginalJobErrorHandlerIfReloadFailed() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            ReflectionUtils.setFieldValue(jobErrorHandlerReloader, "jobErrorHandler", jobErrorHandler);
            JobConfiguration newJobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("BAR,NOT_EXISTED").build();
            assertThrows(ServiceProviderNotFoundException.class, () -> jobErrorHandlerReloader.reloadIfNecessary(newJobConfig));
            verify(jobErrorHandler, never()).close();
            assertThat(jobErrorHandlerReloader.getJobErrorHandler(), is(jobErrorHandler));
            assertThrows(ServiceProviderNotFoundException.class, () -> jobErrorHandlerReloader.reloadIfNecessary(newJobConfig));
        }
    }
    
    @Test
    void assertUnnecessaryToReload() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            JobErrorHandler expected = jobErrorHandlerReloader.getJobErrorHandler();
            jobErrorHandlerReloader.reloadIfNecessary(jobConfig);
            JobErrorHandler actual = jobErrorHandlerReloader.getJobErrorHandler();
            assertThat(actual, is(expected));
        }
    }
    
    @Test
    void assertUnnecessaryToReloadWithMultipleTypes() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO,BAR").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            JobErrorHandler expected = jobErrorHandlerReloader.getJobErrorHandler();
            jobErrorHandlerReloader.reloadIfNecessary(jobConfig);
            assertThat(jobErrorHandlerReloader.getJobErrorHandler(), sameInstance(expected));
            JobConfiguration sameJobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType(" FOO , BAR,").build();
            jobErrorHandlerReloader.reloadIfNecessary(sameJobConfig);
            assertThat(jobErrorHandlerReloader.getJobErrorHandler(), sameInstance(expected));
        }
    }
    
    @Test
    void assertUnnecessaryToReloadWithoutType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            JobErrorHandler expected = jobErrorHandlerReloader.getJobErrorHandler();
            assertThat(expected.getType(), is("DEFAULT"));
            jobErrorHandlerReloader.reloadIfNecessary(jobConfig);
            JobErrorHandler actual = jobErrorHandlerReloader.getJobErrorHandler();
            assertThat(actual, sameInstance(expected));
        }
    }
    
    @Test
    void assertShutdown() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).jobErrorHandlerType("FOO").build();
        try (JobErrorHandlerReloader jobErrorHandlerReloader = new JobErrorHandlerReloader(jobConfig)) {
            ReflectionUtils.setFieldValue(jobErrorHandlerReloader, "jobErrorHandler", jobErrorHandler);
            jobErrorHandlerReloader.close();
            verify(jobErrorHandler).close();
        }
    }
}
