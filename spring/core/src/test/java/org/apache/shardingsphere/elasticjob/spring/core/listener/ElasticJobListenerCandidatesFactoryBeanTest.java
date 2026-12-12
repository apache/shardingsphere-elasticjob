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

import com.google.common.collect.Lists;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import java.util.List;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ElasticJobListenerCandidatesFactoryBeanTest {
    
    @Test
    void assertGetObjectType() {
        assertThat(new ElasticJobListenerCandidatesFactoryBean().getObjectType(), is(Iterable.class));
    }
    
    @Test
    void assertIsNotSingleton() {
        assertFalse(new ElasticJobListenerCandidatesFactoryBean().isSingleton());
    }
    
    @Test
    void assertGetObjectWithoutListenerBeans() {
        assertFalse(createFactoryBean(new DefaultListableBeanFactory()).getObject().iterator().hasNext());
    }
    
    @Test
    void assertGetObjectWithListenerBeans() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        Listener singleton = new Listener();
        beanFactory.registerSingleton("singletonListener", singleton);
        beanFactory.registerBeanDefinition("prototypeListener", BeanDefinitionBuilder.genericBeanDefinition(Listener.class).setScope(BeanDefinition.SCOPE_PROTOTYPE).getBeanDefinition());
        ElasticJobListenerCandidatesFactoryBean factoryBean = createFactoryBean(beanFactory);
        assertCandidatesOfTwoJobs(Lists.newArrayList(factoryBean.getObject()), Lists.newArrayList(factoryBean.getObject()), singleton);
    }
    
    @Test
    void assertBeanDefinitionOfFactoryBeanAsConstructorArgumentOfBootstraps() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        Listener singleton = new Listener();
        beanFactory.registerSingleton("singletonListener", singleton);
        beanFactory.registerBeanDefinition("prototypeListener", BeanDefinitionBuilder.genericBeanDefinition(Listener.class).setScope(BeanDefinition.SCOPE_PROTOTYPE).getBeanDefinition());
        for (String each : new String[]{"firstBootstrap", "secondBootstrap"}) {
            beanFactory.registerBeanDefinition(each, BeanDefinitionBuilder.genericBeanDefinition(CandidatesHolder.class)
                    .addConstructorArgValue(BeanDefinitionBuilder.genericBeanDefinition(ElasticJobListenerCandidatesFactoryBean.class).getBeanDefinition()).getBeanDefinition());
        }
        assertCandidatesOfTwoJobs(Lists.newArrayList(beanFactory.getBean("firstBootstrap", CandidatesHolder.class).getCandidates()),
                Lists.newArrayList(beanFactory.getBean("secondBootstrap", CandidatesHolder.class).getCandidates()), singleton);
    }
    
    private void assertCandidatesOfTwoJobs(final List<? extends ElasticJobListener> first, final List<? extends ElasticJobListener> second, final Listener singleton) {
        assertThat(first, hasSize(2));
        assertThat(second, hasSize(2));
        assertTrue(first.stream().anyMatch(each -> each == singleton));
        assertTrue(second.stream().anyMatch(each -> each == singleton));
        assertThat(getPrototypeInstance(first, singleton), not(sameInstance(getPrototypeInstance(second, singleton))));
    }
    
    private ElasticJobListener getPrototypeInstance(final List<? extends ElasticJobListener> candidates, final Listener singleton) {
        return candidates.stream().filter(each -> each != singleton).findFirst().orElseThrow(IllegalStateException::new);
    }
    
    private ElasticJobListenerCandidatesFactoryBean createFactoryBean(final DefaultListableBeanFactory beanFactory) {
        ElasticJobListenerCandidatesFactoryBean result = new ElasticJobListenerCandidatesFactoryBean();
        result.setBeanFactory(beanFactory);
        return result;
    }
    
    @RequiredArgsConstructor
    @Getter
    public static class CandidatesHolder {
        
        private final Iterable<? extends ElasticJobListener> candidates;
    }
    
    public static class Listener implements ElasticJobListener {
        
        @Override
        public void beforeJobExecuted(final ShardingContexts shardingContexts) {
        }
        
        @Override
        public void afterJobExecuted(final ShardingContexts shardingContexts) {
        }
        
        @Override
        public String getType() {
            return "listener";
        }
    }
}
