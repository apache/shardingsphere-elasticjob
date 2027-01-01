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

import org.apache.curator.test.TestingServer;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.infra.spi.exception.ServiceProviderNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ScheduleJobBootstrapConfigurationValidationTest {
    
    private final SimpleJob job = shardingContext -> {
    };
    
    private TestingServer testingServer;
    
    private ZookeeperRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() throws Exception {
        testingServer = new TestingServer();
        regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(testingServer.getConnectString(), "configuration-validation"));
        regCenter.init();
    }
    
    @AfterEach
    void tearDown() throws IOException {
        regCenter.close();
        testingServer.close();
    }
    
    @Test
    void assertInvalidCronIsNotStored() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("invalid_cron_job", 1).cron("0/5 * * * ?").build();
        assertThrows(IllegalArgumentException.class, () -> new ScheduleJobBootstrap(regCenter, job, jobConfig));
        assertFalse(regCenter.isExisted("/invalid_cron_job"));
    }
    
    @Test
    void assertInvalidTimeZoneIsNotStored() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("invalid_time_zone_job", 1).cron("0 0 0 1 1 ? 2099").timeZone("Not/AZone").build();
        assertThrows(IllegalArgumentException.class, () -> new ScheduleJobBootstrap(regCenter, job, jobConfig));
        assertFalse(regCenter.isExisted("/invalid_time_zone_job"));
    }
    
    @Test
    void assertConfigurationWithoutScheduleIsNotStored() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("unscheduled_job", 1).build();
        assertThrows(IllegalArgumentException.class, () -> new ScheduleJobBootstrap(regCenter, job, jobConfig));
        assertFalse(regCenter.isExisted("/unscheduled_job"));
    }
    
    @Test
    void assertConfigurationWithoutScheduleDoesNotOverwriteStoredOne() {
        ScheduleJobBootstrap first = new ScheduleJobBootstrap(regCenter, job, JobConfiguration.newBuilder("stored_job", 1).cron("0 0 0 1 1 ? 2099").build());
        try {
            JobConfiguration jobConfig = JobConfiguration.newBuilder("stored_job", 1).overwrite(true).build();
            assertThrows(IllegalArgumentException.class, () -> new ScheduleJobBootstrap(regCenter, job, jobConfig));
            assertThat(regCenter.getDirectly("/stored_job/config"), containsString("0 0 0 1 1 ? 2099"));
        } finally {
            first.shutdown();
        }
    }
    
    @Test
    void assertStoredScheduleIsUsedByConfigurationWithoutOne() {
        ScheduleJobBootstrap first = new ScheduleJobBootstrap(regCenter, job, JobConfiguration.newBuilder("shared_job", 1).cron("0 0 0 1 1 ? 2099").build());
        first.shutdown();
        ScheduleJobBootstrap second = new ScheduleJobBootstrap(regCenter, job, JobConfiguration.newBuilder("shared_job", 1).build());
        try {
            second.schedule();
        } finally {
            second.shutdown();
        }
    }
    
    @Test
    void assertUnknownJobTypeIsNotStored() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("unknown_type_job", 1).cron("0 0 0 1 1 ? 2099").build();
        assertThrows(ServiceProviderNotFoundException.class, () -> new ScheduleJobBootstrap(regCenter, "SCRPT", jobConfig));
        assertFalse(regCenter.isExisted("/unknown_type_job"));
    }
    
    @Test
    void assertJobClassWithoutExecutorIsNotStored() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("no_executor_job", 1).cron("0 0 0 1 1 ? 2099").build();
        assertThrows(JobConfigurationException.class, () -> new ScheduleJobBootstrap(regCenter, new ElasticJob() {
        }, jobConfig));
        assertFalse(regCenter.isExisted("/no_executor_job"));
    }
    
    @Test
    void assertUnknownJobListenerTypeIsNotStored() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("unknown_listener_job", 1).cron("0 0 0 1 1 ? 2099").jobListenerTypes("NO_SUCH_LISTENER").build();
        assertThrows(ServiceProviderNotFoundException.class, () -> new ScheduleJobBootstrap(regCenter, job, jobConfig));
        assertFalse(regCenter.isExisted("/unknown_listener_job"));
    }
    
    @Test
    void assertUnknownThreadPoolSizeProviderTypeDoesNotOverwriteStoredOne() {
        new ScheduleJobBootstrap(regCenter, job, JobConfiguration.newBuilder("unknown_pool_job", 1).cron("0 0 0 1 1 ? 2099").build()).shutdown();
        JobConfiguration jobConfig = JobConfiguration.newBuilder("unknown_pool_job", 1).cron("0 0 0 1 1 ? 2099").jobExecutorThreadPoolSizeProviderType("NO_SUCH_POOL").overwrite(true).build();
        assertThrows(ServiceProviderNotFoundException.class, () -> new ScheduleJobBootstrap(regCenter, job, jobConfig));
        assertThat(regCenter.getDirectly("/unknown_pool_job/config"), not(containsString("NO_SUCH_POOL")));
    }
}
