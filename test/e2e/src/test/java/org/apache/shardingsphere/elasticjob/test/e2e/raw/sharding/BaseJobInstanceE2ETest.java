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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.sharding;

import org.apache.curator.framework.CuratorFramework;
import org.apache.shardingsphere.elasticjob.lifecycle.api.JobAPIFactory;
import org.apache.shardingsphere.elasticjob.lifecycle.api.JobConfigurationAPI;
import org.apache.shardingsphere.elasticjob.lifecycle.internal.operate.JobOperateAPIImpl;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.instance.E2EFixtureJobInstanceProcess;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureJobRecords;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureRecordingJob;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

/**
 * Base class of the e2e tests which need job instances that differ from each other.
 *
 * <p>
 * The job registry of a JVM only holds one job instance of a job, so the other job instances run in their own JVMs, which also gives them their own labels.
 * The job instance of the test itself is named {@code local}, and it is online from the beginning of the test.
 * The job instances record which sharding items they execute, so the tests tell which job instance has executed the job, whichever JVM it runs in.
 * </p>
 */
public abstract class BaseJobInstanceE2ETest extends BaseE2ETest {
    
    protected static final String LOCAL_INSTANCE_NAME = "local";
    
    private static final long AWAIT_SECONDS = 60L;
    
    private static final long STABLE_SECONDS = 3L;
    
    private static final long MAX_UNSTABLE_SECONDS = 10L;
    
    private static final long POLL_INTERVAL_MILLISECONDS = 200L;
    
    private final Map<String, E2EFixtureJobInstanceProcess> jobInstanceProcesses = new LinkedHashMap<>();
    
    protected BaseJobInstanceE2ETest() {
        super(TestType.SCHEDULE, new E2EFixtureRecordingJob(getRegistryCenter(), LOCAL_INSTANCE_NAME, false));
    }
    
    @AfterEach
    void killJobInstances() throws InterruptedException {
        for (E2EFixtureJobInstanceProcess each : jobInstanceProcesses.values()) {
            each.kill();
        }
    }
    
    // The records are not part of any job, so they would show up as a job to the tests which count the jobs of the shared registry center.
    @AfterAll
    static void clearJobRecords() {
        E2EFixtureJobRecords.clear(getRegistryCenter());
    }
    
    /**
     * Start a job instance in its own JVM, and wait until it is online.
     *
     * @param instanceName name of the job instance
     * @param labels labels of the job instance, which are separated by comma
     * @throws IOException IO exception
     */
    protected final void startJobInstance(final String instanceName, final String labels) throws IOException {
        startJobInstance(instanceName, labels, false);
    }
    
    /**
     * Start a job instance in its own JVM, and wait until it is online.
     *
     * @param instanceName name of the job instance
     * @param labels labels of the job instance, which are separated by comma
     * @param blocking whether the job blocks when it is executed
     * @throws IOException IO exception
     */
    protected final void startJobInstance(final String instanceName, final String labels, final boolean blocking) throws IOException {
        launchJobInstance(instanceName, labels, blocking);
        awaitJobInstancesOnline(instanceName);
    }
    
    /**
     * Start a job instance in its own JVM, without waiting until it is online, so that the JVMs of several job instances start at the same time.
     *
     * @param instanceName name of the job instance
     * @param labels labels of the job instance, which are separated by comma
     * @throws IOException IO exception
     */
    protected final void launchJobInstance(final String instanceName, final String labels) throws IOException {
        launchJobInstance(instanceName, labels, false);
    }
    
    private void launchJobInstance(final String instanceName, final String labels, final boolean blocking) throws IOException {
        CuratorFramework client = getCuratorFramework();
        jobInstanceProcesses.put(instanceName,
                E2EFixtureJobInstanceProcess.start(client.getZookeeperClient().getCurrentConnectionString(), client.getNamespace(), getJobName(), instanceName, labels, blocking));
    }
    
    /**
     * Wait until the job instances are online.
     *
     * @param instanceNames names of the job instances
     */
    protected final void awaitJobInstancesOnline(final String... instanceNames) {
        for (String each : instanceNames) {
            awaitUntil("job instance '" + each + "' is online", () -> isOnline(each));
        }
    }
    
    /**
     * Stop a job instance gracefully, and wait until it is offline.
     *
     * @param instanceName name of the job instance
     * @throws IOException IO exception
     * @throws InterruptedException interrupted exception
     */
    protected final void stopJobInstance(final String instanceName) throws IOException, InterruptedException {
        jobInstanceProcesses.get(instanceName).stop();
        awaitUntil("job instance '" + instanceName + "' is offline", () -> !isOnline(instanceName));
    }
    
    /**
     * Kill a job instance without giving it a chance to clean up, like a server which crashes.
     * 
     * <p>The registry center only notices the crash when the session of the job instance has expired, which takes several seconds.
     * A test which does not depend on the expiry itself can use {@link #expireJobInstance(String)} instead of waiting for it.</p>
     *
     * @param instanceName name of the job instance
     * @throws InterruptedException interrupted exception
     */
    protected final void killJobInstance(final String instanceName) throws InterruptedException {
        jobInstanceProcesses.get(instanceName).kill();
    }
    
    /**
     * Make the registry center notice that a job instance which has been killed is gone, without waiting for its session to expire.
     * 
     * <p>The registry center deletes the ephemeral node of a job instance when its session has expired, which takes several seconds after the job instance has been killed.
     * This deletes the node itself, so a test which does not depend on the expiry itself does not have to wait for it.
     * It is not a faithful crash: the other ephemeral nodes of the job instance, such as the one of the leader election, stay for about 10 seconds, until its session expires.
     * Only {@code JobLabelFailoverE2ETest#assertCrashedItemIsTakenOverByOnlineJobInstanceWithJobLabelWhenSessionExpires} has a real expiry.</p>
     *
     * @param instanceName name of the job instance
     */
    protected final void expireJobInstance(final String instanceName) {
        getRegistryCenter().remove("/" + getJobName() + "/instances/" + E2EFixtureJobRecords.getJobInstanceId(getRegistryCenter(), getJobName(), instanceName));
        awaitUntil("job instance '" + instanceName + "' is offline", () -> !isOnline(instanceName));
    }
    
    /**
     * Judge whether a job instance is online.
     *
     * @param instanceName name of the job instance
     * @return whether the job instance is online
     */
    protected final boolean isOnline(final String instanceName) {
        String jobInstanceId = E2EFixtureJobRecords.getJobInstanceId(getRegistryCenter(), getJobName(), instanceName);
        return null != jobInstanceId && getRegistryCenter().isExisted("/" + getJobName() + "/instances/" + jobInstanceId);
    }
    
    /**
     * Create the API which updates the job configuration, like an operator does.
     *
     * @return job configuration API
     */
    protected final JobConfigurationAPI createJobConfigurationAPI() {
        CuratorFramework client = getCuratorFramework();
        return JobAPIFactory.createJobConfigurationAPI(client.getZookeeperClient().getCurrentConnectionString(), client.getNamespace(), null);
    }
    
    /**
     * Trigger the job on every job instance, like an operator does, which does not depend on the CRON expression.
     */
    protected final void triggerJob() {
        new JobOperateAPIImpl(getRegistryCenter()).trigger(getJobName());
    }
    
    private CuratorFramework getCuratorFramework() {
        return ((ZookeeperRegistryCenter) getRegistryCenter()).getClient();
    }
    
    /**
     * Get how many times each job instance has executed the job.
     *
     * @return how many times each job instance has executed the job
     */
    protected final Map<String, Integer> getExecutionTimes() {
        return E2EFixtureJobRecords.getExecutionTimes(getRegistryCenter(), getJobName());
    }
    
    /**
     * Get the job instances which have executed the job.
     *
     * @return names of the job instances which have executed the job
     */
    protected final Set<String> getExecutedInstanceNames() {
        return E2EFixtureJobRecords.getExecutedInstanceNames(getRegistryCenter(), getJobName());
    }
    
    /**
     * Get the job instance which has executed each sharding item last.
     *
     * @return name of the job instance which has executed each sharding item last
     */
    protected final Map<Integer, String> getLastExecutors() {
        return E2EFixtureJobRecords.getLastExecutors(getRegistryCenter(), getJobName());
    }
    
    /**
     * Wait until every sharding item of the job has been executed.
     */
    protected final void awaitAllItemsExecuted() {
        awaitUntil("every sharding item is executed", () -> getJobConfiguration().getShardingTotalCount() == getLastExecutors().size());
    }
    
    /**
     * Wait until every sharding item of the job has been executed by a job instance last.
     *
     * @param instanceName name of the job instance
     */
    protected final void awaitAllItemsExecutedBy(final String instanceName) {
        awaitUntil("every sharding item is executed by '" + instanceName + "'",
                () -> getJobConfiguration().getShardingTotalCount() == getLastExecutors().size() && getLastExecutors().values().stream().allMatch(instanceName::equals));
    }
    
    /**
     * Wait until the job has been executed by every one of the job instances.
     *
     * @param instanceNames names of the job instances which have to execute the job
     */
    protected final void awaitExecutedBy(final String... instanceNames) {
        Set<String> expected = new TreeSet<>(Arrays.asList(instanceNames));
        awaitUntil("the job is executed by " + expected, () -> getExecutedInstanceNames().containsAll(expected));
    }
    
    /**
     * Assert that the job has been executed by the job instances, and by no other job instance.
     * 
     * <p>The records of the executions are never removed, so this includes everything which has happened during the test.</p>
     *
     * @param instanceNames names of the job instances which have executed the job
     */
    protected final void assertExecutedOnlyBy(final String... instanceNames) {
        assertThat(getExecutedInstanceNames(), is(new TreeSet<>(Arrays.asList(instanceNames))));
    }
    
    /**
     * Wait until the job has been executed by the job instances, and assert that it has not been executed by any other job instance, which still holds in the following seconds.
     *
     * @param instanceNames names of the job instances which have executed the job
     */
    protected final void assertExecutedOnlyByDuringStableTime(final String... instanceNames) {
        awaitExecutedBy(instanceNames);
        assertExecutedOnlyBy(instanceNames);
        Set<String> expected = new TreeSet<>(Arrays.asList(instanceNames));
        awaitDuringStableTime("the job is executed by " + expected + " only", () -> expected.equals(getExecutedInstanceNames()));
    }
    
    /**
     * Wait until the condition holds for a few seconds without a break.
     *
     * <p>
     * The records of the executions are never removed, so a violation of what they say stays, and it is found even if it only lasts for a moment.
     * </p>
     *
     * @param description description of the condition
     * @param condition condition
     */
    protected final void awaitDuringStableTime(final String description, final Callable<Boolean> condition) {
        try {
            Awaitility.await(description).during(STABLE_SECONDS, TimeUnit.SECONDS).atMost(STABLE_SECONDS + MAX_UNSTABLE_SECONDS, TimeUnit.SECONDS)
                    .pollInterval(POLL_INTERVAL_MILLISECONDS, TimeUnit.MILLISECONDS).until(condition);
        } catch (final ConditionTimeoutException ex) {
            throw new AssertionError(ex.getMessage() + System.lineSeparator() + describeJobInstances(), ex);
        }
    }
    
    /**
     * Wait until the state has not changed for a few seconds.
     *
     * @param description description of the state
     * @param state state
     * @param <T> type of the state
     */
    protected final <T> void awaitUnchanged(final String description, final Callable<T> state) {
        AtomicReference<T> lastState = new AtomicReference<>();
        AtomicLong lastChangedNanos = new AtomicLong(System.nanoTime());
        awaitUntil(description, () -> {
            T currentState = state.call();
            if (!Objects.equals(currentState, lastState.get())) {
                lastState.set(currentState);
                lastChangedNanos.set(System.nanoTime());
                return false;
            }
            return System.nanoTime() - lastChangedNanos.get() >= TimeUnit.SECONDS.toNanos(STABLE_SECONDS);
        });
    }
    
    /**
     * Wait until the condition holds.
     *
     * @param description description of the condition
     * @param condition condition
     */
    protected final void awaitUntil(final String description, final Callable<Boolean> condition) {
        try {
            Awaitility.await(description).atMost(AWAIT_SECONDS, TimeUnit.SECONDS).pollInterval(POLL_INTERVAL_MILLISECONDS, TimeUnit.MILLISECONDS).until(condition);
        } catch (final ConditionTimeoutException ex) {
            throw new AssertionError(ex.getMessage() + System.lineSeparator() + describeJobInstances(), ex);
        }
    }
    
    private String describeJobInstances() {
        StringBuilder result = new StringBuilder(String.format("Execution times: %s, last executors: %s%n", getExecutionTimes(), getLastExecutors()));
        for (Entry<String, E2EFixtureJobInstanceProcess> entry : jobInstanceProcesses.entrySet()) {
            result.append(String.format("Job instance '%s' is %s, its output:%n%s%n", entry.getKey(), entry.getValue().isAlive() ? "running" : "stopped", entry.getValue().getOutput()));
        }
        return result.toString();
    }
}
