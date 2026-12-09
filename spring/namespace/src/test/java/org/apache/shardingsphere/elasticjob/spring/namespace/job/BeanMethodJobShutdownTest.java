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

package org.apache.shardingsphere.elasticjob.spring.namespace.job;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spring.namespace.fixture.reg.RegistryCenterCloseRecorder;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Collections;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BeanMethodJobShutdownTest {
    
    private static final String JOB_NAME = "shutdownBeanMethodJob";
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    @BeforeAll
    static void startServer() {
        EMBED_TESTING_SERVER.start();
    }
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
    }
    
    @Test
    void assertBeanMethodJobShutDownBeforeRegistryCenterClosedWhenContextClosed() {
        RegistryCenterCloseRecorder recorder = new RegistryCenterCloseRecorder(JOB_NAME);
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        recorder.register(context, "regCenter", new ZookeeperRegistryCenter(new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), "elasticjob-spring-bean-method-shutdown")));
        context.register(BeanMethodConfiguration.class);
        context.refresh();
        assertFalse(JobRegistry.getInstance().isShutdown(JOB_NAME));
        context.close();
        assertTrue(recorder.isClosed());
        assertThat(recorder.getJobsRunningWhenClosed(), is(Collections.<String>emptyList()));
        assertTrue(JobRegistry.getInstance().isShutdown(JOB_NAME));
    }
    
    @Configuration
    static class BeanMethodConfiguration {
        
        @Bean(initMethod = "schedule")
        ScheduleJobBootstrap scheduleJobBootstrap(final CoordinatorRegistryCenter regCenter) {
            return new ScheduleJobBootstrap(regCenter, (SimpleJob) shardingContext -> {
            }, JobConfiguration.newBuilder(JOB_NAME, 1).cron("0/1 * * * * ?").overwrite(true).build());
        }
    }
}
