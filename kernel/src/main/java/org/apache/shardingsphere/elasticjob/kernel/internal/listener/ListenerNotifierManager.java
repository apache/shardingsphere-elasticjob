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

package org.apache.shardingsphere.elasticjob.kernel.internal.listener;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Manage listener's notify executor and notify scheduler,
 * each job has its own listener notify executor and notify scheduler.
 */
@Slf4j
public final class ListenerNotifierManager {
    
    private static final long NOTIFY_SCHEDULER_KEEP_ALIVE_SECONDS = 60L;
    
    private static volatile ListenerNotifierManager instance;
    
    private final Map<String, ExecutorService> listenerNotifyExecutors = new ConcurrentHashMap<>();
    
    private final Map<String, ScheduledExecutorService> listenerNotifySchedulers = new ConcurrentHashMap<>();
    
    private ListenerNotifierManager() {
    }
    
    /**
     * Get singleton instance of ListenerNotifierManager.
     * @return singleton instance of ListenerNotifierManager.
     */
    public static ListenerNotifierManager getInstance() {
        if (null == instance) {
            synchronized (ListenerNotifierManager.class) {
                if (null == instance) {
                    instance = new ListenerNotifierManager();
                }
            }
        }
        return instance;
    }
    
    /**
     * Register a listener notify executor and a listener notify scheduler for the job specified.
     * @param jobName The job's name.
     */
    public void registerJobNotifyExecutor(final String jobName) {
        if (!listenerNotifyExecutors.containsKey(jobName)) {
            synchronized (this) {
                if (!listenerNotifyExecutors.containsKey(jobName)) {
                    ThreadFactory threadFactory = newThreadFactory("ListenerNotify-" + jobName);
                    ExecutorService notifyExecutor = Executors.newSingleThreadExecutor(threadFactory);
                    listenerNotifySchedulers.put(jobName, createNotifyScheduler(jobName));
                    listenerNotifyExecutors.put(jobName, notifyExecutor);
                }
            }
        }
    }
    
    private ScheduledExecutorService createNotifyScheduler(final String jobName) {
        ScheduledThreadPoolExecutor result = new ScheduledThreadPoolExecutor(1, newThreadFactory("ListenerNotifyScheduler-" + jobName));
        result.setKeepAliveTime(NOTIFY_SCHEDULER_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS);
        result.allowCoreThreadTimeOut(true);
        result.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        return result;
    }
    
    /**
     * Get the listener notify executor for the specified job.
     * @param jobName The job's name.
     * @return The job listener's notify executor.
     */
    public Executor getJobNotifyExecutor(final String jobName) {
        return listenerNotifyExecutors.get(jobName);
    }
    
    /**
     * Get the listener notify scheduler for the specified job, which runs delayed tasks of the job's listeners.
     * Its thread is released after being idle for a while.
     * @param jobName The job's name.
     * @return The job listener's notify scheduler.
     */
    public ScheduledExecutorService getJobNotifyScheduler(final String jobName) {
        return listenerNotifySchedulers.get(jobName);
    }
    
    /**
     * Remove and shutdown the listener notify executor and the listener notify scheduler of the job specified.
     * Delayed tasks which have not run yet are discarded.
     * @param jobName The job's name.
     */
    public void removeJobNotifyExecutor(final String jobName) {
        Optional.ofNullable(listenerNotifyExecutors.remove(jobName)).ifPresent(ExecutorService::shutdown);
        Optional.ofNullable(listenerNotifySchedulers.remove(jobName)).ifPresent(ExecutorService::shutdown);
    }
    
    private static ThreadFactory newThreadFactory(final String name) {
        return new ThreadFactoryBuilder()
                .setNameFormat(name + "-%d")
                .setDaemon(true)
                .setUncaughtExceptionHandler((thread, ex) -> log.error("Unexpected exception in thread: {}", thread, ex))
                .build();
    }
}
