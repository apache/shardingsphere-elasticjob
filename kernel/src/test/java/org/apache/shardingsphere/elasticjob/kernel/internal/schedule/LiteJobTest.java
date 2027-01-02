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
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LiteJobTest {
    
    @Test
    void assertExecute() {
        ElasticJobExecutor jobExecutor = mock(ElasticJobExecutor.class);
        LiteJob liteJob = new LiteJob();
        liteJob.setJobExecutor(jobExecutor);
        liteJob.execute(null);
        verify(jobExecutor).execute();
    }
    
    @Test
    void assertExecuteWhenManualTriggered() {
        ElasticJobExecutor jobExecutor = mock(ElasticJobExecutor.class);
        LiteJob liteJob = new LiteJob();
        liteJob.setJobExecutor(jobExecutor);
        liteJob.setManualTriggered(true);
        liteJob.execute(null);
        verify(jobExecutor).executeManually();
    }
    
    @Test
    void assertExecuteWhenJobErrorHandlerTypeIsDuplicatedAtRuntime() {
        JobConfiguration validJobConfig = JobConfiguration.newBuilder("test_job", 1).jobErrorHandlerType("FOO").build();
        JobConfiguration duplicatedJobConfig = JobConfiguration.newBuilder("test_job", 1).jobErrorHandlerType("FOO,FOO").build();
        JobFacade jobFacade = mock(JobFacade.class);
        when(jobFacade.loadJobConfiguration(true)).thenReturn(validJobConfig, duplicatedJobConfig);
        LiteJob liteJob = new LiteJob();
        liteJob.setJobExecutor(new ElasticJobExecutor(mock(FooJob.class), validJobConfig, jobFacade));
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> liteJob.execute(null));
        assertThat(actual.getMessage(), is("Job error handler type `FOO` is configured more than once in `FOO,FOO`."));
    }
    
    @Test
    void assertExecuteWhenJobConfigurationIsRemoved() {
        ElasticJobExecutor jobExecutor = mock(ElasticJobExecutor.class);
        doThrow(new JobConfigurationException("Job configuration not found")).when(jobExecutor).execute();
        LiteJob liteJob = new LiteJob();
        liteJob.setJobExecutor(jobExecutor);
        liteJob.execute(null);
        verify(jobExecutor).execute();
    }
}
