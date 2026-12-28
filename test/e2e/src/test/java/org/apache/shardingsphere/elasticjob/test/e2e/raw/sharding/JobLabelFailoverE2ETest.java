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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Collections;

/**
 * The job is only executed when the test triggers it, because its CRON expression does not fire for decades.
 * So a sharding item of a crashed job instance which is executed again without a trigger is executed by the failover alone, and not by the next execution of the job.
 *
 * <p>
 * The tests prove that a job instance with the label takes the sharding item of a crashed job instance over, and that the job instance of the test, which has no label, never does:
 * when it is online while the other one crashes and a job instance without the label has flagged the item first,
 * when the session of the crashed job instance really expires, and when it comes online later.
 * The job instance of the test is online all the time, so no test has a job instance with the label which is the only one online.
 * Only the unit tests of the failover listener cover that case, in which it finds items which job instances without the label have flagged and have gone.
 * </p>
 */
class JobLabelFailoverE2ETest extends BaseJobInstanceE2ETest {
    
    private static final String CRON_WITHOUT_FIRE = "0 0 0 1 1 ? 2099";
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron(CRON_WITHOUT_FIRE).failover(true).monitorExecution(true).label("gray").overwrite(true).build();
    }
    
    @Test
    void assertCrashedItemFlaggedByOthersIsTakenOverByOnlineJobInstanceWithJobLabel() throws IOException, InterruptedException {
        startExecutionOfBlockingJobInstance();
        startJobInstance("gray-2", "gray");
        killJobInstance("gray-1");
        // A job instance without the label, like the one of this test, flags the sharding item as soon as it notices the crash.
        // If it is quicker than the job instance with the label, the latter finds nothing left to flag, and this test sets the flag before any job instance notices the crash.
        flagCrashedItem();
        expireJobInstance("gray-1");
        awaitUntil("the sharding item is taken over by 'gray-2'", this::isCrashedItemTakenOverByOnlineJobInstance);
        assertExecutedOnlyBy("gray-1", "gray-2");
    }
    
    // This is a smoke test for a real session expiry. Against a kernel which ignores the labels it fails in some of the runs only,
    // because the job instance of the test, which has no label, may take the sharding item over before 'gray-2' does. The other tests fail in every run against such a kernel.
    @Test
    void assertCrashedItemIsTakenOverByOnlineJobInstanceWithJobLabelWhenSessionExpires() throws IOException, InterruptedException {
        startExecutionOfBlockingJobInstance();
        startJobInstance("gray-2", "gray");
        // The registry center deletes the job instance when its session has expired, which takes several seconds.
        killJobInstance("gray-1");
        awaitUntil("the sharding item is taken over by 'gray-2'", this::isCrashedItemTakenOverByOnlineJobInstance);
        assertExecutedOnlyBy("gray-1", "gray-2");
    }
    
    @Test
    void assertCrashedItemWaitsForJobInstanceWithJobLabelAndIsTakenOverWhenItIsOnline() throws IOException, InterruptedException {
        startExecutionOfBlockingJobInstance();
        killJobInstance("gray-1");
        expireJobInstance("gray-1");
        awaitUntil("the sharding item is flagged", this::isCrashedItemFlagged);
        // The job instance of the test, which is the leader, shards the job while no job instance with the label is online.
        triggerJob();
        awaitUntil("the job is sharded to no job instance", () -> !getRegistryCenter().isExisted(getJobPath("sharding/0/instance")));
        awaitDuringStableTime("the sharding item waits for a job instance with the label", () -> isCrashedItemFlagged() && getExecutedInstanceNames().equals(Collections.singleton("gray-1")));
        startJobInstance("gray-2", "gray");
        awaitUntil("the sharding item is taken over by 'gray-2'", this::isCrashedItemTakenOverByOnlineJobInstance);
        assertExecutedOnlyBy("gray-1", "gray-2");
    }
    
    // The job instance blocks while it executes the sharding item, so that it still executes it when it crashes.
    private void startExecutionOfBlockingJobInstance() throws IOException {
        startJobInstance("gray-1", "gray", true);
        // The leader marks the job as needing sharding once the registry center has notified it of the job instances. A job instance which handles the trigger before that
        // finds no sharding item of its own, and the cron expression does not fire.
        awaitUntil("the job is to be sharded", () -> getRegistryCenter().isExisted(getJobPath("leader/sharding/necessary")));
        triggerJob();
        awaitUntil("'gray-1' is executing the sharding item", () -> getRegistryCenter().isExisted(getJobPath("sharding/0/running")) && getExecutedInstanceNames().contains("gray-1"));
    }
    
    // The same as a job instance which cannot take the sharding item over does when it notices that the job instance has crashed: the flag is set first, then the item is no longer running.
    private void flagCrashedItem() {
        getRegistryCenter().persist(getJobPath("leader/failover/items/0"), "");
        getRegistryCenter().remove(getJobPath("sharding/0/running"));
    }
    
    private boolean isCrashedItemFlagged() {
        return getRegistryCenter().isExisted(getJobPath("leader/failover/items/0"));
    }
    
    private boolean isCrashedItemTakenOverByOnlineJobInstance() {
        return getExecutedInstanceNames().contains("gray-2") && !isCrashedItemFlagged();
    }
    
    private String getJobPath(final String path) {
        return "/" + getJobName() + "/" + path;
    }
}
