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

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.spring.core.listener.ElasticJobListenerCandidatesFactoryBean;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanDefinitionHolder;
import org.springframework.beans.factory.config.RuntimeBeanReference;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.context.annotation.ScannedGenericBeanDefinition;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ClassUtils;

import java.util.Objects;
import java.util.Set;

/**
 * A {@link ClassPathBeanDefinitionScanner} that registers job bootstraps by {@code basePackage}.
 *
 * <p>
 * A class which only has an annotation that is itself annotated with {@code @ElasticJobConfiguration} is not a job of the scan.
 * Schedule jobs (with {@code cron} or {@code fixedRateMillis}) are registered as {@link ScheduleJobBootstrap} with init method {@code schedule}.
 * A {@code cron} with {@code ${...}} placeholders is resolved with the {@code Environment} for this choice, so a placeholder with an empty default and no property gives a one-off job.
 * One-off jobs (without {@code cron} and {@code fixedRateMillis}) are registered as {@link OneOffJobBootstrap} without init method.
 * Both are registered with destroy method {@code shutdown}, because Spring does not infer the destroy method of a bean definition registered here.
 * They reference the registry center, so Spring shuts the jobs down before it closes the registry center when the application context is closed.
 * Only bean references are registered in the bean definition so that Spring AOT native images can generate code for them.
 * Job configuration is generated at runtime from {@link ElasticJobConfiguration} of the job bean by {@link AnnotationJobConfigurationFactoryBean}
 * (with superclass fallback for CGLIB proxies), and customized by the {@link JobConfigurationCustomizer} beans of the container.
 * The job listeners whose types are in {@code jobListenerTypes} of the annotation can be the {@code ElasticJobListener} beans of the container,
 * which are passed to the bootstrap by {@link ElasticJobListenerCandidatesFactoryBean}.
 * Registration is idempotent: a bootstrap whose {@code jobName} is already taken (e.g. equal to the scanned job bean name,
 * or already registered by AOT generated code at native runtime) is skipped. Therefore the {@code jobName} must differ
 * from the scanned job bean name.
 * Beans already registered (e.g. via {@code @Component} with ordinary component scanning) are reused:
 * the scanner still registers their bootstraps instead of skipping them.
 * </p>
 *
 * @see ScheduleJobBootstrap
 * @see OneOffJobBootstrap
 */
@Slf4j
public class ClassPathJobScanner extends ClassPathBeanDefinitionScanner {
    
    public ClassPathJobScanner(final BeanDefinitionRegistry registry) {
        super(registry, false);
    }
    
    /**
     * Calls the parent search that will search and register all the candidates by {@code ElasticJobConfiguration}.
     *
     * @param basePackages the packages to check for annotated classes
     */
    @Override
    protected Set<BeanDefinitionHolder> doScan(final String... basePackages) {
        // Without meta-annotations, as the job configuration is not read through them, so a job found through one would be a bean without a bootstrap.
        addIncludeFilter(new AnnotationTypeFilter(ElasticJobConfiguration.class, false));
        Set<BeanDefinitionHolder> beanDefinitions = super.doScan(basePackages);
        if (!beanDefinitions.isEmpty()) {
            processBeanDefinitions(beanDefinitions);
        }
        processAlreadyRegisteredBeans(basePackages);
        return beanDefinitions;
    }
    
    private void processBeanDefinitions(final Set<BeanDefinitionHolder> beanDefinitions) {
        for (BeanDefinitionHolder holder : beanDefinitions) {
            ScannedGenericBeanDefinition definition = (ScannedGenericBeanDefinition) holder.getBeanDefinition();
            Class<?> jobClass = loadClass(definition.getMetadata().getClassName());
            if (null == jobClass) {
                continue;
            }
            ElasticJobConfiguration jobAnnotation = findAnnotation(jobClass);
            if (null == jobAnnotation) {
                continue;
            }
            registerBootstrap(holder.getBeanName(), jobAnnotation);
        }
    }
    
    /**
     * Register bootstraps for job beans already present in the registry.
     *
     * <p>
     * With ordinary Spring Boot component scanning, a job class annotated with {@code @Component}
     * is registered before {@link JobScannerConfiguration} runs. {@code super.doScan} then skips it
     * via {@code checkCandidate}, so no bootstrap would be created. This pass reuses the existing
     * job bean name and registers the missing bootstrap.
     * </p>
     *
     * @param basePackages the packages to check for annotated classes
     */
    private void processAlreadyRegisteredBeans(final String... basePackages) {
        BeanDefinitionRegistry registry = getRegistry();
        for (String beanName : registry.getBeanDefinitionNames()) {
            BeanDefinition beanDefinition = registry.getBeanDefinition(beanName);
            String className = beanDefinition.getBeanClassName();
            if (null == className && beanDefinition instanceof AbstractBeanDefinition
                    && ((AbstractBeanDefinition) beanDefinition).hasBeanClass()) {
                className = ((AbstractBeanDefinition) beanDefinition).getBeanClass().getName();
            }
            if (null == className || !isInBasePackages(className, basePackages)) {
                continue;
            }
            // Skip bootstraps registered above. They reference job beans and their class has no job annotation.
            if (OneOffJobBootstrap.class.getName().equals(className) || ScheduleJobBootstrap.class.getName().equals(className)) {
                continue;
            }
            // A bean definition which holds its class may have it from a class loader which the one of the scan cannot see.
            Class<?> jobClass = beanDefinition instanceof AbstractBeanDefinition && ((AbstractBeanDefinition) beanDefinition).hasBeanClass()
                    ? ((AbstractBeanDefinition) beanDefinition).getBeanClass()
                    : loadClass(className);
            if (null == jobClass) {
                continue;
            }
            ElasticJobConfiguration jobAnnotation = findAnnotation(jobClass);
            if (null == jobAnnotation) {
                continue;
            }
            if (registry.containsBeanDefinition(jobAnnotation.jobName())) {
                continue;
            }
            registerBootstrap(beanName, jobAnnotation);
        }
    }
    
    // The class is loaded by the class loader which the scan finds it with, and is not initialized.
    private Class<?> loadClass(final String className) {
        try {
            return ClassUtils.forName(className, getResourceLoader().getClassLoader());
        } catch (final ClassNotFoundException ex) {
            log.warn("Cannot load class '{}', so no job bootstrap is registered for it if it is a job.", className, ex);
            return null;
        }
    }
    
    private void registerBootstrap(final String jobBeanName, final ElasticJobConfiguration jobAnnotation) {
        String registryCenter = jobAnnotation.registryCenter();
        BeanDefinitionBuilder factory;
        if (StringUtils.isEmpty(resolveCron(jobAnnotation.cron())) && jobAnnotation.fixedRateMillis() <= 0) {
            factory = BeanDefinitionBuilder.rootBeanDefinition(OneOffJobBootstrap.class);
        } else {
            factory = BeanDefinitionBuilder.rootBeanDefinition(ScheduleJobBootstrap.class);
            factory.setInitMethodName("schedule");
        }
        factory.setDestroyMethodName("shutdown");
        if (!StringUtils.isEmpty(registryCenter)) {
            factory.addConstructorArgReference(registryCenter);
        } else {
            factory.addConstructorArgValue(new RuntimeBeanReference(CoordinatorRegistryCenter.class));
        }
        factory.addConstructorArgReference(Objects.requireNonNull(jobBeanName));
        factory.addConstructorArgValue(createJobConfigurationBeanDefinition(jobBeanName));
        factory.addConstructorArgValue(createListenerCandidatesBeanDefinition());
        BeanDefinitionRegistry registry = getRegistry();
        if (!registry.containsBeanDefinition(jobAnnotation.jobName())) {
            registry.registerBeanDefinition(jobAnnotation.jobName(), factory.getBeanDefinition());
        }
    }
    
    // The scan runs before the placeholder configurer, so the cron placeholder is resolved with the Environment only.
    // An unresolvable placeholder is left as it is, so the job is registered as a schedule job and the factory bean of its configuration fails the start.
    private String resolveCron(final String cron) {
        return StringUtils.isEmpty(cron) ? cron : getEnvironment().resolvePlaceholders(cron);
    }
    
    /**
     * Create the bean definition of job configuration.
     *
     * <p>The configuration is built by {@link AnnotationJobConfigurationFactoryBean} from the name of the job bean only,
     * because Spring AOT cannot process the constructor arguments of {@code JobConfiguration}.
     * The name is not a bean reference, which would create a second instance of a job bean of prototype scope.</p>
     *
     * @param jobBeanName job bean name
     * @return bean definition of job configuration
     */
    private BeanDefinition createJobConfigurationBeanDefinition(final String jobBeanName) {
        return BeanDefinitionBuilder.genericBeanDefinition(AnnotationJobConfigurationFactoryBean.class).addPropertyValue("jobBeanName", jobBeanName).getBeanDefinition();
    }
    
    /**
     * Create the bean definition of listener candidates.
     *
     * <p>The candidates are the {@code ElasticJobListener} beans of the container,
     * which are looked up through {@link ElasticJobListenerCandidatesFactoryBean} when the bootstrap of a job with listener types is created.
     * A job uses a bean only if its type is in {@code jobListenerTypes} of the annotation.</p>
     *
     * @return bean definition of listener candidates
     */
    private BeanDefinition createListenerCandidatesBeanDefinition() {
        return BeanDefinitionBuilder.genericBeanDefinition(ElasticJobListenerCandidatesFactoryBean.class).getBeanDefinition();
    }
    
    private static ElasticJobConfiguration findAnnotation(final Class<?> jobClass) {
        ElasticJobConfiguration result = jobClass.getAnnotation(ElasticJobConfiguration.class);
        if (null != result) {
            return result;
        }
        Class<?> current = jobClass.getSuperclass();
        while (null != current && Object.class != current) {
            result = current.getAnnotation(ElasticJobConfiguration.class);
            if (null != result) {
                return result;
            }
            current = current.getSuperclass();
        }
        return null;
    }
    
    private static boolean isInBasePackages(final String className, final String... basePackages) {
        for (String basePackage : basePackages) {
            if (null != basePackage && !basePackage.isEmpty() && className.startsWith(basePackage + ".")) {
                return true;
            }
        }
        return false;
    }
}
