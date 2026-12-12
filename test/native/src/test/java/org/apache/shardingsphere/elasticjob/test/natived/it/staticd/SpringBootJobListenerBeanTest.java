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

package org.apache.shardingsphere.elasticjob.test.natived.it.staticd;

import org.apache.curator.test.InstanceSpec;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.test.natived.commons.listener.NativeBeanElasticJobListener;
import org.apache.shardingsphere.elasticjob.test.natived.commons.listener.NativeListenerRecorder;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledInNativeImage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;

/**
 * Verifies that an {@code ElasticJobListener} bean is used by a job configured by {@code elasticjob.jobs} of the Spring Boot Starter under GraalVM Native Image.
 */
@DirtiesContext
@SpringBootTest(classes = SpringBootJobListenerBeanTest.TestApp.class, properties = {
        "elasticjob.reg-center.type=memory",
        "elasticjob.reg-center.namespace=elasticjob-native-springboot-listener-bean",
        "elasticjob.jobs.listenerBeanJob.elasticJobClass=org.apache.shardingsphere.elasticjob.test.natived.it.staticd.SpringBootJobListenerBeanTest$ListenerBeanJob",
        "elasticjob.jobs.listenerBeanJob.jobBootstrapBeanName=listenerBeanJobBootstrap",
        "elasticjob.jobs.listenerBeanJob.shardingTotalCount=1",
        "elasticjob.jobs.listenerBeanJob.jobListenerTypes=nativeBeanListener"})
@EnabledInNativeImage
class SpringBootJobListenerBeanTest {
    
    @Autowired
    private ApplicationContext applicationContext;
    
    @Autowired
    private NativeListenerRecorder recorder;
    
    @DynamicPropertySource
    static void elasticjobProperties(final DynamicPropertyRegistry registry) {
        registry.add("elasticjob.dump.port", InstanceSpec::getRandomPort);
    }
    
    @Test
    void assertListenerBeanOfJob() {
        applicationContext.getBean("listenerBeanJobBootstrap", OneOffJobBootstrap.class).execute();
        Awaitility.await().atMost(Duration.ofSeconds(60)).until(() -> recorder.contains("before:listenerBeanJob") && recorder.contains("after:listenerBeanJob"));
    }
    
    @SpringBootApplication(scanBasePackages = "org.apache.shardingsphere.elasticjob.test.natived")
    @Import(ListenerBeanConfiguration.class)
    static class TestApp {
    }
    
    @Configuration(proxyBeanMethods = false)
    static class ListenerBeanConfiguration {
        
        @Bean
        NativeListenerRecorder nativeListenerRecorder() {
            return new NativeListenerRecorder();
        }
        
        @Bean
        ElasticJobListener nativeBeanListener(final NativeListenerRecorder recorder) {
            return new NativeBeanElasticJobListener(recorder);
        }
        
        @Bean
        ListenerBeanJob listenerBeanSimpleJob() {
            return new ListenerBeanJob();
        }
    }
    
    public static class ListenerBeanJob implements SimpleJob {
        
        @Override
        public void execute(final ShardingContext shardingContext) {
        }
    }
}
