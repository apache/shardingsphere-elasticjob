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

package org.apache.shardingsphere.elasticjob.spring.namespace.job.parser;

import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.spring.core.listener.ElasticJobListenerCandidatesFactoryBean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConstructorArgumentValues;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.core.io.ClassPathResource;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.emptyArray;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class JobBeanDefinitionParserListenerTypesTest {
    
    private DefaultListableBeanFactory beanFactory;
    
    @BeforeEach
    void setUp() {
        beanFactory = new DefaultListableBeanFactory();
        new XmlBeanDefinitionReader(beanFactory).loadBeanDefinitions(new ClassPathResource("META-INF/job/parser/listenerTypes.xml"));
    }
    
    @Test
    void assertListenerTypesAreTrimmedAndEmptyTypesAreIgnored() {
        assertThat(getJobListenerTypes("spacedTypesJob"), is(new String[]{"a", "b", "c"}));
        assertThat(getJobListenerTypes("singleTypeJob"), is(new String[]{"a"}));
        assertThat(getJobListenerTypes("typedJob"), is(new String[]{"a", "b"}));
    }
    
    @Test
    void assertWithoutListenerTypes() {
        assertThat(getJobListenerTypes("emptyTypesJob"), emptyArray());
        assertThat(getJobListenerTypes("noTypesJob"), emptyArray());
    }
    
    @Test
    void assertListenerCandidatesBeanDefinitionIsConstructorArgumentOfBootstrap() {
        assertThat(beanFactory.getBeanDefinition("spacedTypesJob").getBeanClassName(), is(ScheduleJobBootstrap.class.getName()));
        assertThat(beanFactory.getBeanDefinition("singleTypeJob").getBeanClassName(), is(OneOffJobBootstrap.class.getName()));
        for (String each : new String[]{"spacedTypesJob", "singleTypeJob", "typedJob"}) {
            ConstructorArgumentValues args = beanFactory.getBeanDefinition(each).getConstructorArgumentValues();
            assertThat(args.getArgumentCount(), is(4));
            Object candidates = args.getIndexedArgumentValue(3, null).getValue();
            assertInstanceOf(BeanDefinition.class, candidates);
            assertThat(((BeanDefinition) candidates).getBeanClassName(), is(ElasticJobListenerCandidatesFactoryBean.class.getName()));
        }
    }
    
    private String[] getJobListenerTypes(final String beanName) {
        Object jobConfigBeanDefinition = beanFactory.getBeanDefinition(beanName).getConstructorArgumentValues().getIndexedArgumentValue(2, null).getValue();
        assertInstanceOf(BeanDefinition.class, jobConfigBeanDefinition);
        return (String[]) ((BeanDefinition) jobConfigBeanDefinition).getPropertyValues().get("jobListenerTypes");
    }
}
