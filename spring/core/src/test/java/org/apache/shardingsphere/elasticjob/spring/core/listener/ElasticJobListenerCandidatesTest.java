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

import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.junit.jupiter.api.Test;
import org.springframework.aop.TargetSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.core.annotation.Order;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ElasticJobListenerCandidatesTest {
    
    @Test
    void assertGetCandidatesWithoutListenerBeans() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.refresh();
            assertTrue(ElasticJobListenerCandidates.getCandidates(context.getBeanProvider(ElasticJobListener.class)).isEmpty());
        }
    }
    
    @Test
    void assertGetCandidatesInOrderOfBeans() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(OrderedListenerConfiguration.class)) {
            assertThat(ElasticJobListenerCandidates.getCandidates(context.getBeanProvider(ElasticJobListener.class)).stream().map(each -> (String) each.getType()).collect(Collectors.toList()),
                    contains("first", "second", "unordered"));
        }
    }
    
    @Test
    void assertGetCandidatesOfSingletonBeanReturnsTheSameInstance() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(SingletonListenerConfiguration.class)) {
            ObjectProvider<ElasticJobListener> provider = context.getBeanProvider(ElasticJobListener.class);
            assertThat(getFirst(provider), sameInstance(getFirst(provider)));
        }
    }
    
    @Test
    void assertGetCandidatesOfPrototypeBeanReturnsNewInstanceOfEachCall() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(PrototypeListenerConfiguration.class)) {
            ObjectProvider<ElasticJobListener> provider = context.getBeanProvider(ElasticJobListener.class);
            ElasticJobListener first = getFirst(provider);
            ElasticJobListener second = getFirst(provider);
            assertThat(first, not(sameInstance(second)));
            assertThat(first.getClass(), is(DistributeOnceListener.class));
            assertThat(second.getClass(), is(DistributeOnceListener.class));
        }
    }
    
    @Test
    void assertGetCandidatesKeepsCglibProxyOfPlainListener() {
        PlainListener target = new PlainListener("plain");
        ElasticJobListener proxy = createProxy(target, true);
        assertTrue(AopUtils.isCglibProxy(proxy));
        assertThat(getFirst(createProvider(proxy)), sameInstance(proxy));
    }
    
    @Test
    void assertGetCandidatesKeepsJdkProxyOfPlainListener() {
        ElasticJobListener proxy = createProxy(new PlainListener("plain"), false);
        assertTrue(AopUtils.isJdkDynamicProxy(proxy));
        assertThat(getFirst(createProvider(proxy)), sameInstance(proxy));
    }
    
    @Test
    void assertGetCandidatesUnwrapsCglibProxyOfDistributeOnceListener() {
        DistributeOnceListener target = new DistributeOnceListener();
        ElasticJobListener proxy = createProxy(target, true);
        assertTrue(AopUtils.isCglibProxy(proxy));
        assertThat(getFirst(createProvider(proxy)), sameInstance(target));
    }
    
    @Test
    void assertGetCandidatesUnwrapsJdkProxyOfDistributeOnceListener() {
        DistributeOnceListener target = new DistributeOnceListener();
        ElasticJobListener proxy = createProxy(target, false);
        assertTrue(AopUtils.isJdkDynamicProxy(proxy));
        assertFalse(proxy instanceof AbstractDistributeOnceElasticJobListener);
        assertThat(getFirst(createProvider(proxy)), sameInstance(target));
    }
    
    @Test
    void assertGetCandidatesUnwrapsNestedProxiesOfDistributeOnceListener() {
        DistributeOnceListener target = new DistributeOnceListener();
        ElasticJobListener proxy = createProxy(createProxy(target, true), false);
        assertThat(getFirst(createProvider(proxy)), sameInstance(target));
    }
    
    @Test
    void assertGetCandidatesWithProxyOfDistributeOnceListenerWithoutSingletonTarget() {
        ProxyFactory proxyFactory = new ProxyFactory();
        proxyFactory.setTargetSource(new NewTargetEachTimeSource());
        proxyFactory.setProxyTargetClass(true);
        ElasticJobListener proxy = (ElasticJobListener) proxyFactory.getProxy();
        IllegalStateException actual = assertThrows(IllegalStateException.class, () -> ElasticJobListenerCandidates.getCandidates(createProvider(proxy)));
        assertThat(actual.getMessage(), containsString(DistributeOnceListener.class.getName()));
    }
    
    @Test
    void assertGetCandidatesWithMixedBeans() {
        PlainListener plain = new PlainListener("plain");
        DistributeOnceListener target = new DistributeOnceListener();
        ElasticJobListener plainProxy = createProxy(plain, true);
        ElasticJobListener distributeOnceProxy = createProxy(target, true);
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerSingleton("a", plainProxy);
        beanFactory.registerSingleton("b", distributeOnceProxy);
        List<ElasticJobListener> actual = new ArrayList<>(ElasticJobListenerCandidates.getCandidates(beanFactory.getBeanProvider(ElasticJobListener.class)));
        assertThat(actual.size(), is(2));
        assertThat(actual.get(0), sameInstance(plainProxy));
        assertThat(actual.get(1), sameInstance(target));
    }
    
    private ElasticJobListener getFirst(final ObjectProvider<ElasticJobListener> provider) {
        return ElasticJobListenerCandidates.getCandidates(provider).iterator().next();
    }
    
    private ObjectProvider<ElasticJobListener> createProvider(final ElasticJobListener... listeners) {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        for (int i = 0; i < listeners.length; i++) {
            beanFactory.registerSingleton("listener" + i, listeners[i]);
        }
        return beanFactory.getBeanProvider(ElasticJobListener.class);
    }
    
    private ElasticJobListener createProxy(final ElasticJobListener target, final boolean proxyTargetClass) {
        ProxyFactory result = new ProxyFactory(target);
        result.setProxyTargetClass(proxyTargetClass);
        return (ElasticJobListener) result.getProxy();
    }
    
    @Configuration(proxyBeanMethods = false)
    static class OrderedListenerConfiguration {
        
        @Bean
        ElasticJobListener unorderedListener() {
            return new PlainListener("unordered");
        }
        
        @Bean
        @Order(2)
        ElasticJobListener secondListener() {
            return new PlainListener("second");
        }
        
        @Bean
        @Order(1)
        ElasticJobListener firstListener() {
            return new PlainListener("first");
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class SingletonListenerConfiguration {
        
        @Bean
        ElasticJobListener singletonListener() {
            return new DistributeOnceListener();
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class PrototypeListenerConfiguration {
        
        @Bean
        @Scope("prototype")
        ElasticJobListener prototypeListener() {
            return new DistributeOnceListener();
        }
    }
    
    public static class PlainListener implements ElasticJobListener {
        
        private final String type;
        
        PlainListener(final String type) {
            this.type = type;
        }
        
        @Override
        public void beforeJobExecuted(final ShardingContexts shardingContexts) {
        }
        
        @Override
        public void afterJobExecuted(final ShardingContexts shardingContexts) {
        }
        
        @Override
        public String getType() {
            return type;
        }
    }
    
    public static class DistributeOnceListener extends AbstractDistributeOnceElasticJobListener {
        
        DistributeOnceListener() {
            super(1000L, 1000L);
        }
        
        @Override
        public void doBeforeJobExecutedAtLastStarted(final ShardingContexts shardingContexts) {
        }
        
        @Override
        public void doAfterJobExecutedAtLastCompleted(final ShardingContexts shardingContexts) {
        }
        
        @Override
        public String getType() {
            return "distributeOnce";
        }
    }
    
    private static final class NewTargetEachTimeSource implements TargetSource {
        
        @Override
        public Class<?> getTargetClass() {
            return DistributeOnceListener.class;
        }
        
        @Override
        public boolean isStatic() {
            return false;
        }
        
        @Override
        public Object getTarget() {
            return new DistributeOnceListener();
        }
        
        @Override
        public void releaseTarget(final Object target) {
        }
    }
}
