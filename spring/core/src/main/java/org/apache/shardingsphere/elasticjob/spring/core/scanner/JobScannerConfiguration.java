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
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.NativeDetector;
import org.springframework.core.env.Environment;
import org.springframework.util.Assert;

/**
 * BeanDefinitionRegistryPostProcessor that searches recursively starting from a base package for interfaces.
 *
 */
@Getter
@RequiredArgsConstructor
public class JobScannerConfiguration implements BeanDefinitionRegistryPostProcessor, InitializingBean, EnvironmentAware {
    
    private final String[] basePackages;
    
    private Environment environment;
    
    @Override
    public void setEnvironment(final Environment environment) {
        this.environment = environment;
    }
    
    @Override
    public void afterPropertiesSet() {
        Assert.notNull(this.basePackages, "Property 'basePackage' is required");
    }
    
    @Override
    public void postProcessBeanFactory(final ConfigurableListableBeanFactory beanFactory) throws BeansException {
        // left intentionally blank
    }
    
    @Override
    public void postProcessBeanDefinitionRegistry(final BeanDefinitionRegistry registry) throws BeansException {
        ClassPathJobScanner classPathJobScanner = new ClassPathJobScanner(registry);
        // Registering the annotation config processors at native image runtime would parse the configuration classes again,
        // which cannot read the class files of the auto configuration there.
        classPathJobScanner.setIncludeAnnotationConfig(!NativeDetector.inNativeImage());
        if (null != environment) {
            classPathJobScanner.setEnvironment(environment);
        }
        classPathJobScanner.scan(basePackages);
    }
    
}
