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
import org.apache.shardingsphere.elasticjob.spring.namespace.EmbedTestingServerInitializer;
import org.apache.shardingsphere.elasticjob.spring.namespace.fixture.listenerbean.CreationCountingBeanListener;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Verifies that a job without listener types does not create the listener beans of the container.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(initializers = EmbedTestingServerInitializer.class, locations = "classpath:META-INF/job/withUnusedListenerBean.xml")
class JobSpringNamespaceWithUnusedListenerBeanTest {
    
    private static final String JOB_NAME = "oneOffJobWithoutListeners";
    
    @Autowired
    private ApplicationContext applicationContext;
    
    @AfterAll
    static void tearDown() {
        JobRegistry.getInstance().shutdown(JOB_NAME);
    }
    
    @Test
    void assertListenerBeansAreNotCreated() {
        assertNotNull(applicationContext.getBean(JOB_NAME, OneOffJobBootstrap.class));
        assertThat(CreationCountingBeanListener.getCreatedCount(), is(0));
    }
}
