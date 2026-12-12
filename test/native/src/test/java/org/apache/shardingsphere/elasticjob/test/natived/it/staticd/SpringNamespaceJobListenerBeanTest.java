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

import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.test.natived.commons.listener.NativeListenerRecorder;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledInNativeImage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportResource;
import org.springframework.test.annotation.DirtiesContext;

import java.time.Duration;

/**
 * Verifies that the {@code ElasticJobListener} beans defined in XML are used by the jobs of the Spring Namespace under GraalVM Native Image,
 * both by {@code elasticjob:job} and by the jobs registered by {@code elasticjob:job-scanner}.
 *
 * <p>The context has no auto-configuration and no web environment, as in {@link SpringNamespaceJobScannerTest}.</p>
 */
@DirtiesContext
@SpringBootTest(classes = SpringNamespaceJobListenerBeanTest.TestApp.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledInNativeImage
class SpringNamespaceJobListenerBeanTest {
    
    @Autowired
    private ApplicationContext applicationContext;
    
    @Autowired
    private NativeListenerRecorder recorder;
    
    @Test
    void assertListenerBeanOfNamespaceJob() {
        applicationContext.getBean("namespaceNativeListenerBeanJob", OneOffJobBootstrap.class).execute();
        Awaitility.await().atMost(Duration.ofSeconds(60)).until(() -> recorder.contains("before:namespaceNativeListenerBeanJob") && recorder.contains("after:namespaceNativeListenerBeanJob"));
    }
    
    @Test
    void assertListenerBeanOfScannedJob() {
        applicationContext.getBean("scannerListenerBeanJob", OneOffJobBootstrap.class).execute();
        Awaitility.await().atMost(Duration.ofSeconds(60)).until(() -> recorder.contains("before:scannerListenerBeanJob") && recorder.contains("after:scannerListenerBeanJob"));
    }
    
    @Configuration(proxyBeanMethods = false)
    @ImportResource("classpath:META-INF/native-namespace/job-listener-bean.xml")
    static class TestApp {
    }
}
