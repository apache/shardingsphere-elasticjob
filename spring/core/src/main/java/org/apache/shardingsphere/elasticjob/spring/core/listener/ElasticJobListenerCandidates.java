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

package org.apache.shardingsphere.elasticjob.spring.core.listener;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Collection;
import java.util.stream.Collectors;

/**
 * Listener candidates of a job, which are the {@link ElasticJobListener} beans of a Spring container.
 *
 * <p>
 * A job listener type is resolved to the candidate that matches it, and to the listener loaded by SPI if no candidate matches it.
 * The candidates are not attached to the jobs automatically, a job uses a candidate only if its type is one of the job listener types of the job.
 * </p>
 *
 * <p>
 * The candidates are collected for each job, so a bean of prototype scope is a new instance of each job.
 * A {@link AbstractDistributeOnceElasticJobListener} needs that, because an instance can only serve one job.
 * </p>
 *
 * <p>
 * A bean wrapped by a Spring AOP proxy is a candidate as the proxy, so that the advices apply to the calls of the job.
 * A distribute once listener is the exception, its target is the candidate instead.
 * The state of the listener is in its fields and its final methods use them, so a CGLIB proxy, which has none of the state, fails to call them.
 * And a JDK dynamic proxy is not an instance of {@link AbstractDistributeOnceElasticJobListener}, so the job cannot bind its guarantee service.
 * </p>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ElasticJobListenerCandidates {
    
    /**
     * Get the listener candidates of a job.
     *
     * @param listenerProvider provider of the {@link ElasticJobListener} beans, whose beans of prototype scope are created by each call
     * @return listener candidates in the order of the beans
     * @throws IllegalStateException if a distribute once listener is wrapped by a proxy whose target cannot be determined
     */
    public static Collection<ElasticJobListener> getCandidates(final ObjectProvider<ElasticJobListener> listenerProvider) {
        return listenerProvider.orderedStream().map(ElasticJobListenerCandidates::getCandidate).collect(Collectors.toList());
    }
    
    private static ElasticJobListener getCandidate(final ElasticJobListener listener) {
        if (!AopUtils.isAopProxy(listener) || !AbstractDistributeOnceElasticJobListener.class.isAssignableFrom(AopUtils.getTargetClass(listener))) {
            return listener;
        }
        Object result = listener;
        while (AopUtils.isAopProxy(result)) {
            Object target = AopProxyUtils.getSingletonTarget(result);
            if (null == target) {
                throw new IllegalStateException(String.format("The distribute once listener `%s` is wrapped by an AOP proxy whose target is not a singleton, for example a scoped proxy, "
                        + "so the job cannot use it. Do not proxy the listener bean, or create a bean of the listener for each job.", AopUtils.getTargetClass(listener).getName()));
            }
            result = target;
        }
        return (AbstractDistributeOnceElasticJobListener) result;
    }
}
