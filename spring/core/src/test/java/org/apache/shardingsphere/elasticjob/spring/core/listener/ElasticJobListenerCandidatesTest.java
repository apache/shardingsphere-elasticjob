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

import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.UnusableElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.junit.jupiter.api.Test;
import org.springframework.aop.TargetSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ElasticJobListenerCandidatesTest {
    
    @Test
    void assertGetCandidatesWithoutListenerBeans() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.refresh();
            assertFalse(ElasticJobListenerCandidates.getCandidates(context.getBeanFactory()).iterator().hasNext());
        }
    }
    
    @Test
    void assertGetCandidatesDoesNotCreateBeansBeforeTheyAreIterated() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        AtomicInteger createdCount = new AtomicInteger();
        beanFactory.registerBeanDefinition("listener", BeanDefinitionBuilder.genericBeanDefinition(PlainListener.class, () -> {
            createdCount.incrementAndGet();
            return new PlainListener("plain");
        }).setScope(BeanDefinition.SCOPE_PROTOTYPE).getBeanDefinition());
        Iterable<ElasticJobListener> actual = ElasticJobListenerCandidates.getCandidates(beanFactory);
        assertThat(createdCount.get(), is(0));
        actual.iterator();
        assertThat(createdCount.get(), is(1));
    }
    
    @Test
    void assertGetCandidatesOfAllListenerBeans() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(SeveralListenerConfiguration.class)) {
            assertThat(StreamSupport.stream(ElasticJobListenerCandidates.getCandidates(context.getBeanFactory()).spliterator(), false)
                    .map(each -> (String) each.getType()).collect(Collectors.toList()), containsInAnyOrder("first", "second"));
        }
    }
    
    @Test
    void assertGetCandidatesWithoutBeansExcludedFromAutowiring() {
        DefaultListableBeanFactory parent = new DefaultListableBeanFactory();
        parent.registerBeanDefinition("excludedOfParent", createListenerDefinition(false));
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory(parent);
        beanFactory.registerBeanDefinition("excluded", createListenerDefinition(false));
        beanFactory.registerBeanDefinition("included", createListenerDefinition(true));
        assertThat(getAll(beanFactory), contains(sameInstance(beanFactory.getBean("included"))));
    }
    
    @Test
    void assertGetCandidatesOfParentBeanFactory() {
        DefaultListableBeanFactory parent = new DefaultListableBeanFactory();
        PlainListener listener = new PlainListener("plain");
        parent.registerSingleton("listener", listener);
        assertThat(getAll(new DefaultListableBeanFactory(parent)), contains(sameInstance(listener)));
    }
    
    @Test
    void assertGetCandidatesWithoutScopedTarget() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        PlainListener listener = new PlainListener("plain");
        beanFactory.registerSingleton("listener", listener);
        beanFactory.registerSingleton("scopedTarget.listener", new PlainListener("plain"));
        assertThat(getAll(beanFactory), contains(sameInstance(listener)));
    }
    
    @Test
    void assertGetCandidatesWithoutNullBeans() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(NullListenerConfiguration.class)) {
            assertFalse(ElasticJobListenerCandidates.getCandidates(context.getBeanFactory()).iterator().hasNext());
        }
    }
    
    @Test
    void assertGetCandidatesOfSingletonBeanReturnsTheSameInstance() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(SingletonListenerConfiguration.class)) {
            assertThat(getFirst(context.getBeanFactory()), sameInstance(getFirst(context.getBeanFactory())));
        }
    }
    
    @Test
    void assertGetCandidatesOfPrototypeBeanReturnsNewInstanceOfEachIteration() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(PrototypeListenerConfiguration.class)) {
            Iterable<ElasticJobListener> candidates = ElasticJobListenerCandidates.getCandidates(context.getBeanFactory());
            ElasticJobListener first = candidates.iterator().next();
            ElasticJobListener second = candidates.iterator().next();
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
        assertThat(getFirst(createBeanFactory(proxy)), sameInstance(proxy));
    }
    
    @Test
    void assertGetCandidatesKeepsJdkProxyOfPlainListener() {
        ElasticJobListener proxy = createProxy(new PlainListener("plain"), false);
        assertTrue(AopUtils.isJdkDynamicProxy(proxy));
        assertThat(getFirst(createBeanFactory(proxy)), sameInstance(proxy));
    }
    
    @Test
    void assertGetCandidatesUnwrapsCglibProxyOfDistributeOnceListener() {
        DistributeOnceListener target = new DistributeOnceListener();
        ElasticJobListener proxy = createProxy(target, true);
        assertTrue(AopUtils.isCglibProxy(proxy));
        assertThat(getFirst(createBeanFactory(proxy)), sameInstance(target));
    }
    
    @Test
    void assertGetCandidatesUnwrapsJdkProxyOfDistributeOnceListener() {
        DistributeOnceListener target = new DistributeOnceListener();
        ElasticJobListener proxy = createProxy(target, false);
        assertTrue(AopUtils.isJdkDynamicProxy(proxy));
        assertFalse(proxy instanceof AbstractDistributeOnceElasticJobListener);
        assertThat(getFirst(createBeanFactory(proxy)), sameInstance(target));
    }
    
    @Test
    void assertGetCandidatesUnwrapsNestedProxiesOfDistributeOnceListener() {
        DistributeOnceListener target = new DistributeOnceListener();
        ElasticJobListener proxy = createProxy(createProxy(target, true), false);
        assertThat(getFirst(createBeanFactory(proxy)), sameInstance(target));
    }
    
    @Test
    void assertGetCandidatesUnwrapsNestedJdkProxiesOfDistributeOnceListener() {
        DistributeOnceListener target = new DistributeOnceListener();
        ElasticJobListener proxy = createProxy(createProxy(target, false), false);
        assertThat(getFirst(createBeanFactory(proxy)), sameInstance(target));
    }
    
    @Test
    void assertGetCandidatesWithProxyOfDistributeOnceListenerWithoutSingletonTarget() {
        ProxyFactory proxyFactory = new ProxyFactory();
        proxyFactory.setTargetSource(new NewTargetEachTimeSource());
        proxyFactory.setProxyTargetClass(true);
        ElasticJobListener proxy = (ElasticJobListener) proxyFactory.getProxy();
        ElasticJobListener actual = getFirst(createBeanFactory(proxy));
        assertThat(actual, instanceOf(UnusableElasticJobListener.class));
        assertThat(actual.getType(), is("distributeOnce"));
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
        List<ElasticJobListener> actual = getAll(beanFactory);
        assertThat(actual.size(), is(2));
        assertThat(actual.get(0), sameInstance(plainProxy));
        assertThat(actual.get(1), sameInstance(target));
    }
    
    private ElasticJobListener getFirst(final ConfigurableListableBeanFactory beanFactory) {
        return ElasticJobListenerCandidates.getCandidates(beanFactory).iterator().next();
    }
    
    private List<ElasticJobListener> getAll(final ConfigurableListableBeanFactory beanFactory) {
        return StreamSupport.stream(ElasticJobListenerCandidates.getCandidates(beanFactory).spliterator(), false).collect(Collectors.toList());
    }
    
    private DefaultListableBeanFactory createBeanFactory(final ElasticJobListener... listeners) {
        DefaultListableBeanFactory result = new DefaultListableBeanFactory();
        for (int i = 0; i < listeners.length; i++) {
            result.registerSingleton("listener" + i, listeners[i]);
        }
        return result;
    }
    
    private BeanDefinition createListenerDefinition(final boolean autowireCandidate) {
        AbstractBeanDefinition result = BeanDefinitionBuilder.genericBeanDefinition(PlainListener.class).addConstructorArgValue("plain").getBeanDefinition();
        result.setAutowireCandidate(autowireCandidate);
        return result;
    }
    
    private ElasticJobListener createProxy(final ElasticJobListener target, final boolean proxyTargetClass) {
        ProxyFactory result = new ProxyFactory(target);
        result.setProxyTargetClass(proxyTargetClass);
        return (ElasticJobListener) result.getProxy();
    }
    
    @Configuration(proxyBeanMethods = false)
    static class SeveralListenerConfiguration {
        
        @Bean
        ElasticJobListener firstListener() {
            return new PlainListener("first");
        }
        
        @Bean
        ElasticJobListener secondListener() {
            return new PlainListener("second");
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class NullListenerConfiguration {
        
        @Bean
        ElasticJobListener nullListener() {
            return null;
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
