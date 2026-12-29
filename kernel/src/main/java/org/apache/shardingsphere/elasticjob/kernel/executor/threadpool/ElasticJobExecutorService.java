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

import com.google.common.util.concurrent.MoreExecutors;
import org.apache.commons.lang3.concurrent.BasicThreadFactory;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * ElasticJob executor service.
 */
public final class ElasticJobExecutorService {
    
    private static final long EXIT_TIMEOUT_SECONDS = 120L;
    
    private final ThreadPoolExecutor threadPoolExecutor;
    
    private final BlockingQueue<Runnable> workQueue;
    
    // Lets the running sharding items finish when the JVM exits, and is removed once the thread pool has terminated, or it would keep the pool reachable.
    private final Thread shutdownHook;
    
    public ElasticJobExecutorService(final String namingPattern, final int threadSize) {
        workQueue = new LinkedBlockingQueue<>();
        threadPoolExecutor = new ThreadPoolExecutor(threadSize, threadSize, 5L, TimeUnit.MINUTES, workQueue,
                new BasicThreadFactory.Builder().namingPattern(String.join("-", namingPattern, "%s")).daemon(true).build()) {
            
            @Override
            protected void terminated() {
                removeShutdownHook();
            }
        };
        threadPoolExecutor.allowCoreThreadTimeOut(true);
        shutdownHook = new Thread(this::awaitTerminationOnExit, "DelayedShutdownHook-for-" + namingPattern);
        Runtime.getRuntime().addShutdownHook(shutdownHook);
    }
    
    private void awaitTerminationOnExit() {
        threadPoolExecutor.shutdown();
        try {
            threadPoolExecutor.awaitTermination(EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (final InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
    
    private void removeShutdownHook() {
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (final IllegalStateException ignored) {
            // The JVM is exiting, so the hooks cannot be removed any more.
        }
    }
    
    /**
     * Create executor service.
     *
     * @return executor service
     */
    public ExecutorService createExecutorService() {
        return MoreExecutors.listeningDecorator(threadPoolExecutor);
    }
    
    /**
     * Whether the threadPoolExecutor has been shut down.
     *
     * @return Whether the threadPoolExecutor has been shut down
     */
    public boolean isShutdown() {
        return threadPoolExecutor.isShutdown();
    }
    
    /**
     * Get active thread count.
     *
     * @return active thread count
     */
    public int getActiveThreadCount() {
        return threadPoolExecutor.getActiveCount();
    }
    
    /**
     * Get work queue size.
     *
     * @return work queue size
     */
    public int getWorkQueueSize() {
        return workQueue.size();
    }
    
    public int getPoolSize() {
        return threadPoolExecutor.getPoolSize();
    }
}
