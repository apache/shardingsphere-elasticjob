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

import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spring.namespace.EmbedTestingServerInitializer;
import org.apache.shardingsphere.elasticjob.spring.namespace.fixture.listenerbean.ListenerRecorder;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;

/**
 * Verifies that the listener beans defined in XML are used by the jobs of the Spring Namespace, which are not registered by SPI.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(initializers = EmbedTestingServerInitializer.class, locations = "classpath:META-INF/job/withListenerBean.xml")
class JobSpringNamespaceWithListenerBeanTest {
    
    private static final String JOB_A = "oneOffBeanListenerJobA";
    
    private static final String JOB_B = "oneOffBeanListenerJobB";
    
    @Autowired
    private ApplicationContext applicationContext;
    
    @Autowired
    private ListenerRecorder recorder;
    
    @AfterAll
    static void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_A);
        JobRegistry.getInstance().shutdown(JOB_B);
    }
    
    @Test
    void assertListenerBeansAreCalledAroundJobsInTheOrderOfTypes() {
        applicationContext.getBean(JOB_A, OneOffJobBootstrap.class).execute();
        applicationContext.getBean(JOB_B, OneOffJobBootstrap.class).execute();
        Awaitility.await().atMost(60L, TimeUnit.SECONDS).until(() -> recorder.getRecords().contains("beanDistributeOnceListener:last-completed:" + JOB_A)
                && recorder.getRecords().contains("beanListener:after:" + JOB_B));
        assertThat(getRecords(JOB_A), contains("beanListener:before:" + JOB_A, "beanDistributeOnceListener:last-started:" + JOB_A,
                "beanListener:after:" + JOB_A, "beanDistributeOnceListener:last-completed:" + JOB_A));
        assertThat(getRecords(JOB_B), contains("beanDistributeOnceListener:last-started:" + JOB_B, "beanListener:before:" + JOB_B,
                "beanDistributeOnceListener:last-completed:" + JOB_B, "beanListener:after:" + JOB_B));
    }
    
    @Test
    void assertSingletonListenerBeanIsSharedAndPrototypeListenerBeanIsNewInstanceOfEachJob() {
        List<ElasticJobListener> first = getJobListeners(JOB_A);
        List<ElasticJobListener> second = getJobListeners(JOB_B);
        assertThat(first.size(), is(2));
        assertThat(second.size(), is(2));
        assertThat(first.get(0), sameInstance(applicationContext.getBean("beanListener")));
        assertThat(second.get(1), sameInstance(applicationContext.getBean("beanListener")));
        assertThat(first.get(1), not(sameInstance(second.get(0))));
    }
    
    private List<String> getRecords(final String jobName) {
        return recorder.getRecords().stream().filter(each -> each.endsWith(":" + jobName)).collect(Collectors.toList());
    }
    
    @SuppressWarnings("unchecked")
    private List<ElasticJobListener> getJobListeners(final String jobName) {
        Object jobScheduler = ReflectionUtils.getFieldValue(applicationContext.getBean(jobName), "jobScheduler");
        return new ArrayList<>((Collection<ElasticJobListener>) ReflectionUtils.getFieldValue(jobScheduler, "jobListeners"));
    }
}
