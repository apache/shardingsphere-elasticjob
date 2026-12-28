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
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.guarantee.GuaranteeService;
import org.apache.shardingsphere.elasticjob.kernel.internal.setup.SetUpFacade;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.TestDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.SchedulerException;
import org.quartz.impl.SchedulerRepository;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;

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
        assertThrows(IllegalArgumentException.class, () -> new JobScheduler(regCenter, fooJob, jobConfig));
    }
    
    @Test
    void assertNewInstanceRegistersLabelOfJobConfiguration() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("label_job", 1).label("gray").build();
        lenient().when(regCenter.get("/label_job/config")).thenReturn(YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, jobConfig);
        try {
            assertThat(JobRegistry.getInstance().getCurrentLabel("label_job"), is("gray"));
        } finally {
            jobScheduler.shutdown();
        }
        assertThat(JobRegistry.getInstance().getCurrentLabel("label_job"), is(""));
    }
    
    @Test
    void assertNewInstanceRegistersLabelOfJobConfigurationInRegistryCenter() {
        stubStoredJobConfiguration(JobConfiguration.newBuilder("stored_label_job", 1).label("gray").build());
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, JobConfiguration.newBuilder("stored_label_job", 1).label("blue").build());
        try {
            assertThat(JobRegistry.getInstance().getCurrentLabel("stored_label_job"), is("gray"));
        } finally {
            jobScheduler.shutdown();
        }
    }
    
    // A restoration which the shutdown stopped waiting for waits for this before it removes what it has written late.
    @Test
    void assertShutdownTellsThatItIsFinished() {
        stubJobConfiguration("finished_job");
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("finished_job"));
        SetUpFacade setUpFacade = spy((SetUpFacade) ReflectionUtils.getFieldValue(jobScheduler, "setUpFacade"));
        ReflectionUtils.setFieldValue(jobScheduler, "setUpFacade", setUpFacade);
        jobScheduler.shutdown();
        InOrder inOrder = inOrder(setUpFacade);
        inOrder.verify(setUpFacade).stopRestoration();
        inOrder.verify(setUpFacade).tearDown();
        inOrder.verify(setUpFacade).shutdownFinished();
    }
    
    // A restoration which the shutdown did not wait for may still write the nodes of the instance, so they are not removed before it has ended.
    @Test
    void assertRemoveWaitsForRestorationBeforeItRemovesTheJobData() {
        stubJobConfiguration("removed_job");
        lenient().when(regCenter.isExisted("/")).thenReturn(true);
        lenient().when(regCenter.isExisted("/removed_job/systemTime/current")).thenReturn(true);
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("removed_job"));
        SetUpFacade setUpFacade = spy((SetUpFacade) ReflectionUtils.getFieldValue(jobScheduler, "setUpFacade"));
        ReflectionUtils.setFieldValue(jobScheduler, "setUpFacade", setUpFacade);
        doReturn(true).doReturn(true).doReturn(false).when(setUpFacade).isRestoring();
        jobScheduler.remove();
        InOrder inOrder = inOrder(setUpFacade, regCenter);
        inOrder.verify(setUpFacade, times(3)).isRestoring();
        inOrder.verify(regCenter).remove("/removed_job");
    }
    
    // remove() does not wait longer than the job is configured to, or it would not return while the registry center hangs.
    @Test
    @Timeout(30)
    void assertRemoveStopsWaitingForRestorationAfterMaxWait() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("abandoned_job", 1).jobListenerTypes("DISTRIBUTE").maxWaitMillis(100L).build();
        stubStoredJobConfiguration(jobConfig);
        lenient().when(regCenter.isExisted("/")).thenReturn(true);
        lenient().when(regCenter.isExisted("/abandoned_job/systemTime/current")).thenReturn(true);
        JobScheduler jobScheduler = new JobScheduler(regCenter, fooJob, jobConfig);
        SetUpFacade setUpFacade = spy((SetUpFacade) ReflectionUtils.getFieldValue(jobScheduler, "setUpFacade"));
        ReflectionUtils.setFieldValue(jobScheduler, "setUpFacade", setUpFacade);
        doReturn(true).when(setUpFacade).isRestoring();
        jobScheduler.remove();
        inOrder(regCenter).verify(regCenter).remove("/abandoned_job");
    }
    
    @Test
    void assertKeepListenersBoundByNewSchedulerWhenOldSchedulerIsShutDown() {
        stubJobConfiguration("shutdown_job");
        stubJobConfiguration("other_shutdown_job");
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        AtomicBoolean boundByNewScheduler = new AtomicBoolean();
        // The old scheduler releases the listener when its Quartz scheduler shuts down. Then it removes the job from the job registry, which evicts the cache
        // of the registry center. In that call, a new scheduler of the same job binds the listener as its constructor does, and the old scheduler releases
        // the listener once more afterwards.
        // The stub is set up before the old scheduler is created, as the scheduler calls the registry center from its own threads, and a stub set up while
        // another thread calls the mock can be lost, so the eviction would not bind the listener.
        doAnswer(invocation -> {
            if (boundByNewScheduler.compareAndSet(false, true)) {
                DistributeOnceListenerBinder.bind("shutdown_job", Collections.<ElasticJobListener>singletonList(listener), new GuaranteeService(regCenter, "shutdown_job"));
            }
            return null;
        }).when(regCenter).evictCacheData("/shutdown_job");
        JobScheduler oldScheduler = new JobScheduler(regCenter, fooJob, createJobConfiguration("shutdown_job"), Collections.singletonList(listener));
        try {
            oldScheduler.shutdown();
            JobConfigurationException actual = assertThrows(JobConfigurationException.class,
                    () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("other_shutdown_job"), Collections.singletonList(listener)));
            assertThat(actual.getMessage().contains("is bound to job `shutdown_job`"), is(true));
        } finally {
            DistributeOnceListenerBinder.release("shutdown_job", Collections.singletonList(listener));
        }
    }
    
    @Test
    void assertNotReleaseListenersAgainWhenShuttingDownSchedulerOfFailedConstruction() throws SchedulerException {
        stubJobConfiguration("leak_job");
        stubJobConfiguration("other_leak_job");
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        // The construction fails after its Quartz scheduler is created and registered, and before the job is registered in the registry center.
        doThrow(new IllegalStateException("Registry center is unavailable.")).when(regCenter).addCacheData("/leak_job");
        assertThrows(IllegalStateException.class, () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("leak_job"), Collections.singletonList(listener)));
        // A new scheduler of the same job binds the listener after the failed construction released it.
        DistributeOnceListenerBinder.bind("leak_job", Collections.<ElasticJobListener>singletonList(listener), new GuaranteeService(regCenter, "leak_job"));
        try {
            // The Quartz scheduler of the failed construction stays registered, and it releases the listeners of its job when it shuts down.
            SchedulerRepository.getInstance().lookup("leak_job").shutdown();
            JobConfigurationException actual = assertThrows(JobConfigurationException.class,
                    () -> new JobScheduler(regCenter, fooJob, createJobConfiguration("other_leak_job"), Collections.singletonList(listener)));
            assertThat(actual.getMessage().contains("is bound to job `leak_job`"), is(true));
        } finally {
            DistributeOnceListenerBinder.release("leak_job", Collections.singletonList(listener));
        }
    }
    
    private JobConfiguration createJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).jobListenerTypes("DISTRIBUTE").build();
    }
    
    // A job scheduler loads the job configuration from the registry center, which the mock does not keep.
    private void stubJobConfiguration(final String jobName) {
        lenient().when(regCenter.get("/" + jobName + "/config")).thenReturn(YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(createJobConfiguration(jobName))));
    }
    
    // A job configuration which is saved in the registry center is kept by the job scheduler instead of the one it is created with, unless that one overwrites it.
    private void stubStoredJobConfiguration(final JobConfiguration storedJobConfig) {
        String configPath = "/" + storedJobConfig.getJobName() + "/config";
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(storedJobConfig));
        lenient().when(regCenter.isExisted(configPath)).thenReturn(true);
        lenient().when(regCenter.getDirectly(configPath)).thenReturn(yaml);
        lenient().when(regCenter.get(configPath)).thenReturn(yaml);
    }
}
