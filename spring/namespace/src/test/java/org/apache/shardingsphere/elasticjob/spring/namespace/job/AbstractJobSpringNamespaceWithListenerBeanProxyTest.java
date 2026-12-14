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

import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spring.namespace.EmbedTestingServerInitializer;
import org.apache.shardingsphere.elasticjob.spring.namespace.fixture.listenerbean.ListenerRecorder;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that the listener beans proxied by an aspect work with the jobs of the Spring Namespace.
 *
 * <p>
 * The proxy of a common listener is kept, so that the advices of the aspect apply to the calls of the job.
 * The target of the proxy of a distribute once listener is used instead, whose final methods cannot be advised by CGLIB,
 * and a JDK dynamic proxy of which is not an instance of the listener class that the guarantee service is bound to.
 * </p>
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(initializers = EmbedTestingServerInitializer.class)
@RequiredArgsConstructor
abstract class AbstractJobSpringNamespaceWithListenerBeanProxyTest {
    
    private final String jobName;
    
    private final boolean cglibProxy;
    
    @Autowired
    private ApplicationContext applicationContext;
    
    @Autowired
    private ListenerRecorder recorder;
    
    @AfterEach
    void tearDown() {
        JobRegistry.getInstance().shutdown(jobName);
    }
    
    @Test
    void assertProxiedListenerBeansWorkWithJob() {
        Object plainListenerBean = applicationContext.getBean("proxiedPlainListener");
        assertTrue(AopUtils.isAopProxy(plainListenerBean));
        assertTrue(AopUtils.isAopProxy(applicationContext.getBean("proxiedDistributeListener")));
        assertThat(AopUtils.isCglibProxy(plainListenerBean), is(cglibProxy));
        List<ElasticJobListener> actual = getJobListeners();
        assertThat(actual.get(0), sameInstance(plainListenerBean));
        assertFalse(AopUtils.isAopProxy(actual.get(1)));
        applicationContext.getBean(jobName, OneOffJobBootstrap.class).execute();
        Awaitility.await().atMost(60L, TimeUnit.SECONDS).until(() -> recorder.getRecords().contains("proxiedDistribute:last-completed:" + jobName));
        assertThat(recorder.getRecords(), contains("advice:beforeJobExecuted", "proxiedPlain:before:" + jobName, "proxiedDistribute:last-started:" + jobName,
                "advice:afterJobExecuted", "proxiedPlain:after:" + jobName, "proxiedDistribute:last-completed:" + jobName));
    }
    
    @SuppressWarnings("unchecked")
    private List<ElasticJobListener> getJobListeners() {
        Object jobScheduler = ReflectionUtils.getFieldValue(applicationContext.getBean(jobName), "jobScheduler");
        return new ArrayList<>((Collection<ElasticJobListener>) ReflectionUtils.getFieldValue(jobScheduler, "jobListeners"));
    }
}
