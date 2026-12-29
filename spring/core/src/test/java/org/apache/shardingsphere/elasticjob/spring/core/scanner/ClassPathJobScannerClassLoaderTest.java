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

import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassPathJobScannerClassLoaderTest {
    
    @TempDir
    private Path tempDir;
    
    @Test
    void assertJobClassOfAnotherClassLoaderIsRegistered() throws IOException, URISyntaxException {
        Path classesDir = compileJob();
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader childClassLoader = new URLClassLoader(new URL[]{classesDir.toUri().toURL()}, getClass().getClassLoader())) {
            Thread.currentThread().setContextClassLoader(childClassLoader);
            DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
            new ClassPathJobScanner(registry).scan("example.job");
            assertTrue(registry.containsBeanDefinition("childLoaderJob"));
            assertTrue(registry.containsBeanDefinition("childLoaderJobBootstrap"));
        } finally {
            Thread.currentThread().setContextClassLoader(original);
        }
    }
    
    @Test
    void assertRegisteredBeanClassOfAnotherClassLoaderIsRegistered() throws IOException, URISyntaxException, ClassNotFoundException {
        Path classesDir = compileJob();
        try (URLClassLoader childClassLoader = new URLClassLoader(new URL[]{classesDir.toUri().toURL()}, getClass().getClassLoader())) {
            DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
            registry.registerBeanDefinition("registeredJob", new RootBeanDefinition(childClassLoader.loadClass("example.job.ChildLoaderJob")));
            new ClassPathJobScanner(registry).scan("example.job");
            assertTrue(registry.containsBeanDefinition("childLoaderJobBootstrap"));
        }
    }
    
    @Test
    void assertRegisteredBeanClassWhichCannotBeLoadedIsSkipped() {
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
        RootBeanDefinition beanDefinition = new RootBeanDefinition();
        beanDefinition.setBeanClassName("example.job.AbsentJob");
        registry.registerBeanDefinition("absentJob", beanDefinition);
        assertDoesNotThrow(() -> new ClassPathJobScanner(registry).scan("example.job"));
    }
    
    @Test
    void assertScannedClassWhichCannotBeLoadedIsSkipped() throws IOException, URISyntaxException {
        Path classesDir = compileJob();
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
        try (URLClassLoader childClassLoader = new URLClassLoader(new URL[]{classesDir.toUri().toURL()}, getClass().getClassLoader())) {
            ClassPathJobScanner scanner = new ClassPathJobScanner(registry);
            // The resources are found, but the class loader of the scan cannot load the class.
            scanner.setResourceLoader(new PathMatchingResourcePatternResolver(childClassLoader) {
                
                @Override
                public ClassLoader getClassLoader() {
                    return ClassPathJobScannerClassLoaderTest.class.getClassLoader();
                }
                
                @Override
                public Resource[] getResources(final String locationPattern) throws IOException {
                    return new PathMatchingResourcePatternResolver(childClassLoader).getResources(locationPattern);
                }
            });
            scanner.scan("example.job");
            assertTrue(registry.containsBeanDefinition("childLoaderJob"));
            assertFalse(registry.containsBeanDefinition("childLoaderJobBootstrap"));
        }
    }
    
    private Path compileJob() throws IOException, URISyntaxException {
        Path sourceDir = Files.createDirectories(tempDir.resolve("src/example/job"));
        Path result = Files.createDirectories(tempDir.resolve("classes"));
        Files.write(sourceDir.resolve("ChildLoaderJob.java"), ("package example.job;\n"
                + "@org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration(jobName = \"childLoaderJobBootstrap\", cron = \"0/5 * * * * ?\", shardingTotalCount = 1)\n"
                + "public class ChildLoaderJob implements org.apache.shardingsphere.elasticjob.api.ElasticJob {\n"
                + "}\n").getBytes(StandardCharsets.UTF_8));
        String classpath = new File(ElasticJobConfiguration.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath() + File.pathSeparator
                + new File(ElasticJob.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        String source = sourceDir.resolve("ChildLoaderJob.java").toString();
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, "-source", "1.8", "-target", "1.8", "-d", result.toString(), "-classpath", classpath, source), is(0));
        return result;
    }
}
