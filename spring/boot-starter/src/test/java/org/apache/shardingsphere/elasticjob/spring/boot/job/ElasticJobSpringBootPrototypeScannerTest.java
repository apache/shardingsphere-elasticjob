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

package org.apache.shardingsphere.elasticjob.spring.boot.job;

import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.spring.boot.job.fixture.prototype.PrototypeAnnotationJob;
import org.apache.shardingsphere.elasticjob.spring.core.scanner.ElasticJobScan;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ElasticJobSpringBootPrototypeScannerTest {
    
    @Test
    void assertPrototypeJobBeanIsCreatedOncePerJobBootstrap() {
        PrototypeAnnotationJob.reset();
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ElasticJobAutoConfiguration.class))
                .withUserConfiguration(PrototypeJobScanConfiguration.class)
                .withPropertyValues("elasticjob.reg-center.type=memory", "elasticjob.reg-center.namespace=prototype-annotation-job")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertNotNull(context.getBean("prototypeScannerJob", OneOffJobBootstrap.class));
                    assertThat(PrototypeAnnotationJob.getInstances(), is(1));
                });
    }
    
    @Configuration(proxyBeanMethods = false)
    @ElasticJobScan(basePackages = "org.apache.shardingsphere.elasticjob.spring.boot.job.fixture.prototype")
    static class PrototypeJobScanConfiguration {
    }
}
