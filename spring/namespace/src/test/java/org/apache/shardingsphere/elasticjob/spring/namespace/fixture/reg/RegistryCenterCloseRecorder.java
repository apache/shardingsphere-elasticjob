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

package org.apache.shardingsphere.elasticjob.spring.namespace.fixture.reg;

import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.springframework.context.support.GenericApplicationContext;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Records which jobs were still running at the moment the wrapped registry center was closed.
 */
public final class RegistryCenterCloseRecorder {
    
    private final List<String> jobNames;
    
    private volatile boolean closed;
    
    private volatile List<String> jobsRunningWhenClosed = Collections.emptyList();
    
    public RegistryCenterCloseRecorder(final String... jobNames) {
        this.jobNames = Arrays.asList(jobNames);
    }
    
    /**
     * Register the registry center to the application context in the same way as the namespace does: with the init method and the destroy method.
     *
     * @param context application context
     * @param beanName bean name of the registry center
     * @param regCenter registry center
     */
    public void register(final GenericApplicationContext context, final String beanName, final CoordinatorRegistryCenter regCenter) {
        context.registerBean(beanName, CoordinatorRegistryCenter.class, () -> wrap(regCenter), definition -> {
            definition.setInitMethodName("init");
            definition.setDestroyMethodName("close");
        });
    }
    
    private CoordinatorRegistryCenter wrap(final CoordinatorRegistryCenter regCenter) {
        return (CoordinatorRegistryCenter) Proxy.newProxyInstance(CoordinatorRegistryCenter.class.getClassLoader(), new Class<?>[]{CoordinatorRegistryCenter.class}, (proxy, method, args) -> {
            if ("close".equals(method.getName())) {
                jobsRunningWhenClosed = jobNames.stream().filter(each -> !JobRegistry.getInstance().isShutdown(each)).collect(Collectors.toList());
                closed = true;
            }
            try {
                return method.invoke(regCenter, args);
            } catch (final InvocationTargetException ex) {
                throw ex.getCause();
            }
        });
    }
    
    /**
     * Judge whether the registry center has been closed.
     *
     * @return registry center has been closed or not
     */
    public boolean isClosed() {
        return closed;
    }
    
    /**
     * Get the jobs which were not shut down when the registry center was closed.
     *
     * @return names of the jobs which were still running
     */
    public List<String> getJobsRunningWhenClosed() {
        return jobsRunningWhenClosed;
    }
}
