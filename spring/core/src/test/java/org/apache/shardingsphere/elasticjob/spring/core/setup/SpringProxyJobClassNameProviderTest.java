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

package org.apache.shardingsphere.elasticjob.spring.core.setup;

import com.google.common.base.Preconditions;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

class SpringProxyJobClassNameProviderTest {
    
    @Test
    void assertGetJobClassNameOfJdkDynamicProxy() {
        assertThat(new SpringProxyJobClassNameProvider().getJobClassName(createProxy(false, false)), is(TargetJob.class.getName()));
    }
    
    @Test
    void assertGetJobClassNameOfCglibProxy() {
        assertThat(new SpringProxyJobClassNameProvider().getJobClassName(createProxy(true, false)), is(TargetJob.class.getName()));
    }
    
    @Test
    void assertGetJobClassNameOfOpaqueJdkDynamicProxy() {
        assertThat(new SpringProxyJobClassNameProvider().getJobClassName(createProxy(false, true)), is(TargetJob.class.getName()));
    }
    
    @Test
    void assertGetJobClassNameOfOpaqueCglibProxy() {
        assertThat(new SpringProxyJobClassNameProvider().getJobClassName(createProxy(true, true)), is(TargetJob.class.getName()));
    }
    
    @Test
    void assertGetJobClassNameOfPlainJdkDynamicProxy() {
        ElasticJob proxy = createPlainProxy();
        assertThat(new SpringProxyJobClassNameProvider().getJobClassName(proxy), is(proxy.getClass().getName()));
    }
    
    @Test
    void assertGetJobClassNameOfProxiesWithoutOpenPackages() throws IOException, InterruptedException {
        // The tests run with java.lang.reflect opened, so another JVM without that option is started.
        Process process = new ProcessBuilder(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java", "-cp", System.getProperty("java.class.path"), Main.class.getName())
                .redirectErrorStream(true).start();
        String output;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            output = reader.lines().collect(Collectors.joining(System.lineSeparator()));
        }
        assertThat(output, process.waitFor(), is(0));
    }
    
    private static ElasticJob createProxy(final boolean proxyTargetClass, final boolean opaque) {
        ProxyFactory proxyFactory = new ProxyFactory(new TargetJob());
        proxyFactory.addInterface(ElasticJob.class);
        proxyFactory.setProxyTargetClass(proxyTargetClass);
        proxyFactory.setOpaque(opaque);
        return (ElasticJob) proxyFactory.getProxy();
    }
    
    private static ElasticJob createPlainProxy() {
        return (ElasticJob) Proxy.newProxyInstance(TargetJob.class.getClassLoader(), new Class<?>[]{ElasticJob.class}, (proxy, method, args) -> null);
    }
    
    public static final class Main {
        
        // CHECKSTYLE:OFF
        public static void main(final String[] args) {
            // CHECKSTYLE:ON
            SpringProxyJobClassNameProvider provider = new SpringProxyJobClassNameProvider();
            for (boolean proxyTargetClass : new boolean[]{false, true}) {
                for (boolean opaque : new boolean[]{false, true}) {
                    String actual = provider.getJobClassName(createProxy(proxyTargetClass, opaque));
                    Preconditions.checkState(TargetJob.class.getName().equals(actual), "proxyTargetClass=%s, opaque=%s: %s", proxyTargetClass, opaque, actual);
                }
            }
            ElasticJob plainProxy = createPlainProxy();
            Preconditions.checkState(plainProxy.getClass().getName().equals(provider.getJobClassName(plainProxy)));
        }
    }
    
    public static class TargetJob implements ElasticJob {
    }
}
