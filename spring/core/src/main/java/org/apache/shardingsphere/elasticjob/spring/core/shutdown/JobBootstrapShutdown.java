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

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.bootstrap.JobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.context.ApplicationContext;

import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.TimeUnit;

/**
 * Shutdown of the job bootstraps of an application context which closes.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
@Slf4j
public final class JobBootstrapShutdown {
    
    private static final long MAX_TRACING_WAIT_MILLIS = TimeUnit.SECONDS.toMillis(120L);
    
    /**
     * Shut down the job bootstraps. Their executions are interrupted, and not waited for.
     *
     * @param applicationContext application context
     * @return job bootstraps which have been shut down
     */
    public static Collection<JobBootstrap> shutdown(final ApplicationContext applicationContext) {
        return shutdownJobBootstraps(applicationContext);
    }
    
    /**
     * Wait for the tracing events of job bootstraps which have been shut down, at most 120 seconds in total.
     *
     * <p>
     * An interrupt status which the current thread has already does not end the waiting, while a later interruption ends the waiting for all of them.
     * </p>
     *
     * @param jobBootstraps job bootstraps
     */
    static void awaitTracingEvents(final Collection<JobBootstrap> jobBootstraps) {
        boolean interrupted = Thread.interrupted();
        try {
            long startNanos = System.nanoTime();
            for (JobBootstrap each : jobBootstraps) {
                each.awaitTracingEvents(MAX_TRACING_WAIT_MILLIS - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
    
    // Creating a lazy singleton here would register its job in the registry center while the context closes.
    // A bean which is not a singleton is looked up as before, as that also shuts down the scheduler of its job.
    private static Collection<JobBootstrap> shutdownJobBootstraps(final ApplicationContext applicationContext) {
        Collection<JobBootstrap> result = new ArrayList<>();
        SingletonBeanRegistry singletonBeanRegistry = (SingletonBeanRegistry) applicationContext.getAutowireCapableBeanFactory();
        for (String each : applicationContext.getBeanNamesForType(JobBootstrap.class, true, false)) {
            if (applicationContext.isSingleton(each) && !singletonBeanRegistry.containsSingleton(each)) {
                continue;
            }
            try {
                JobBootstrap jobBootstrap = applicationContext.getBean(each, JobBootstrap.class);
                result.add(jobBootstrap);
                jobBootstrap.shutdown();
            } catch (final BeansException ex) {
                log.warn("Failed to get job bootstrap `{}` to shut it down.", each, ex);
            } catch (final JobSystemException | RegException ex) {
                log.warn("Failed to shut down job bootstrap.", ex);
            }
        }
        return result;
    }
}
