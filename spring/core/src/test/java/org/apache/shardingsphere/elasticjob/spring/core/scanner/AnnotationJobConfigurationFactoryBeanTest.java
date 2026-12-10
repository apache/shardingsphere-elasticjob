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

package org.apache.shardingsphere.elasticjob.spring.core.scanner;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobExtraConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.annotation.JobAnnotationBuilder;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spring.core.scanner.fixture.ScannerScheduleJob;
import org.junit.jupiter.api.Test;
import org.springframework.aop.MethodBeforeAdvice;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.samePropertyValuesAs;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnnotationJobConfigurationFactoryBeanTest {
    
    @Test
    void assertGetObjectType() {
        assertThat(new AnnotationJobConfigurationFactoryBean().getObjectType(), is(JobConfiguration.class));
    }
    
    @Test
    void assertGetObjectWithoutCustomizer() {
        JobConfiguration actual = createFactoryBean(new ScannerScheduleJob(), new DefaultListableBeanFactory()).getObject();
        assertThat(actual, samePropertyValuesAs(JobAnnotationBuilder.generateJobConfiguration(ScannerScheduleJob.class)));
        assertThat(actual.getJobName(), is("scheduledScannerJob"));
        assertThat(actual.getCron(), is("0/5 * * * * ?"));
        assertThat(actual.getShardingTotalCount(), is(3));
        assertTrue(actual.getExtraConfigurations().isEmpty());
    }
    
    @Test
    void assertGetObjectWithCustomizersInOrder() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(CustomizerConfiguration.class)) {
            JobConfiguration actual = createFactoryBean(new ScannerScheduleJob(), context.getDefaultListableBeanFactory()).getObject();
            assertThat(actual.getExtraConfigurations().stream().map(each -> ((NamedExtraConfiguration) each).getName()).collect(Collectors.toList()),
                    is(Arrays.asList("first", "second", "unordered")));
        }
    }
    
    @Test
    void assertGetObjectWithCustomizerSeesJobConfigurationOfJob() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerSingleton("customizer", (JobConfigurationCustomizer) jobConfig -> jobConfig.getExtraConfigurations().add(new NamedExtraConfiguration(jobConfig.getJobName())));
        JobConfiguration actual = createFactoryBean(new ScannerScheduleJob(), beanFactory).getObject();
        assertThat(((NamedExtraConfiguration) actual.getExtraConfigurations().iterator().next()).getName(), is("scheduledScannerJob"));
    }
    
    @Test
    void assertGetObjectOfJdkDynamicProxy() {
        SimpleJob proxy = (SimpleJob) new ProxyFactory(new ScannerScheduleJob()).getProxy();
        assertThat(createFactoryBean(proxy, new DefaultListableBeanFactory()).getObject().getJobName(), is("scheduledScannerJob"));
    }
    
    @Test
    void assertGetObjectOfCglibProxy() {
        ProxyFactory proxyFactory = new ProxyFactory(new ProxiedJob());
        proxyFactory.setProxyTargetClass(true);
        assertThat(createFactoryBean((ElasticJob) proxyFactory.getProxy(), new DefaultListableBeanFactory()).getObject().getJobName(), is("proxiedJob"));
    }
    
    @Test
    void assertGetObjectDoesNotCreatePrototypeJobBean() {
        AtomicInteger instances = new AtomicInteger();
        DefaultListableBeanFactory beanFactory = createPrototypeJobBeanFactory(instances);
        assertThat(createFactoryBean("prototypeJob", beanFactory).getObject().getJobName(), is("proxiedJob"));
        assertThat(instances.get(), is(0));
    }
    
    @Test
    void assertGetObjectOfPrototypeJdkDynamicProxy() {
        assertGetObjectOfPrototypeAopProxy(false);
    }
    
    @Test
    void assertGetObjectOfPrototypeCglibProxy() {
        assertGetObjectOfPrototypeAopProxy(true);
    }
    
    private void assertGetObjectOfPrototypeAopProxy(final boolean proxyTargetClass) {
        AtomicInteger instances = new AtomicInteger();
        DefaultListableBeanFactory beanFactory = createPrototypeJobBeanFactory(instances);
        DefaultAdvisorAutoProxyCreator autoProxyCreator = new DefaultAdvisorAutoProxyCreator();
        autoProxyCreator.setProxyTargetClass(proxyTargetClass);
        autoProxyCreator.setBeanFactory(beanFactory);
        beanFactory.addBeanPostProcessor(autoProxyCreator);
        beanFactory.registerSingleton("advisor", new DefaultPointcutAdvisor((MethodBeforeAdvice) (method, args, target) -> {
        }));
        // The job bootstrap gets the job bean before the job configuration is created.
        Object jobBean = beanFactory.getBean("prototypeJob");
        assertTrue(proxyTargetClass ? AopUtils.isCglibProxy(jobBean) : AopUtils.isJdkDynamicProxy(jobBean));
        assertThat(createFactoryBean("prototypeJob", beanFactory).getObject().getJobName(), is("proxiedJob"));
        assertThat(instances.get(), is(1));
    }
    
    private DefaultListableBeanFactory createPrototypeJobBeanFactory(final AtomicInteger instances) {
        DefaultListableBeanFactory result = new DefaultListableBeanFactory();
        result.registerBeanDefinition("prototypeJob", BeanDefinitionBuilder.genericBeanDefinition(ProxiedJob.class, () -> {
            instances.incrementAndGet();
            return new ProxiedJob();
        }).setScope(BeanDefinition.SCOPE_PROTOTYPE).getBeanDefinition());
        return result;
    }
    
    @Test
    void assertJobConfigurationBeanDefinitionCreatedByScanner() {
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
        new ClassPathJobScanner(registry).scan("org.apache.shardingsphere.elasticjob.spring.core.scanner.fixture");
        BeanDefinition jobConfigBeanDefinition = (BeanDefinition) registry.getBeanDefinition("scheduledScannerJob").getConstructorArgumentValues().getIndexedArgumentValue(2, null).getValue();
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerBeanDefinition("scannerScheduleJob", BeanDefinitionBuilder.genericBeanDefinition(ScannerScheduleJob.class).getBeanDefinition());
        beanFactory.registerBeanDefinition("jobConfigurationHolder",
                BeanDefinitionBuilder.genericBeanDefinition(JobConfigurationHolder.class).addConstructorArgValue(jobConfigBeanDefinition).getBeanDefinition());
        beanFactory.registerSingleton("customizer", (JobConfigurationCustomizer) jobConfig -> jobConfig.getExtraConfigurations().add(new NamedExtraConfiguration("customized")));
        JobConfiguration actual = beanFactory.getBean(JobConfigurationHolder.class).getJobConfig();
        assertThat(actual.getJobName(), is("scheduledScannerJob"));
        assertThat(actual.getExtraConfigurations().size(), is(1));
    }
    
    private AnnotationJobConfigurationFactoryBean createFactoryBean(final ElasticJob elasticJob, final DefaultListableBeanFactory beanFactory) {
        beanFactory.registerSingleton("elasticJob", elasticJob);
        return createFactoryBean("elasticJob", beanFactory);
    }
    
    private AnnotationJobConfigurationFactoryBean createFactoryBean(final String jobBeanName, final BeanFactory beanFactory) {
        AnnotationJobConfigurationFactoryBean result = new AnnotationJobConfigurationFactoryBean();
        result.setJobBeanName(jobBeanName);
        result.setBeanFactory(beanFactory);
        return result;
    }
    
    @Configuration(proxyBeanMethods = false)
    static class CustomizerConfiguration {
        
        @Bean
        JobConfigurationCustomizer unorderedCustomizer() {
            return jobConfig -> jobConfig.getExtraConfigurations().add(new NamedExtraConfiguration("unordered"));
        }
        
        @Bean
        @Order(2)
        JobConfigurationCustomizer secondCustomizer() {
            return jobConfig -> jobConfig.getExtraConfigurations().add(new NamedExtraConfiguration("second"));
        }
        
        @Bean
        @Order(1)
        JobConfigurationCustomizer firstCustomizer() {
            return jobConfig -> jobConfig.getExtraConfigurations().add(new NamedExtraConfiguration("first"));
        }
    }
    
    @RequiredArgsConstructor
    @Getter
    static class NamedExtraConfiguration implements JobExtraConfiguration {
        
        private final String name;
    }
    
    @RequiredArgsConstructor
    @Getter
    static class JobConfigurationHolder {
        
        private final JobConfiguration jobConfig;
    }
    
    @ElasticJobConfiguration(jobName = "proxiedJob", cron = "0/5 * * * * ?", shardingTotalCount = 1)
    public static class ProxiedJob implements SimpleJob {
        
        @Override
        public void execute(final ShardingContext shardingContext) {
        }
    }
}
