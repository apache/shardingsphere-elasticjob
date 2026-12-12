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

package org.apache.shardingsphere.elasticjob.spring.namespace.scanner;

import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.spring.namespace.EmbedTestingServerInitializer;
import org.apache.shardingsphere.elasticjob.spring.namespace.fixture.listenerbean.ListenerRecorder;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;

/**
 * Verifies that the listener beans defined in XML are used by the jobs registered by {@code <elasticjob:job-scanner>}.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(initializers = EmbedTestingServerInitializer.class, locations = "classpath:META-INF/scanner/jobScannerWithListenerBeanContext.xml")
class JobScannerWithListenerBeanTest {
    
    private static final String JOB_NAME = "beanListenerScannerJob";
    
    @Autowired
    private ApplicationContext applicationContext;
    
    @Autowired
    private ListenerRecorder recorder;
    
    @AfterAll
    static void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
    }
    
    @Test
    void assertScannedJobCallsListenerBeans() {
        applicationContext.getBean(JOB_NAME, OneOffJobBootstrap.class).execute();
        Awaitility.await().atMost(60L, TimeUnit.SECONDS).until(() -> recorder.getRecords().contains("beanDistributeOnceListener:last-completed:" + JOB_NAME));
        assertThat(recorder.getRecords(), contains("beanListener:before:" + JOB_NAME, "beanDistributeOnceListener:last-started:" + JOB_NAME,
                "beanListener:after:" + JOB_NAME, "beanDistributeOnceListener:last-completed:" + JOB_NAME));
    }
}
