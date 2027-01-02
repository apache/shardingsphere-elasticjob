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

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.apache.shardingsphere.elasticjob.spring.namespace.job.tag.JobBeanDefinitionTag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.context.support.GenericApplicationContext;

import java.util.ArrayList;
import java.util.Arrays;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobBeanDefinitionParserDependsOnTest {
    
    @Test
    void assertDependsOnAttributeNames() {
        assertThat(JobBeanDefinitionTag.DEPENDS_ON_ATTRIBUTE, is("depends-on"));
        assertThat(JobBeanDefinitionTag.DEPENDENCY_MODE_ATTRIBUTE, is("dependency-mode"));
    }
    
    @Test
    void assertParseDependsOnAndDependencyMode() {
        JobConfiguration actual = createJobConfiguration("dependentJob");
        assertThat(new ArrayList<>(actual.getDependsOn()), is(Arrays.asList("upstream_a", "upstream_b")));
        assertThat(actual.getDependencyMode(), is(JobDependencyMode.ITEM));
    }
    
    @Test
    void assertParseDefaultDependsOnAndDependencyMode() {
        JobConfiguration actual = createJobConfiguration("defaultJob");
        assertTrue(actual.getDependsOn().isEmpty());
        assertThat(actual.getDependencyMode(), is(JobDependencyMode.JOB));
    }
    
    private JobConfiguration createJobConfiguration(final String jobName) {
        GenericApplicationContext context = new GenericApplicationContext();
        new XmlBeanDefinitionReader(context).loadBeanDefinitions("classpath:META-INF/job/dependency.xml");
        BeanDefinition jobDefinition = context.getBeanDefinition(jobName);
        AbstractBeanDefinition configDefinition = (AbstractBeanDefinition) jobDefinition.getConstructorArgumentValues().getIndexedArgumentValues().get(2).getValue();
        GenericApplicationContext configContext = new GenericApplicationContext();
        configContext.registerBeanDefinition("jobConfig", configDefinition);
        configContext.refresh();
        return configContext.getBean("jobConfig", JobConfiguration.class);
    }
}
