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

package org.apache.shardingsphere.elasticjob.lifecycle.internal.reg;

import com.google.common.io.ByteStreams;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class RegistryCenterFactoryConcurrencyTest {
    
    private static final int THREAD_COUNT = 24;
    
    // The creators are only loaded concurrently on the first use of the factory, so each round uses a factory class of its own.
    private static final int ROUNDS = 100;
    
    @Test
    void assertConcurrentFirstUse() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(THREAD_COUNT);
        try {
            for (int i = 0; i < ROUNDS; i++) {
                assertConcurrentFirstUse(executor, newFactoryMethod());
            }
        } finally {
            executor.shutdownNow();
        }
    }
    
    private void assertConcurrentFirstUse(final ExecutorService executor, final Method factoryMethod) {
        CyclicBarrier barrier = new CyclicBarrier(THREAD_COUNT);
        List<Future<Object>> futures = new ArrayList<>(THREAD_COUNT);
        for (int i = 0; i < THREAD_COUNT; i++) {
            futures.add(executor.submit(() -> {
                barrier.await();
                return factoryMethod.invoke(null, "localhost:2181", "namespace", null);
            }));
        }
        for (Future<Object> each : futures) {
            assertDoesNotThrow(() -> each.get());
        }
    }
    
    private Method newFactoryMethod() throws ReflectiveOperationException {
        Class<?> factoryClass = new IsolatedClassLoader(RegistryCenterFactory.class.getClassLoader()).loadClass(RegistryCenterFactory.class.getName());
        Method result = factoryClass.getDeclaredMethod("newCoordinatorRegistryCenter", String.class, String.class, String.class);
        result.setAccessible(true);
        return result;
    }
    
    private static final class IsolatedClassLoader extends ClassLoader {
        
        private IsolatedClassLoader(final ClassLoader parent) {
            super(parent);
        }
        
        @Override
        protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
            if (!RegistryCenterFactory.class.getName().equals(name)) {
                return super.loadClass(name, resolve);
            }
            try (InputStream inputStream = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                byte[] bytes = ByteStreams.toByteArray(inputStream);
                return defineClass(name, bytes, 0, bytes.length);
            } catch (final IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
    }
}
