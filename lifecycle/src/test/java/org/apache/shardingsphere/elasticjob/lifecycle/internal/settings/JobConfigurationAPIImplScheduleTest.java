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

package org.apache.shardingsphere.elasticjob.lifecycle.internal.settings;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class JobConfigurationAPIImplScheduleTest {
    
    private final CoordinatorRegistryCenter regCenter = mock(CoordinatorRegistryCenter.class);
    
    @Test
    void assertUpdateWithInvalidCron() {
        assertRejected(JobConfiguration.newBuilder("test_job", 1).cron("0/5 * * * ?").build());
    }
    
    @Test
    void assertUpdateWithInvalidTimeZone() {
        assertRejected(JobConfiguration.newBuilder("test_job", 1).cron("0/5 * * * * ?").timeZone("Not/AZone").build());
    }
    
    @Test
    void assertUpdateWithMalformedShardingItemParameters() {
        JobConfigurationPOJO jobConfig = JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 1).shardingItemParameters("0=region=east").build());
        assertThrows(RuntimeException.class, () -> new JobConfigurationAPIImpl(regCenter).updateJobConfiguration(jobConfig));
        verifyNoInteractions(regCenter);
    }
    
    private void assertRejected(final JobConfiguration jobConfig) {
        assertThrows(IllegalArgumentException.class, () -> new JobConfigurationAPIImpl(regCenter).updateJobConfiguration(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
        verifyNoInteractions(regCenter);
    }
}
