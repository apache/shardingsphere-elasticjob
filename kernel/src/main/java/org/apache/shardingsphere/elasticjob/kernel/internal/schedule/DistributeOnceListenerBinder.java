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

package org.apache.shardingsphere.elasticjob.kernel.internal.schedule;

import com.google.common.collect.MapMaker;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.guarantee.GuaranteeService;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Collectors;

/**
 * Distribute once listener binder.
 *
 * <p>
 * A distribute once listener keeps the state of one job: the guarantee service of the job and the monitors that the threads of the job wait on.
 * So an instance can only serve one job. Listeners loaded by SPI are new instances of each job, but a listener candidate passed in by the caller,
 * for example a singleton bean of a Spring container, can be requested by several jobs, which is rejected here.
 * </p>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class DistributeOnceListenerBinder {
    
    private static final ConcurrentMap<AbstractDistributeOnceElasticJobListener, String> BOUND_JOB_NAMES = new MapMaker().weakKeys().makeMap();
    
    /**
     * Bind the distribute once listeners to a job.
     *
     * <p>
     * An instance that is bound to the job already can be bound to it again, for example after the job is created again with the same name.
     * </p>
     *
     * @param jobName job name
     * @param listeners listeners of the job
     * @param guaranteeService guarantee service of the job
     * @return listeners which were not bound to the job before
     * @throws JobConfigurationException if a listener is bound to another job
     */
    static Collection<AbstractDistributeOnceElasticJobListener> bind(final String jobName, final Collection<ElasticJobListener> listeners, final GuaranteeService guaranteeService) {
        Collection<AbstractDistributeOnceElasticJobListener> distributeOnceListeners = listeners.stream()
                .filter(AbstractDistributeOnceElasticJobListener.class::isInstance).map(AbstractDistributeOnceElasticJobListener.class::cast).collect(Collectors.toList());
        List<AbstractDistributeOnceElasticJobListener> newlyBound = new ArrayList<>(distributeOnceListeners.size());
        for (AbstractDistributeOnceElasticJobListener each : distributeOnceListeners) {
            String boundJobName = BOUND_JOB_NAMES.putIfAbsent(each, jobName);
            if (null == boundJobName) {
                newlyBound.add(each);
            } else if (!jobName.equals(boundJobName)) {
                newlyBound.forEach(listener -> BOUND_JOB_NAMES.remove(listener, jobName));
                throw new JobConfigurationException("Distribute once listener `%s` of type `%s` is bound to job `%s`, it cannot be used by job `%s` at the same time. "
                        + "Create an instance of the listener for each job, for example set the scope of the listener bean to `prototype` in a Spring container.",
                        each.getClass().getName(), each.getType(), boundJobName, jobName);
            }
        }
        distributeOnceListeners.forEach(each -> each.setGuaranteeService(guaranteeService));
        return newlyBound;
    }
    
    /**
     * Release the distribute once listeners of a job, so that they can be bound to another job.
     *
     * @param jobName job name
     * @param listeners listeners of the job
     */
    static void release(final String jobName, final Collection<? extends ElasticJobListener> listeners) {
        listeners.stream().filter(AbstractDistributeOnceElasticJobListener.class::isInstance).forEach(each -> BOUND_JOB_NAMES.remove(each, jobName));
    }
}
