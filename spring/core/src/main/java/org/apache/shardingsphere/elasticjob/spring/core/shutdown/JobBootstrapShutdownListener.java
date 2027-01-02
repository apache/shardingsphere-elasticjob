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

import lombok.Setter;
import org.apache.shardingsphere.elasticjob.bootstrap.JobBootstrap;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.ContextClosedEvent;

import java.util.Collection;
import java.util.Collections;

/**
 * Shuts the job bootstraps down as soon as their application context closes, and waits for their tracing events before the context destroys its beans.
 *
 * <p>
 * The destroy methods of the job bootstraps are not enough for the tracing events, as Spring may destroy the data source of the events before a bootstrap which does not
 * depend on it, and the events of a running execution are still to be written once its bootstrap is shut down. The waiting is done when the lifecycle beans of the lowest
 * phase are stopped, so that the beans of the higher phases, such as the web server, stop first. Stopping the context without closing it does not wait.
 * </p>
 */
@Setter
public final class JobBootstrapShutdownListener implements ApplicationListener<ContextClosedEvent>, ApplicationContextAware, SmartLifecycle {
    
    private ApplicationContext applicationContext;
    
    // Empty until the context closes.
    private volatile Collection<JobBootstrap> shutdownJobBootstraps = Collections.emptyList();
    
    /**
     * Register the listener, unless it is registered already.
     *
     * @param registry bean definition registry
     */
    public static void register(final BeanDefinitionRegistry registry) {
        String beanName = JobBootstrapShutdownListener.class.getName();
        if (!registry.containsBeanDefinition(beanName)) {
            registry.registerBeanDefinition(beanName, BeanDefinitionBuilder.rootBeanDefinition(JobBootstrapShutdownListener.class).getBeanDefinition());
        }
    }
    
    @Override
    public void onApplicationEvent(final ContextClosedEvent event) {
        // The event of a child context reaches the listeners of its parent too.
        if (event.getApplicationContext() == applicationContext) {
            shutdownJobBootstraps = JobBootstrapShutdown.shutdown(applicationContext);
        }
    }
    
    /**
     * Have the event published on the closing thread by an asynchronous event multicaster too, so that it is handled before the lifecycle beans are stopped.
     * Spring Framework 6.1 and later ask for it.
     *
     * @return false
     */
    public boolean supportsAsyncExecution() {
        return false;
    }
    
    @Override
    public void start() {
    }
    
    @Override
    public void stop() {
        JobBootstrapShutdown.awaitTracingEvents(shutdownJobBootstraps);
    }
    
    // Always true, so that stop() is called on close also if the context has been stopped before.
    @Override
    public boolean isRunning() {
        return true;
    }
    
    @Override
    public int getPhase() {
        return Integer.MIN_VALUE;
    }
}
