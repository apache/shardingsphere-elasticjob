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

import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.spring.namespace.EmbedTestingServerInitializer;
import org.apache.shardingsphere.elasticjob.spring.namespace.fixture.job.FixedRateElasticJob;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleTrigger;
import org.quartz.TriggerKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(locations = "classpath:META-INF/job/withFixedRate.xml", initializers = EmbedTestingServerInitializer.class)
class JobSpringNamespaceWithFixedRateTest {
    
    private static final String JOB_NAME = "fixedRateElasticJob";
    
    @Autowired
    private ApplicationContext applicationContext;
    
    @Autowired
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        FixedRateElasticJob.reset();
    }
    
    @AfterEach
    void tearDown() {
        applicationContext.getBean(JOB_NAME, ScheduleJobBootstrap.class).shutdown();
    }
    
    @Test
    void assertFixedRateJob() throws SchedulerException {
        Awaitility.await().atMost(1L, TimeUnit.MINUTES).until(() -> regCenter.isExisted("/" + JOB_NAME + "/sharding"));
        Scheduler scheduler = (Scheduler) ReflectionTestUtils.getField(JobRegistry.getInstance().getJobScheduleController(JOB_NAME), "scheduler");
        SimpleTrigger actual = (SimpleTrigger) scheduler.getTrigger(TriggerKey.triggerKey(JOB_NAME));
        assertThat(actual.getRepeatInterval(), is(200L));
        assertThat(actual.getRepeatCount(), is(SimpleTrigger.REPEAT_INDEFINITELY));
        assertThat(regCenter.getDirectly("/" + JOB_NAME + "/config"), containsString("fixedRateMillis: 200"));
        Awaitility.await().atMost(1L, TimeUnit.MINUTES).untilAsserted(() -> assertTrue(FixedRateElasticJob.getExecutionCount() >= 6));
    }
}
