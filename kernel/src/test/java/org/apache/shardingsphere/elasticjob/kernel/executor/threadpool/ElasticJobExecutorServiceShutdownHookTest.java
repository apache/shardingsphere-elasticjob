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

package org.apache.shardingsphere.elasticjob.kernel.executor.threadpool;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.fixture.job.FooJob;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.lang.ref.WeakReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ElasticJobExecutorServiceShutdownHookTest {
    
    @Test
    void assertShutDownThreadPoolIsReleased() {
        ElasticJobExecutorService service = new ElasticJobExecutorService("shutdown-hook-leak", 1);
        WeakReference<Object> threadPool = new WeakReference<>(ReflectionUtils.getFieldValue(service, "threadPoolExecutor"));
        service.createExecutorService().shutdownNow();
        service = null;
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> {
            System.gc();
            assertNull(threadPool.get());
        });
    }
    
    @Test
    void assertExitHookWaitsForRunningTask() throws InterruptedException {
        ElasticJobExecutorService service = new ElasticJobExecutorService("shutdown-hook-wait", 1);
        ExecutorService executorService = service.createExecutorService();
        CountDownLatch latch = new CountDownLatch(1);
        executorService.submit(() -> {
            latch.await();
            return null;
        });
        Thread shutdownHook = (Thread) ReflectionUtils.getFieldValue(service, "shutdownHook");
        Thread exit = new Thread(shutdownHook::run);
        exit.start();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> Thread.State.TIMED_WAITING == exit.getState());
        latch.countDown();
        exit.join(10000L);
        assertTrue(executorService.isTerminated());
    }
    
    @Test
    void assertExitHookKeepsInterruptedStatus() {
        ElasticJobExecutorService service = new ElasticJobExecutorService("shutdown-hook-interrupted", 1);
        service.createExecutorService().submit(() -> {
            new CountDownLatch(1).await();
            return null;
        });
        Thread shutdownHook = (Thread) ReflectionUtils.getFieldValue(service, "shutdownHook");
        Thread.currentThread().interrupt();
        shutdownHook.run();
        assertTrue(Thread.interrupted());
        service.createExecutorService().shutdownNow();
    }
    
    @Test
    void assertShutdownWhileJvmExits() {
        ElasticJobExecutorService service = new ElasticJobExecutorService("shutdown-hook-exiting", 1);
        Runtime runtime = mock(Runtime.class);
        when(runtime.removeShutdownHook((Thread) ReflectionUtils.getFieldValue(service, "shutdownHook"))).thenThrow(IllegalStateException.class);
        try (MockedStatic<Runtime> mocked = mockStatic(Runtime.class)) {
            mocked.when(Runtime::getRuntime).thenReturn(runtime);
            assertDoesNotThrow(() -> service.createExecutorService().shutdown());
        }
    }
    
    @Test
    void assertThreadPoolIsShutDownWhenJobErrorHandlerCannotBeCreated() {
        JobFacade jobFacade = mock(JobFacade.class);
        when(jobFacade.loadJobConfiguration(true)).thenReturn(JobConfiguration.newBuilder("unknownErrorHandlerJob", 1).jobErrorHandlerType("UNKNOWN").build());
        try (MockedConstruction<ExecutorServiceReloader> mocked = mockConstruction(ExecutorServiceReloader.class)) {
            assertThrows(RuntimeException.class, () -> new ElasticJobExecutor(mock(FooJob.class), null, jobFacade));
            verify(mocked.constructed().get(0)).close();
        }
    }
}
