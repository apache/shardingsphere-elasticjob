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

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Elastic job listener resolver.
 *
 * <p>
 * The job listener types of a job configuration are resolved to the listeners of the job.
 * A type is resolved to the listener candidate that matches it first. The candidates are instances created by the caller,
 * for example the beans of a Spring container, so they can have dependencies injected.
 * If no candidate matches the type, the listener is loaded by SPI.
 * </p>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ElasticJobListenerResolver {
    
    /**
     * Resolve the listeners of a job.
     *
     * @param jobConfig effective job configuration, whose job listener types are resolved
     * @param candidates listener candidates, which are preferred to the listeners loaded by SPI
     * @return listeners of the job in the order of the job listener types
     * @throws JobConfigurationException if more than one candidate matches a job listener type
     */
    static Collection<ElasticJobListener> resolve(final JobConfiguration jobConfig, final Collection<? extends ElasticJobListener> candidates) {
        return jobConfig.getJobListenerTypes().stream()
                .map(each -> findCandidate(jobConfig.getJobName(), each, candidates).orElseGet(() -> TypedSPILoader.getService(ElasticJobListener.class, each))).collect(Collectors.toList());
    }
    
    private static Optional<ElasticJobListener> findCandidate(final String jobName, final String type, final Collection<? extends ElasticJobListener> candidates) {
        List<ElasticJobListener> matched = new ArrayList<>(1);
        for (ElasticJobListener each : candidates) {
            if (matchesType(type, each) && matched.stream().noneMatch(listener -> listener == each)) {
                matched.add(each);
            }
        }
        if (matched.size() > 1) {
            throw new JobConfigurationException("Job listener type `%s` of job `%s` is ambiguous, it matches more than one listener: %s. Keep only one listener for the type.",
                    type, jobName, matched.stream().map(each -> each.getClass().getName()).collect(Collectors.toList()));
        }
        return matched.stream().findFirst();
    }
    
    /**
     * Judge whether the listener matches the type in the same way as {@link TypedSPILoader}.
     *
     * <p>
     * The type of the listener ignores case, and the type aliases of the listener are case-sensitive.
     * </p>
     *
     * @param type job listener type
     * @param listener listener candidate
     * @return whether the listener matches the type
     */
    private static boolean matchesType(final String type, final ElasticJobListener listener) {
        Object listenerType = listener.getType();
        if (null == listenerType) {
            return false;
        }
        if (listenerType instanceof String) {
            return ((String) listenerType).equalsIgnoreCase(type) || listener.getTypeAliases().contains(type);
        }
        return listenerType.equals(type) || listener.getTypeAliases().contains(type);
    }
}
