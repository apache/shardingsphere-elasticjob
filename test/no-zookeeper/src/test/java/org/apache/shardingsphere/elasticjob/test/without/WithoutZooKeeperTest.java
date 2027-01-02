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

package org.apache.shardingsphere.elasticjob.test.without;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.lifecycle.api.JobAPIFactory;
import org.apache.shardingsphere.elasticjob.lifecycle.api.JobConfigurationAPI;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WithoutZooKeeperTest {
    
    @Test
    void assertZooKeeperClassesAbsent() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("org.apache.curator.framework.CuratorFramework"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("org.apache.zookeeper.ZooKeeper"));
    }
    
    @Test
    void assertConnectStringWithoutSchemeRequiresZooKeeper() {
        assertThrows(IllegalArgumentException.class, () -> JobAPIFactory.createJobConfigurationAPI("localhost:2181", "without-zookeeper", null));
    }
    
    @Test
    void assertScheduleWithMemoryRegistryCenter() throws InterruptedException {
        try (
                ConfigurableApplicationContext context = new SpringApplicationBuilder(TestApplication.class).web(WebApplicationType.NONE)
                        .run("--elasticjob.reg-center.type=memory", "--elasticjob.reg-center.namespace=without-zookeeper")) {
            CoordinatorRegistryCenter regCenter = context.getBean(CoordinatorRegistryCenter.class);
            assertInstanceOf(MemoryRegistryCenter.class, regCenter);
            CountDownLatch executed = new CountDownLatch(1);
            SimpleJob job = shardingContext -> executed.countDown();
            ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, job, JobConfiguration.newBuilder("memoryJob", 1).cron("0/1 * * * * ?").build());
            try {
                bootstrap.schedule();
                JobConfigurationAPI api = JobAPIFactory.createJobConfigurationAPI("memory://localhost", "without-zookeeper", null);
                assertThat(api.getJobConfiguration("memoryJob").getJobName(), is("memoryJob"));
                assertTrue(executed.await(10, TimeUnit.SECONDS));
            } finally {
                bootstrap.remove();
            }
        }
    }
    
    @Configuration
    @EnableAutoConfiguration
    static class TestApplication {
    }
}
