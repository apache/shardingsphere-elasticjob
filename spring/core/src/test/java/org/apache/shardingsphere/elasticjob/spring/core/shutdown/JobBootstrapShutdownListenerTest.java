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

package org.apache.shardingsphere.elasticjob.spring.core.shutdown;

import org.apache.shardingsphere.elasticjob.bootstrap.JobBootstrap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.GenericApplicationContext;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class JobBootstrapShutdownListenerTest {
    
    @Mock
    private JobBootstrap jobBootstrap;
    
    private final GenericApplicationContext applicationContext = new GenericApplicationContext();
    
    private final JobBootstrapShutdownListener listener = new JobBootstrapShutdownListener();
    
    @BeforeEach
    void setUp() {
        applicationContext.refresh();
        applicationContext.getBeanFactory().registerSingleton("jobBootstrap", jobBootstrap);
        listener.setApplicationContext(applicationContext);
    }
    
    @AfterEach
    void tearDown() {
        applicationContext.close();
    }
    
    @Test
    void assertOnApplicationEvent() {
        listener.onApplicationEvent(new ContextClosedEvent(applicationContext));
        verify(jobBootstrap).shutdown();
        verify(jobBootstrap, never()).awaitTracingEvents(anyLong());
    }
    
    @Test
    void assertOnApplicationEventWithEventOfChildContext() {
        try (GenericApplicationContext child = new GenericApplicationContext(applicationContext)) {
            listener.onApplicationEvent(new ContextClosedEvent(child));
        }
        verify(jobBootstrap, never()).shutdown();
    }
    
    @Test
    void assertStop() {
        listener.onApplicationEvent(new ContextClosedEvent(applicationContext));
        listener.stop();
        verify(jobBootstrap).awaitTracingEvents(anyLong());
    }
}
