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

package org.apache.shardingsphere.elasticjob.bootstrap.type;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.JobBootstrap;
import org.apache.shardingsphere.elasticjob.bootstrap.type.fixture.CountingSimpleJob;
import org.apache.shardingsphere.elasticjob.bootstrap.type.fixture.RecordingDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.bootstrap.type.fixture.RecordingElasticJobListener;
import org.apache.shardingsphere.elasticjob.bootstrap.type.fixture.SpiRecordingElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduler;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.infra.spi.exception.ServiceProviderNotFoundException;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Verifies that the bootstraps resolve job listener types to the listener instances passed in, and to the listeners loaded by SPI otherwise.
 */
class JobBootstrapListenerCandidatesTest {
    
    private final Collection<JobBootstrap> bootstraps = new LinkedList<>();
    
    private final Collection<String> partlyShutDownJobNames = new LinkedList<>();
    
    private final List<String> records = new CopyOnWriteArrayList<>();
    
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        regCenter = new MemoryRegistryCenter(new MemoryConfiguration("elasticjob-bootstrap-listener-candidates-" + System.nanoTime()));
        regCenter.init();
        SpiRecordingElasticJobListener.RECORDS.clear();
    }
    
    @AfterEach
    void tearDown() {
        bootstraps.forEach(JobBootstrap::shutdown);
        regCenter.close();
        // The listeners of these jobs are still registered, so their notify executors are only removed after the registry center is closed.
        partlyShutDownJobNames.forEach(JobRegistry.getInstance()::shutdown);
    }
    
    @Test
    void assertCandidateListenerIsCalledAroundExecutionOfJob() {
        CountingSimpleJob job = new CountingSimpleJob();
        OneOffJobBootstrap bootstrap = register(new OneOffJobBootstrap(regCenter, job, createJobConfiguration("candidate_job", false, "candidateListener"),
                Collections.singletonList(new RecordingElasticJobListener("candidateListener", records))));
        bootstrap.execute();
        awaitRecord("candidateListener:after:candidate_job");
        assertThat(records, contains("candidateListener:before:candidate_job", "candidateListener:after:candidate_job"));
        assertThat(job.getExecutedCount().get(), is(1));
    }
    
    @Test
    void assertCandidateListenerIsPreferredToSpiListenerOfTheSameType() {
        OneOffJobBootstrap bootstrap = register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("preferred_job", false, SpiRecordingElasticJobListener.TYPE),
                Collections.singletonList(new RecordingElasticJobListener(SpiRecordingElasticJobListener.TYPE, records))));
        bootstrap.execute();
        awaitRecord(SpiRecordingElasticJobListener.TYPE + ":after:preferred_job");
        assertThat(records, contains(SpiRecordingElasticJobListener.TYPE + ":before:preferred_job", SpiRecordingElasticJobListener.TYPE + ":after:preferred_job"));
        assertThat(SpiRecordingElasticJobListener.RECORDS, empty());
    }
    
    @Test
    void assertSpiListenerIsUsedWithoutCandidates() {
        OneOffJobBootstrap bootstrap = register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("spi_job", false, SpiRecordingElasticJobListener.TYPE)));
        bootstrap.execute();
        awaitSpiRecord("SPI_RECORDING:after:spi_job");
        assertThat(SpiRecordingElasticJobListener.RECORDS, contains("SPI_RECORDING:before:spi_job", "SPI_RECORDING:after:spi_job"));
    }
    
    @Test
    void assertSpiListenerIsUsedWhenNoCandidateMatches() {
        OneOffJobBootstrap bootstrap = register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("not_matched_job", false, SpiRecordingElasticJobListener.TYPE),
                Collections.singletonList(new RecordingElasticJobListener("otherListener", records))));
        bootstrap.execute();
        awaitSpiRecord("SPI_RECORDING:after:not_matched_job");
        assertThat(records, empty());
    }
    
    @Test
    void assertCandidateIsMatchedIgnoringCaseOfTypeAndByAlias() {
        RecordingElasticJobListener candidate = new RecordingElasticJobListener("mixedCaseListener", records);
        ScheduleJobBootstrap bootstrap = register(new ScheduleJobBootstrap(regCenter, new CountingSimpleJob(),
                createScheduleJobConfiguration("matched_job", "MIXEDCASELISTENER", "mixedCaseListener_alias"), Collections.singletonList(candidate)));
        assertThat(getJobListeners(bootstrap), contains(sameInstance(candidate), sameInstance(candidate)));
    }
    
    @Test
    void assertCandidatesOfScheduleJobBootstrapWithJobInstance() {
        RecordingElasticJobListener first = new RecordingElasticJobListener("firstListener", records);
        RecordingElasticJobListener second = new RecordingElasticJobListener("secondListener", records);
        ScheduleJobBootstrap bootstrap = register(new ScheduleJobBootstrap(regCenter, new CountingSimpleJob(),
                createScheduleJobConfiguration("schedule_instance_job", "secondListener", SpiRecordingElasticJobListener.TYPE, "firstListener"), Arrays.asList(first, second)));
        List<ElasticJobListener> actual = getJobListeners(bootstrap);
        assertThat(actual.size(), is(3));
        assertThat(actual.get(0), sameInstance(second));
        assertThat(actual.get(1), instanceOf(SpiRecordingElasticJobListener.class));
        assertThat(actual.get(2), sameInstance(first));
    }
    
    @Test
    void assertCandidatesOfScheduleJobBootstrapWithJobType() {
        RecordingElasticJobListener candidate = new RecordingElasticJobListener("typedListener", records);
        ScheduleJobBootstrap bootstrap =
                register(new ScheduleJobBootstrap(regCenter, "SCRIPT", createScheduleJobConfiguration("schedule_type_job", "typedListener"), Collections.singletonList(candidate)));
        assertThat(getJobListeners(bootstrap), contains(sameInstance(candidate)));
    }
    
    @Test
    void assertCandidatesOfOneOffJobBootstrapWithJobType() {
        RecordingElasticJobListener candidate = new RecordingElasticJobListener("typedListener", records);
        OneOffJobBootstrap bootstrap = register(new OneOffJobBootstrap(regCenter, "SCRIPT", createJobConfiguration("one_off_type_job", false, "typedListener"), Collections.singletonList(candidate)));
        assertThat(getJobListeners(bootstrap), contains(sameInstance(candidate)));
    }
    
    @Test
    void assertCandidatesOfOneOffJobBootstrapWithCronAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new OneOffJobBootstrap(regCenter, new CountingSimpleJob(),
                createScheduleJobConfiguration("one_off_cron_job", "typedListener"), Collections.singletonList(new RecordingElasticJobListener("typedListener", records))));
    }
    
    @Test
    void assertAmbiguousCandidates() {
        JobConfigurationException actual = assertThrows(JobConfigurationException.class, () -> new OneOffJobBootstrap(regCenter, new CountingSimpleJob(),
                createJobConfiguration("ambiguous_job", false, "dupListener"),
                Arrays.asList(new RecordingElasticJobListener("dupListener", records), new RecordingElasticJobListener("DUPLISTENER", records))));
        assertThat(actual.getMessage(), containsString("`dupListener`"));
        assertThat(actual.getMessage(), containsString("`ambiguous_job`"));
        assertThat(actual.getMessage(), containsString(RecordingElasticJobListener.class.getName()));
    }
    
    @Test
    void assertOnlyListenerTypesAreSavedInRegistryCenter() {
        register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("saved_job", false, "savedListener"),
                Collections.singletonList(new RecordingElasticJobListener("savedListener", records))));
        String actual = regCenter.get("/saved_job/config");
        assertThat(actual, containsString("savedListener"));
        assertThat(actual, not(containsString(RecordingElasticJobListener.class.getName())));
    }
    
    @Test
    void assertListenerTypesInRegistryCenterAreUsedWhenNotOverwrite() {
        RecordingElasticJobListener first = new RecordingElasticJobListener("firstListener", records);
        RecordingElasticJobListener second = new RecordingElasticJobListener("secondListener", records);
        new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("not_overwrite_job", false, "firstListener"), Arrays.asList(first, second)).shutdown();
        OneOffJobBootstrap actual =
                register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("not_overwrite_job", false, "secondListener"), Arrays.asList(first, second)));
        assertThat(getJobListeners(actual), contains(sameInstance(first)));
    }
    
    @Test
    void assertListenerTypesOfConfigurationAreUsedWhenOverwrite() {
        RecordingElasticJobListener first = new RecordingElasticJobListener("firstListener", records);
        RecordingElasticJobListener second = new RecordingElasticJobListener("secondListener", records);
        new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("overwrite_job", false, "firstListener"), Arrays.asList(first, second)).shutdown();
        OneOffJobBootstrap actual = register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("overwrite_job", true, "secondListener"), Arrays.asList(first, second)));
        assertThat(getJobListeners(actual), contains(sameInstance(second)));
    }
    
    @Test
    void assertListenerTypeInRegistryCenterWithoutCandidateAndSpiIsRejected() {
        new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("removed_job", false, "removedListener"),
                Collections.singletonList(new RecordingElasticJobListener("removedListener", records))).shutdown();
        assertThrows(ServiceProviderNotFoundException.class, () -> new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("removed_job", false, "removedListener")));
    }
    
    @Test
    void assertDistributeOnceCandidateIsGivenGuaranteeService() throws ReflectiveOperationException {
        RecordingDistributeOnceElasticJobListener candidate = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
        OneOffJobBootstrap bootstrap = register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("distribute_job", false, "distributeListener"),
                Collections.singletonList(candidate)));
        assertThat(getJobListeners(bootstrap), contains(sameInstance(candidate)));
        assertThat(getGuaranteeService(candidate), notNullValue());
    }
    
    @Test
    void assertDistributeOnceCandidateCannotServeTwoJobs() {
        RecordingDistributeOnceElasticJobListener candidate = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
        register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("shared_job_a", false, "distributeListener"), Collections.singletonList(candidate)));
        JobConfigurationException actual = assertThrows(JobConfigurationException.class,
                () -> new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("shared_job_b", false, "distributeListener"), Collections.singletonList(candidate)));
        assertThat(actual.getMessage(), containsString("`shared_job_a`"));
        assertThat(actual.getMessage(), containsString("`shared_job_b`"));
        assertThat(actual.getMessage(), containsString("`prototype`"));
    }
    
    @Test
    void assertDistributeOnceCandidateCanServeAnotherJobAfterShutdown() {
        RecordingDistributeOnceElasticJobListener candidate = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
        new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("released_job_a", false, "distributeListener"), Collections.singletonList(candidate)).shutdown();
        assertDoesNotThrow(() -> register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("released_job_b", false, "distributeListener"),
                Collections.singletonList(candidate))));
    }
    
    @Test
    void assertDistributeOnceCandidateCanServeAnotherJobAfterTheJobIsRemoved() {
        RecordingDistributeOnceElasticJobListener candidate = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
        register(new ScheduleJobBootstrap(regCenter, new CountingSimpleJob(), createScheduleJobConfiguration("removed_job_a", "distributeListener"), Collections.singletonList(candidate))).schedule();
        // Removing the data of the job shuts its instances down, like removeJobConfiguration of the lifecycle API.
        regCenter.remove("/removed_job_a");
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).ignoreExceptions().until(() -> null != register(
                new ScheduleJobBootstrap(regCenter, new CountingSimpleJob(), createScheduleJobConfiguration("removed_job_b", "distributeListener"), Collections.singletonList(candidate))));
    }
    
    @Test
    void assertDistributeOnceCandidateIsReleasedWhenBootstrapCannotBeCreated() {
        RecordingDistributeOnceElasticJobListener candidate = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
        assertThrows(ServiceProviderNotFoundException.class, () -> new OneOffJobBootstrap(regCenter, new CountingSimpleJob(),
                createJobConfigurationWithUnknownErrorHandler("not_created_job_a", false), Collections.singletonList(candidate)));
        assertDoesNotThrow(() -> register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("not_created_job_b", false, "distributeListener"),
                Collections.singletonList(candidate))));
    }
    
    @Test
    void assertDistributeOnceCandidateStaysBoundWhenAnotherBootstrapOfItsJobCannotBeCreated() {
        RecordingDistributeOnceElasticJobListener candidate = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
        register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("running_job", false, "distributeListener"), Collections.singletonList(candidate)));
        assertThrows(ServiceProviderNotFoundException.class,
                () -> new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfigurationWithUnknownErrorHandler("running_job", true), Collections.singletonList(candidate)));
        assertThrows(JobConfigurationException.class,
                () -> new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("other_job", false, "distributeListener"), Collections.singletonList(candidate)));
    }
    
    @Test
    void assertDistributeOnceCandidateIsReleasedWhenShutdownFails() {
        RecordingDistributeOnceElasticJobListener candidate = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
        AtomicBoolean broken = new AtomicBoolean();
        OneOffJobBootstrap bootstrap = new OneOffJobBootstrap(createBreakableRegistryCenter(broken), new CountingSimpleJob(),
                createJobConfiguration("broken_shutdown_job_a", false, "distributeListener"), Collections.singletonList(candidate));
        broken.set(true);
        assertThrows(IllegalStateException.class, bootstrap::shutdown);
        partlyShutDownJobNames.add("broken_shutdown_job_a");
        broken.set(false);
        assertDoesNotThrow(() -> register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("broken_shutdown_job_b", false, "distributeListener"),
                Collections.singletonList(candidate))));
    }
    
    @Test
    void assertDistributeOnceCandidateIsReleasedWhenTheRegistryCenterFailsWhileTheJobIsRemoved() {
        RecordingDistributeOnceElasticJobListener candidate = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
        AtomicBoolean broken = new AtomicBoolean();
        new OneOffJobBootstrap(createBreakableRegistryCenter(broken), new CountingSimpleJob(), createJobConfiguration("broken_removal_job_a", false, "distributeListener"),
                Collections.singletonList(candidate));
        broken.set(true);
        // The registry shuts the scheduler down like this when the instance of the job is removed.
        assertThrows(IllegalStateException.class, () -> JobRegistry.getInstance().shutdown("broken_removal_job_a"));
        partlyShutDownJobNames.add("broken_removal_job_a");
        broken.set(false);
        assertDoesNotThrow(() -> register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("broken_removal_job_b", false, "distributeListener"),
                Collections.singletonList(candidate))));
    }
    
    @Test
    void assertDistributeOnceCandidatesOfEachJob() throws ReflectiveOperationException {
        RecordingDistributeOnceElasticJobListener first = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
        RecordingDistributeOnceElasticJobListener second = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
        register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("each_job_a", false, "distributeListener"), Collections.singletonList(first)));
        register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("each_job_b", false, "distributeListener"), Collections.singletonList(second)));
        assertThat(getGuaranteeService(first), notNullValue());
        assertThat(getGuaranteeService(second), notNullValue());
        assertThat(getGuaranteeService(first), not(sameInstance(getGuaranteeService(second))));
    }
    
    @Test
    void assertPlainCandidateCanBeSharedByJobs() {
        RecordingElasticJobListener candidate = new RecordingElasticJobListener("sharedListener", records);
        OneOffJobBootstrap first =
                register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("plain_job_a", false, "sharedListener"), Collections.singletonList(candidate)));
        OneOffJobBootstrap second =
                register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("plain_job_b", false, "sharedListener"), Collections.singletonList(candidate)));
        first.execute();
        second.execute();
        awaitRecord("sharedListener:after:plain_job_a");
        awaitRecord("sharedListener:after:plain_job_b");
        assertThat(records, hasItems("sharedListener:before:plain_job_a", "sharedListener:before:plain_job_b"));
    }
    
    private JobConfiguration createJobConfigurationWithUnknownErrorHandler(final String jobName, final boolean overwrite) {
        return JobConfiguration.newBuilder(jobName, 1).overwrite(overwrite).jobErrorHandlerType("NOT_EXISTING").jobListenerTypes("distributeListener").build();
    }
    
    private CoordinatorRegistryCenter createBreakableRegistryCenter(final AtomicBoolean broken) {
        return (CoordinatorRegistryCenter) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CoordinatorRegistryCenter.class}, (proxy, method, args) -> {
            if (broken.get() && method.getDeclaringClass() != Object.class) {
                throw new IllegalStateException("The registry center is broken.");
            }
            try {
                return method.invoke(regCenter, args);
            } catch (final InvocationTargetException ex) {
                throw ex.getTargetException();
            }
        });
    }
    
    private <T extends JobBootstrap> T register(final T bootstrap) {
        bootstraps.add(bootstrap);
        return bootstrap;
    }
    
    private JobConfiguration createJobConfiguration(final String jobName, final boolean overwrite, final String... jobListenerTypes) {
        return JobConfiguration.newBuilder(jobName, 1).overwrite(overwrite).jobListenerTypes(jobListenerTypes).build();
    }
    
    private JobConfiguration createScheduleJobConfiguration(final String jobName, final String... jobListenerTypes) {
        return JobConfiguration.newBuilder(jobName, 1).cron("0 0 0 1 1 ? 2099").jobListenerTypes(jobListenerTypes).build();
    }
    
    private Object getGuaranteeService(final AbstractDistributeOnceElasticJobListener listener) throws ReflectiveOperationException {
        Field field = AbstractDistributeOnceElasticJobListener.class.getDeclaredField("guaranteeService");
        field.setAccessible(true);
        return field.get(listener);
    }
    
    @SuppressWarnings("unchecked")
    private List<ElasticJobListener> getJobListeners(final JobBootstrap bootstrap) {
        JobScheduler jobScheduler = (JobScheduler) ReflectionUtils.getFieldValue(bootstrap, "jobScheduler");
        return new ArrayList<>((Collection<ElasticJobListener>) ReflectionUtils.getFieldValue(jobScheduler, "jobListeners"));
    }
    
    private void awaitRecord(final String expected) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> records.contains(expected));
    }
    
    private void awaitSpiRecord(final String expected) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> SpiRecordingElasticJobListener.RECORDS.contains(expected));
    }
}
