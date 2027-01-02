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

import lombok.Setter;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.internal.annotation.JobAnnotationBuilder;
import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;

/**
 * Factory bean of {@link JobConfiguration} generated from {@code @ElasticJobConfiguration} of a job bean.
 *
 * <p>
 * The configuration is generated from the target class of the job bean, which is the class of the job itself if the bean is a Spring AOP proxy.
 * The {@code String} attributes of the annotation, except {@code jobName}, are resolved with the embedded value resolver of the bean factory,
 * so that they can use {@code ${...}} placeholders. {@code jobName} is not resolved, because it is a bean name used at scan time.
 * Then it is customized by the {@link JobConfigurationCustomizer} beans of the Spring container.
 * The bean definition of this factory bean only refers to the job bean by name, so that Spring AOT can generate code for it.
 * The target class of a job bean that is not a singleton, for example of prototype scope, is determined without creating another instance of it.
 * </p>
 */
@Setter
public final class AnnotationJobConfigurationFactoryBean implements FactoryBean<JobConfiguration>, BeanFactoryAware {
    
    private String jobBeanName;
    
    private BeanFactory beanFactory;
    
    @Override
    public JobConfiguration getObject() {
        JobConfiguration result = JobAnnotationBuilder.generateJobConfiguration(getJobClass(), this::resolveEmbeddedValue);
        beanFactory.getBeanProvider(JobConfigurationCustomizer.class).orderedStream().forEach(each -> each.customize(result));
        return result;
    }
    
    // A bean factory which is not configurable has no embedded value resolver, so the annotation values are used as they are written.
    private String resolveEmbeddedValue(final String value) {
        return beanFactory instanceof ConfigurableListableBeanFactory ? ((ConfigurableListableBeanFactory) beanFactory).resolveEmbeddedValue(value) : value;
    }
    
    private Class<?> getJobClass() {
        // The singleton job bean is the instance that the job bootstrap uses, so getting it creates nothing.
        return beanFactory.isSingleton(jobBeanName) ? AopUtils.getTargetClass(beanFactory.getBean(jobBeanName))
                : AutoProxyUtils.determineTargetClass((ConfigurableListableBeanFactory) beanFactory, jobBeanName);
    }
    
    @Override
    public Class<?> getObjectType() {
        return JobConfiguration.class;
    }
}
