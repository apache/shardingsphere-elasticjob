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

package org.apache.shardingsphere.elasticjob.kernel.internal.dependency;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DependencyServiceTest {
    
    private static final String UPSTREAM_COMPLETED = "/upstream_job/dependency/completed/0";
    
    private static final String DOWNSTREAM_TRIGGER = "/downstream_job/dependency/trigger";
    
    private static final String DOWNSTREAM_CONSUMED = "/downstream_job/dependency/consumed/0/upstream_job";
    
    private final Map<String, String> registry = new ConcurrentHashMap<>();
    
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        regCenter = mock(CoordinatorRegistryCenter.class);
        when(regCenter.get(anyString())).thenAnswer(invocation -> registry.get(invocation.getArgument(0)));
        when(regCenter.getDirectly(anyString())).thenAnswer(invocation -> registry.get(invocation.getArgument(0)));
        when(regCenter.isExisted(anyString())).thenAnswer(invocation -> isExisted(invocation.getArgument(0)));
        when(regCenter.getChildrenKeys(anyString())).thenAnswer(invocation -> getChildrenKeys(invocation.getArgument(0)));
        when(regCenter.compareAndSet(anyString(), any(), anyString()))
                .thenAnswer(invocation -> compareAndSet(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));
        doAnswer(invocation -> {
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(regCenter).persist(anyString(), anyString());
        doAnswer(invocation -> {
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(regCenter).update(anyString(), anyString());
        doAnswer(invocation -> {
            String path = invocation.getArgument(0);
            registry.keySet().removeIf(each -> each.equals(path) || each.startsWith(path + "/"));
            return null;
        }).when(regCenter).remove(anyString());
    }
    
    private boolean isExisted(final String path) {
        return registry.keySet().stream().anyMatch(each -> each.equals(path) || each.startsWith(path + "/"));
    }
    
    private List<String> getChildrenKeys(final String path) {
        String prefix = "/".equals(path) ? "/" : path + "/";
        return registry.keySet().stream().filter(each -> each.startsWith(prefix)).map(each -> each.substring(prefix.length()).split("/")[0])
                .distinct().collect(Collectors.toList());
    }
    
    private synchronized boolean compareAndSet(final String key, final String expectedValue, final String value) {
        if (!Objects.equals(expectedValue, registry.get(key))) {
            return false;
        }
        registry.put(key, value);
        return true;
    }
    
    // The conditional writes to the path are refused for the given number of calls, as a registry center which drops them does.
    private void refuseNextWrites(final String path, final int count) {
        AtomicInteger refusals = new AtomicInteger(count);
        doAnswer(invocation -> refusals.getAndDecrement() <= 0 && compareAndSet(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)))
                .when(regCenter).compareAndSet(eq(path), any(), anyString());
    }
    
    private void persistConfig(final JobConfiguration jobConfig) {
        registry.put(new JobNodePath(jobConfig.getJobName()).getConfigNodePath(), YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
    }
    
    // Registers the downstream job with the upstream jobs, as its dependency listeners do.
    private void addDownstream(final DependencyService downstream, final String... upstreamJobNames) {
        downstream.registerAsDownstream(Arrays.asList(upstreamJobNames));
    }
    
    // The checks whether the job is set up succeed for the given number of calls, and fail after them, as a registry center which fails the read after a write does.
    private void failSetUpCheckAfter(final String jobName, final int successfulChecks) {
        String configPath = new JobNodePath(jobName).getConfigNodePath();
        AtomicInteger checks = new AtomicInteger();
        doAnswer(invocation -> {
            if (checks.incrementAndGet() > successfulChecks) {
                throw new JobSystemException("Cannot check whether job '%s' is set up.", jobName);
            }
            return isExisted(configPath);
        }).when(regCenter).isExisted(configPath);
    }
    
    // The next reads of the path fail, as a registry center which fails to read a node does.
    private void failNextReads(final String path, final int count) {
        AtomicInteger reads = new AtomicInteger(count);
        doAnswer(invocation -> {
            if (reads.getAndDecrement() > 0) {
                throw new JobSystemException("Cannot read '%s'.", path);
            }
            return registry.get(path);
        }).when(regCenter).getDirectly(path);
    }
    
    @Test
    void assertJobModeIsReadyOnlyWhenEveryShardingItemOfUpstreamCompletesRound() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 2).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        upstream.registerItemSucceeded(0);
        assertTrue(downstream.retainReadyShardingItems(Collections.singletonList(0)).isEmpty());
        upstream.registerItemSucceeded(1);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
        downstream.registerItemSucceeded(0);
        assertFalse(downstream.hasReadyShardingItem());
        upstream.registerItemSucceeded(0);
        assertTrue(downstream.retainReadyShardingItems(Collections.singletonList(0)).isEmpty());
        upstream.registerItemSucceeded(1);
        assertTrue(downstream.hasReadyShardingItem());
    }
    
    @Test
    void assertItemModeIsReadyPerSameIndexShardingItemOfUpstream() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 2).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 2).dependsOn("upstream_job").dependencyMode(JobDependencyMode.ITEM).build());
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        upstream.registerItemSucceeded(1);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Arrays.asList(0, 1))), is(Collections.singletonList(1)));
        downstream.registerItemSucceeded(1);
        upstream.registerItemSucceeded(0);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Arrays.asList(0, 1))), is(Collections.singletonList(0)));
    }
    
    @Test
    void assertFailedItemIsReadyAgainForTheSameRound() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        upstream.registerItemSucceeded(0);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
    }
    
    @Test
    void assertCompletedRoundIsCountedWithoutDownstreamJobs() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        upstream.registerItemSucceeded(0);
        // The round is counted whether or not the job has downstream jobs, so a downstream job registered later does not miss it.
        assertThat(registry.get(UPSTREAM_COMPLETED), is("1"));
        addDownstream(new DependencyService(regCenter, "downstream_job"), "upstream_job");
        upstream.registerItemSucceeded(0);
        assertThat(registry.get(UPSTREAM_COMPLETED), is("2"));
        assertThat(registry.get(DOWNSTREAM_TRIGGER), is("2"));
    }
    
    @Test
    void assertCompletedRoundRefusedByRegistryCenterIsCountedByNextCompletion() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        addDownstream(new DependencyService(regCenter, "downstream_job"), "upstream_job");
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        // Each write is attempted three times, so the first completion fails as a whole, and the downstream job is not notified of it.
        refuseNextWrites(UPSTREAM_COMPLETED, 3);
        assertThrows(JobSystemException.class, () -> upstream.registerItemSucceeded(0));
        assertFalse(registry.containsKey(UPSTREAM_COMPLETED));
        assertFalse(registry.containsKey(DOWNSTREAM_TRIGGER));
        // The second completion counts the round which the first one could not write, so the count is not one round behind.
        upstream.registerItemSucceeded(0);
        assertThat(registry.get(UPSTREAM_COMPLETED), is("2"));
        assertThat(registry.get(DOWNSTREAM_TRIGGER), is("2"));
    }
    
    @Test
    void assertConcurrentCompletionIsNotLost() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        addDownstream(new DependencyService(regCenter, "downstream_job"), "upstream_job");
        AtomicInteger writes = new AtomicInteger();
        doAnswer(invocation -> {
            if (1 == writes.incrementAndGet()) {
                // Another execution counts its round first, so the write of this one is refused.
                registry.put(UPSTREAM_COMPLETED, "1");
            }
            return compareAndSet(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2));
        }).when(regCenter).compareAndSet(eq(UPSTREAM_COMPLETED), any(), anyString());
        new DependencyService(regCenter, "upstream_job").registerItemSucceeded(0);
        // Both rounds are counted, as a write made on the count read before the other execution would have lost one.
        assertThat(registry.get(UPSTREAM_COMPLETED), is("2"));
        assertThat(registry.get(DOWNSTREAM_TRIGGER), is("2"));
    }
    
    @Test
    void assertDroppedTriggerIsWrittenAgain() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        addDownstream(new DependencyService(regCenter, "downstream_job"), "upstream_job");
        // The first write of the trigger is dropped without an error, so it is read back and written again.
        doNothing().doAnswer(invocation -> {
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(regCenter).persist(eq(DOWNSTREAM_TRIGGER), anyString());
        new DependencyService(regCenter, "upstream_job").registerItemSucceeded(0);
        assertThat(registry.get(DOWNSTREAM_TRIGGER), is("1"));
    }
    
    @Test
    void assertTriggerWhichCannotBeWrittenFailsCompletion() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        addDownstream(new DependencyService(regCenter, "downstream_job"), "upstream_job");
        doNothing().when(regCenter).persist(eq(DOWNSTREAM_TRIGGER), anyString());
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        assertThrows(JobSystemException.class, () -> upstream.registerItemSucceeded(0));
        // The round is counted, and the next completion notifies the downstream job again.
        assertThat(registry.get(UPSTREAM_COMPLETED), is("1"));
        doAnswer(invocation -> {
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(regCenter).persist(eq(DOWNSTREAM_TRIGGER), anyString());
        upstream.registerItemSucceeded(0);
        assertThat(registry.get(UPSTREAM_COMPLETED), is("2"));
        assertThat(registry.get(DOWNSTREAM_TRIGGER), is("2"));
    }
    
    @Test
    void assertCompletedRoundWhileRegistryCenterIsUnavailableIsCountedByNextCompletion() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        addDownstream(new DependencyService(regCenter, "downstream_job"), "upstream_job");
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        upstream.registerItemSucceeded(0);
        JobRegistry.getInstance().markRegistryCenterUnavailable("upstream_job");
        try {
            // The count is not read as missing, which would count the round from zero, so the completion fails.
            assertThrows(JobSystemException.class, () -> upstream.registerItemSucceeded(0));
        } finally {
            JobRegistry.getInstance().markRegistryCenterReconnected("upstream_job");
        }
        assertThat(registry.get(UPSTREAM_COMPLETED), is("1"));
        upstream.registerItemSucceeded(0);
        // The round which could not be counted is added to this completion.
        assertThat(registry.get(UPSTREAM_COMPLETED), is("3"));
        assertThat(registry.get(DOWNSTREAM_TRIGGER), is("3"));
    }
    
    @Test
    void assertReadyShardingItemsCannotBeReadWhileRegistryCenterIsUnavailable() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        new DependencyService(regCenter, "upstream_job").registerItemSucceeded(0);
        JobRegistry.getInstance().markRegistryCenterUnavailable("downstream_job");
        try {
            assertThrows(JobSystemException.class, downstream::hasReadyShardingItem);
        } finally {
            JobRegistry.getInstance().markRegistryCenterReconnected("downstream_job");
        }
        assertTrue(downstream.hasReadyShardingItem());
    }
    
    @Test
    void assertTriggerWrittenToRemovedJobDoesNotRecreateItsRoot() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        addDownstream(new DependencyService(regCenter, "downstream_job"), "upstream_job");
        // The downstream job is removed after it is found, so writing its trigger creates its root node, which is removed again as the job is not set up.
        doAnswer(invocation -> {
            registry.keySet().removeIf(each -> each.startsWith("/downstream_job/") || each.equals("/downstream_job"));
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(regCenter).persist(eq(DOWNSTREAM_TRIGGER), anyString());
        new DependencyService(regCenter, "upstream_job").registerItemSucceeded(0);
        assertTrue(registry.keySet().stream().noneMatch(each -> each.startsWith("/downstream_job")));
    }
    
    @Test
    void assertRootNodeWhichWriteCreatedIsRemovedWhenCheckAfterWriteFails() {
        // The job is not set up, so the count written to it creates its root node. Only the check before the write succeeds, and the root node is still removed.
        failSetUpCheckAfter("upstream_job", 1);
        new DependencyService(regCenter, "upstream_job").registerItemSucceeded(0);
        assertTrue(registry.keySet().stream().noneMatch(each -> each.startsWith("/upstream_job")));
    }
    
    @Test
    void assertRootNodeOfJobSetUpIsKeptWhenCheckAfterWriteFails() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        // The job was set up before the write, so a check which cannot be made after the write does not remove its root node.
        failSetUpCheckAfter("upstream_job", 1);
        new DependencyService(regCenter, "upstream_job").registerItemSucceeded(0);
        assertThat(registry.get(UPSTREAM_COMPLETED), is("1"));
        assertTrue(registry.containsKey(new JobNodePath("upstream_job").getConfigNodePath()));
    }
    
    @Test
    void assertDownstreamMarkerIsKeptWhenItsConfigurationCannotBeRead() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        addDownstream(new DependencyService(regCenter, "downstream_job"), "upstream_job");
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        failNextReads(new JobNodePath("downstream_job").getConfigNodePath(), 1);
        assertThrows(JobSystemException.class, () -> upstream.registerItemSucceeded(0));
        // The failed read does not unregister the downstream job, so the next completion still notifies it.
        assertTrue(registry.containsKey(new JobNodePath("upstream_job").getFullPath(DependencyNode.getDownstreamNode("downstream_job"))));
        upstream.registerItemSucceeded(0);
        assertThat(registry.get(DOWNSTREAM_TRIGGER), is("2"));
    }
    
    @Test
    void assertConsumedRoundRefusedByRegistryCenterIsWrittenAgain() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        upstream.registerItemSucceeded(0);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
        // The first write is refused, and written again, so the round is consumed.
        refuseNextWrites(DOWNSTREAM_CONSUMED, 1);
        downstream.registerItemSucceeded(0);
        assertTrue(registry.get(DOWNSTREAM_CONSUMED).endsWith(":1"));
        assertFalse(downstream.hasReadyShardingItem());
    }
    
    @Test
    void assertConsumedRoundWhichCannotBeWrittenIsReadyAgain() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        upstream.registerItemSucceeded(0);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
        refuseNextWrites(DOWNSTREAM_CONSUMED, 3);
        assertThrows(JobSystemException.class, () -> downstream.registerItemSucceeded(0));
        // The round is not consumed, so the sharding item is ready for it again at the next trigger.
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
    }
    
    @Test
    void assertRoundsAreConsumedPerUpstreamJob() {
        persistConfig(JobConfiguration.newBuilder("upstream_a", 1).build());
        persistConfig(JobConfiguration.newBuilder("upstream_b", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_a", "upstream_b").build());
        DependencyService upstreamA = new DependencyService(regCenter, "upstream_a");
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_a", "upstream_b");
        upstreamA.registerItemSucceeded(0);
        assertTrue(downstream.retainReadyShardingItems(Collections.singletonList(0)).isEmpty());
        DependencyService upstreamB = new DependencyService(regCenter, "upstream_b");
        upstreamB.registerItemSucceeded(0);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
        downstream.registerItemSucceeded(0);
        // Upstream A has completed a round since, but upstream B has not, so the sharding item is not ready for upstream A's round alone.
        upstreamA.registerItemSucceeded(0);
        assertTrue(downstream.retainReadyShardingItems(Collections.singletonList(0)).isEmpty());
        upstreamB.registerItemSucceeded(0);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
    }
    
    @Test
    void assertUpstreamJobNamesAreAbsentWhileConfigurationCannotBeRead() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        assertThat(new ArrayList<>(downstream.loadUpstreamJobNames().get()), is(Collections.singletonList("upstream_job")));
        String configPath = new JobNodePath("downstream_job").getConfigNodePath();
        String config = registry.remove(configPath);
        // A registry center which is disconnected reads the configuration as missing, so the upstream jobs are absent rather than empty.
        assertFalse(downstream.loadUpstreamJobNames().isPresent());
        registry.put(configPath, config);
        assertThat(new ArrayList<>(downstream.loadUpstreamJobNames().get()), is(Collections.singletonList("upstream_job")));
    }
    
    @Test
    void assertNoRoundIsReadyWhileUpstreamHasNeverCompleted() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        assertFalse(downstream.hasReadyShardingItem());
    }
    
    @Test
    void assertUpstreamNotStartedIsNotReady() {
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        assertFalse(downstream.hasReadyShardingItem());
        assertTrue(downstream.retainReadyShardingItems(Collections.singletonList(0)).isEmpty());
    }
    
    @Test
    void assertNotDependentJobRetainsNothing() {
        persistConfig(JobConfiguration.newBuilder("single_job", 1).cron("0/1 * * * * ?").build());
        assertTrue(new DependencyService(regCenter, "single_job").retainReadyShardingItems(Collections.singletonList(0)).isEmpty());
    }
    
    @Test
    void assertUnregisterRemovesDownstreamFromUpstream() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        // A dependent job is registered only once it is set up, so its configuration is stored first.
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        assertNotNull(registry.get("/upstream_job/dependency/downstreams/downstream_job"));
        downstream.unregisterFromUpstreamJobs(Collections.singletonList("upstream_job"));
        assertNull(registry.get("/upstream_job/dependency/downstreams/downstream_job"));
    }
    
    @Test
    void assertValidateAcceptsUpstreamJobNotStartedYet() {
        JobConfiguration candidate = JobConfiguration.newBuilder("downstream_job", 2).dependsOn("upstream_job").dependencyMode(JobDependencyMode.ITEM).build();
        DependencyService.validate(regCenter, candidate);
    }
    
    @Test
    void assertValidateRejectsCircularDependency() {
        persistConfig(JobConfiguration.newBuilder("job_a", 1).dependsOn("job_b").build());
        JobConfiguration candidate = JobConfiguration.newBuilder("job_b", 1).dependsOn("job_a").build();
        assertThrows(JobConfigurationException.class, () -> DependencyService.validate(regCenter, candidate));
    }
    
    @Test
    void assertValidateRejectsItemModeWithDifferentShardingTotalCount() {
        persistConfig(JobConfiguration.newBuilder("job_a", 2).build());
        JobConfiguration candidate = JobConfiguration.newBuilder("job_b", 3).dependsOn("job_a").dependencyMode(JobDependencyMode.ITEM).build();
        assertThrows(JobConfigurationException.class, () -> DependencyService.validate(regCenter, candidate));
    }
    
    @Test
    void assertValidateAcceptsJobModeWithDifferentShardingTotalCount() {
        persistConfig(JobConfiguration.newBuilder("job_a", 2).build());
        DependencyService.validate(regCenter, JobConfiguration.newBuilder("job_b", 3).dependsOn("job_a").build());
    }
    
    @Test
    void assertValidateRejectsUpstreamJobChangedAgainstItemModeDownstreamJob() {
        persistConfig(JobConfiguration.newBuilder("job_a", 2).build());
        persistConfig(JobConfiguration.newBuilder("job_b", 2).dependsOn("job_a").dependencyMode(JobDependencyMode.ITEM).build());
        addDownstream(new DependencyService(regCenter, "job_b"), "job_a");
        JobConfiguration candidate = JobConfiguration.newBuilder("job_a", 3).build();
        assertThrows(JobConfigurationException.class, () -> DependencyService.validate(regCenter, candidate));
    }
    
    @Test
    void assertRoundsOfUpstreamJobAreNewWhenItIsSetUpAgain() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        upstream.registerItemSucceeded(0);
        upstream.registerItemSucceeded(0);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
        downstream.registerItemSucceeded(0);
        assertFalse(downstream.hasReadyShardingItem());
        // The upstream job is removed and set up again, so its completed rounds start from zero, and it notifies the downstream job once it is registered again.
        regCenter.remove("/upstream_job");
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        addDownstream(downstream, "upstream_job");
        upstream.registerItemSucceeded(0);
        assertThat(registry.get(DOWNSTREAM_TRIGGER), is("1"));
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
    }
    
    @Test
    void assertRoundsOfUpstreamJobAreNewWhenItIsSetUpAgainWithTheSameNumberOfRounds() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        upstream.registerItemSucceeded(0);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
        downstream.registerItemSucceeded(0);
        assertFalse(downstream.hasReadyShardingItem());
        // The upstream job is set up again, so its completed rounds start from zero, and its first round is not missed although it equals the consumed round.
        regCenter.remove("/upstream_job");
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        addDownstream(downstream, "upstream_job");
        upstream.registerItemSucceeded(0);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
    }
    
    @Test
    void assertStaleRoundIsNotCountedWhenUpstreamJobIsSetUpAgainWhileItemRuns() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        DependencyService downstream = new DependencyService(regCenter, "downstream_job");
        addDownstream(downstream, "upstream_job");
        upstream.registerItemSucceeded(0);
        // The sharding item has no consumed round yet, so it runs for the first round of the upstream job.
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
        // The upstream job is set up again while the sharding item runs, so its rounds start from zero again.
        regCenter.remove("/upstream_job");
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        addDownstream(downstream, "upstream_job");
        // The sharding item completes after that, and its round is stored under the former generation.
        downstream.registerItemSucceeded(0);
        // The first round of the upstream job which is set up again is new, although it equals the round the sharding item ran for.
        upstream.registerItemSucceeded(0);
        assertThat(new ArrayList<>(downstream.retainReadyShardingItems(Collections.singletonList(0))), is(Collections.singletonList(0)));
    }
    
    @Test
    void assertRemovedDownstreamJobIsNotNotifiedAndItsMarkerIsRemoved() {
        persistConfig(JobConfiguration.newBuilder("upstream_job", 1).build());
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        addDownstream(new DependencyService(regCenter, "downstream_job"), "upstream_job");
        assertNotNull(registry.get("/upstream_job/dependency/downstreams/downstream_job"));
        regCenter.remove("/downstream_job");
        DependencyService upstream = new DependencyService(regCenter, "upstream_job");
        upstream.registerItemSucceeded(0);
        assertNull(registry.get("/upstream_job/dependency/downstreams/downstream_job"));
        assertFalse(registry.keySet().stream().anyMatch(each -> each.startsWith("/downstream_job/")));
    }
    
    @Test
    void assertUpstreamJobNotSetUpIsNotRegisteredWith() {
        persistConfig(JobConfiguration.newBuilder("downstream_job", 1).dependsOn("upstream_job").build());
        new DependencyService(regCenter, "downstream_job").registerAsDownstream(Collections.singletonList("upstream_job"));
        assertFalse(registry.keySet().stream().anyMatch(each -> each.startsWith("/upstream_job")));
    }
}
