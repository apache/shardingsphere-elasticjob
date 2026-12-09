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

import com.google.common.base.Strings;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.spring.namespace.job.tag.JobBeanDefinitionTag;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.core.io.ClassPathResource;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobBeanDefinitionParserFixedRateMillisTest {
    
    private DefaultListableBeanFactory beanFactory;
    
    @BeforeEach
    void setUp() {
        beanFactory = new DefaultListableBeanFactory();
        new XmlBeanDefinitionReader(beanFactory).loadBeanDefinitions(new ClassPathResource("META-INF/job/parserFixedRate.xml"));
    }
    
    @Test
    void assertFixedRateMillisAttributeName() {
        assertEquals("fixed-rate-millis", JobBeanDefinitionTag.FIXED_RATE_MILLIS_ATTRIBUTE);
    }
    
    @Test
    void assertJobWithFixedRateMillisIsScheduleJob() {
        BeanDefinition actual = beanFactory.getBeanDefinition("fixedRateJob");
        assertThat(actual.getBeanClassName(), is(ScheduleJobBootstrap.class.getName()));
        assertThat(actual.getInitMethodName(), is("schedule"));
        assertThat(getFixedRateMillisPropertyValue(actual), is("90000"));
        JobConfiguration jobConfig = createJobConfiguration(actual);
        assertThat(jobConfig.getFixedRateMillis(), is(90_000L));
        assertTrue(Strings.isNullOrEmpty(jobConfig.getCron()));
        assertTrue(jobConfig.isSchedule());
    }
    
    @Test
    void assertJobWithCronIsScheduleJob() {
        BeanDefinition actual = beanFactory.getBeanDefinition("cronJob");
        assertThat(actual.getBeanClassName(), is(ScheduleJobBootstrap.class.getName()));
        assertThat(actual.getInitMethodName(), is("schedule"));
        assertThat(getFixedRateMillisPropertyValue(actual), is("0"));
        assertThat(createJobConfiguration(actual).getFixedRateMillis(), is(0L));
        assertThat(createJobConfiguration(actual).getCron(), is("0/5 * * * * ?"));
    }
    
    @Test
    void assertJobWithoutCronAndFixedRateMillisIsOneOffJob() {
        BeanDefinition actual = beanFactory.getBeanDefinition("oneOffJob");
        assertThat(actual.getBeanClassName(), is(OneOffJobBootstrap.class.getName()));
        assertNull(actual.getInitMethodName());
        assertThat(createJobConfiguration(actual).getFixedRateMillis(), is(0L));
    }
    
    @Test
    void assertJobWithZeroFixedRateMillisIsOneOffJob() {
        BeanDefinition actual = beanFactory.getBeanDefinition("zeroFixedRateJob");
        assertThat(actual.getBeanClassName(), is(OneOffJobBootstrap.class.getName()));
        assertNull(actual.getInitMethodName());
    }
    
    @Test
    void assertJobWithPlaceholderOfFixedRateMillisIsScheduleJob() {
        BeanDefinition actual = beanFactory.getBeanDefinition("placeholderFixedRateJob");
        assertThat(actual.getBeanClassName(), is(ScheduleJobBootstrap.class.getName()));
        assertThat(actual.getInitMethodName(), is("schedule"));
        assertThat(getFixedRateMillisPropertyValue(actual), is("${fixedRateMillis}"));
    }
    
    @Test
    void assertJobWithCronAndFixedRateMillisFailsToBuildJobConfiguration() {
        BeanDefinition actual = beanFactory.getBeanDefinition("bothJob");
        assertThat(actual.getBeanClassName(), is(ScheduleJobBootstrap.class.getName()));
        BeanCreationException exception = assertThrows(BeanCreationException.class, () -> createJobConfiguration(actual));
        assertTrue(exception.getMostSpecificCause().getMessage().contains("mutually exclusive"));
    }
    
    private BeanDefinition getJobConfigurationBeanDefinition(final BeanDefinition jobBootstrapBeanDefinition) {
        return (BeanDefinition) jobBootstrapBeanDefinition.getConstructorArgumentValues().getIndexedArgumentValue(2, null).getValue();
    }
    
    private Object getFixedRateMillisPropertyValue(final BeanDefinition jobBootstrapBeanDefinition) {
        return getJobConfigurationBeanDefinition(jobBootstrapBeanDefinition).getPropertyValues().getPropertyValue("fixedRateMillis").getValue();
    }
    
    private JobConfiguration createJobConfiguration(final BeanDefinition jobBootstrapBeanDefinition) {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerBeanDefinition("jobConfiguration", getJobConfigurationBeanDefinition(jobBootstrapBeanDefinition));
        return factory.getBean("jobConfiguration", JobConfiguration.class);
    }
}
