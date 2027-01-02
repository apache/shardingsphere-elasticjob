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

import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

class ClassPathJobScannerPlaceholderTest {
    
    private static final String PLACEHOLDER_PACKAGE = "org.apache.shardingsphere.elasticjob.spring.core.scanner.placeholder";
    
    @Test
    void assertScanJobWithCronPlaceholder() {
        DefaultListableBeanFactory registry = scan(new MockEnvironment().withProperty("scanner.placeholder.cron", "0/5 * * * * ?"));
        assertThat(registry.getBeanDefinition("placeholderCronBootstrap").getBeanClassName(), is(ScheduleJobBootstrap.class.getName()));
    }
    
    @Test
    void assertScanJobWithCronPlaceholderOfEmptyDefault() {
        DefaultListableBeanFactory registry = scan(new MockEnvironment());
        assertThat(registry.getBeanDefinition("placeholderDefaultEmptyCronBootstrap").getBeanClassName(), is(OneOffJobBootstrap.class.getName()));
    }
    
    @Test
    void assertScanJobWithUnresolvableCronPlaceholder() {
        DefaultListableBeanFactory registry = scan(new MockEnvironment());
        assertThat(registry.getBeanDefinition("placeholderMissingCronBootstrap").getBeanClassName(), is(ScheduleJobBootstrap.class.getName()));
    }
    
    private DefaultListableBeanFactory scan(final MockEnvironment environment) {
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
        ClassPathJobScanner scanner = new ClassPathJobScanner(registry);
        scanner.setEnvironment(environment);
        scanner.scan(PLACEHOLDER_PACKAGE);
        return registry;
    }
}
