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
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;

class JobLabelRoutingE2ETest extends BaseJobInstanceE2ETest {
    
    private static final String JOB_LABEL = "gray";
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return createJobConfiguration(jobName, JOB_LABEL);
    }
    
    private JobConfiguration createJobConfiguration(final String jobName, final String label) {
        return JobConfiguration.newBuilder(jobName, 4).cron("0/1 * * * * ?").monitorExecution(false).label(label).overwrite(true).build();
    }
    
    @Test
    void assertJobRunsOnlyOnJobInstancesWithJobLabel() throws IOException {
        launchJobInstance("gray-1", "gray");
        launchJobInstance("gray-2", "zone-a, gray");
        launchJobInstance("blue", "blue");
        awaitJobInstancesOnline("gray-1", "gray-2", "blue");
        awaitAllItemsExecuted();
        assertExecutedOnlyByDuringStableTime("gray-1", "gray-2");
    }
    
    @Test
    void assertJobMovesToOtherJobInstanceWithJobLabelWhenJobInstanceStops() throws IOException, InterruptedException {
        launchJobInstance("gray-1", "gray");
        launchJobInstance("gray-2", "gray");
        launchJobInstance("blue", "blue");
        awaitJobInstancesOnline("gray-1", "gray-2", "blue");
        awaitExecutedBy("gray-1", "gray-2");
        stopJobInstance("gray-1");
        awaitAllItemsExecutedBy("gray-2");
        assertExecutedOnlyByDuringStableTime("gray-1", "gray-2");
    }
    
    @Test
    void assertJobDoesNotRunOnOtherJobInstancesWhenLastJobInstanceWithJobLabelStops() throws IOException, InterruptedException {
        launchJobInstance("gray", "gray");
        launchJobInstance("blue", "blue");
        awaitJobInstancesOnline("gray", "blue");
        awaitAllItemsExecuted();
        stopJobInstance("gray");
        awaitUnchanged("the job is not executed any more", this::getExecutionTimes);
        assertExecutedOnlyBy("gray");
    }
    
    @Test
    void assertJobRunsWhenJobInstanceWithJobLabelIsOnline() throws IOException {
        startJobInstance("blue", "blue");
        awaitDuringStableTime("the job is not executed without a job instance with the label", () -> getExecutionTimes().isEmpty());
        startJobInstance("gray", "gray");
        awaitAllItemsExecuted();
        assertExecutedOnlyByDuringStableTime("gray");
    }
    
    @Test
    void assertJobMovesWhenJobLabelChanges() throws IOException {
        launchJobInstance("gray", "gray");
        launchJobInstance("blue", "blue");
        awaitJobInstancesOnline("gray", "blue");
        awaitAllItemsExecuted();
        assertExecutedOnlyBy("gray");
        updateJobLabel("blue");
        awaitAllItemsExecutedBy("blue");
        awaitUnchanged("'gray' does not execute the job any more", () -> getExecutionTimes().get("gray"));
        assertExecutedOnlyBy("gray", "blue");
        updateJobLabel("");
        awaitUntil("the job is executed by every job instance", () -> getExecutedInstanceNames().containsAll(Arrays.asList(LOCAL_INSTANCE_NAME, "gray", "blue")));
    }
    
    private void updateJobLabel(final String label) {
        createJobConfigurationAPI().updateJobConfiguration(JobConfigurationPOJO.fromJobConfiguration(createJobConfiguration(getJobName(), label)));
    }
}
