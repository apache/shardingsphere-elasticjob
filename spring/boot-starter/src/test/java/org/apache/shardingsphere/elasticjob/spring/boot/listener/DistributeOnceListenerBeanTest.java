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

package org.apache.shardingsphere.elasticjob.spring.boot.listener;

import org.apache.shardingsphere.elasticjob.bootstrap.JobBootstrap;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.spring.boot.job.ElasticJobAutoConfiguration;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.ElasticJobListenerBeanTest.CglibProxiedDistributeOnceListenerConfiguration;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.ElasticJobListenerBeanTest.JdkProxiedDistributeOnceListenerConfiguration;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.ElasticJobListenerBeanTest.JobBeansConfiguration;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.ElasticJobListenerBeanTest.PrototypeDistributeOnceListenerConfiguration;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture.CallRecorder;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture.NoopSimpleJob;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItems;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that a distribute once listener bean works with the jobs, which needs ZooKeeper to create the parent nodes of the guarantee nodes.
 */
class DistributeOnceListenerBeanTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    @BeforeAll
    static void init() {
        EMBED_TESTING_SERVER.start();
    }
    
    @Test
    void assertPrototypeBeanIsCalledOnceAtLastStartedAndLastCompletedOfEachJob() {
        CallRecorder recorder = runJobs("distribute-bean-prototype", PrototypeDistributeOnceListenerConfiguration.class, false, "distribute", "distributeJobA", "distributeJobB");
        assertThat(recorder.getRecords().size(), is(4));
        assertThat(recorder.getRecords(), hasItems("distribute:last-started:distributeJobA", "distribute:last-completed:distributeJobA",
                "distribute:last-started:distributeJobB", "distribute:last-completed:distributeJobB"));
    }
    
    @Test
    void assertCglibProxyOfBeanIsCalledOnceAtLastStartedAndLastCompleted() {
        CallRecorder recorder = runJobs("distribute-bean-cglib", CglibProxiedDistributeOnceListenerConfiguration.class, true, "proxiedDistribute", "cglibJob");
        assertThat(recorder.getRecords().size(), is(2));
        assertThat(recorder.getRecords(), hasItems("proxiedDistribute:last-started:cglibJob", "proxiedDistribute:last-completed:cglibJob"));
    }
    
    @Test
    void assertJdkProxyOfBeanIsCalledOnceAtLastStartedAndLastCompleted() {
        CallRecorder recorder = runJobs("distribute-bean-jdk", JdkProxiedDistributeOnceListenerConfiguration.class, true, "proxiedDistribute", "jdkJob");
        assertThat(recorder.getRecords().size(), is(2));
        assertThat(recorder.getRecords(), hasItems("proxiedDistribute:last-started:jdkJob", "proxiedDistribute:last-completed:jdkJob"));
    }
    
    private CallRecorder runJobs(final String namespace, final Class<?> listenerConfiguration, final boolean proxied, final String listenerType, final String... jobNames) {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ElasticJobAutoConfiguration.class))
                .withUserConfiguration(JobBeansConfiguration.class, listenerConfiguration)
                .withPropertyValues("elasticjob.reg-center.server-lists=" + EMBED_TESTING_SERVER.getConnectionString(), "elasticjob.reg-center.namespace=" + namespace);
        for (String each : jobNames) {
            runner = runner.withPropertyValues(
                    "elasticjob.jobs." + each + ".elasticJobClass=" + NoopSimpleJob.class.getName(),
                    "elasticjob.jobs." + each + ".jobBootstrapBeanName=" + each + "Bootstrap",
                    "elasticjob.jobs." + each + ".shardingTotalCount=1",
                    "elasticjob.jobs." + each + ".jobListenerTypes=" + listenerType);
        }
        CallRecorder[] result = new CallRecorder[1];
        runner.run(context -> {
            if (null != context.getStartupFailure()) {
                throw context.getStartupFailure();
            }
            try {
                result[0] = context.getBean(CallRecorder.class);
                if (proxied) {
                    assertTrue(AopUtils.isAopProxy(context.getBean("proxiedDistributeListener")));
                }
                for (String each : jobNames) {
                    context.getBean(each + "Bootstrap", OneOffJobBootstrap.class).execute();
                }
                for (String each : jobNames) {
                    awaitRecord(result[0], listenerType + ":last-completed:" + each);
                }
            } finally {
                context.getBeansOfType(JobBootstrap.class).values().forEach(JobBootstrap::shutdown);
            }
        });
        return result[0];
    }
    
    private void awaitRecord(final CallRecorder recorder, final String expected) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> recorder.getRecords().contains(expected));
    }
}
