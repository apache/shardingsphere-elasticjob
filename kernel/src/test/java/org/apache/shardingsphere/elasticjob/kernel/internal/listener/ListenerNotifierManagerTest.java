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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(MockitoExtension.class)
class ListenerNotifierManagerTest {
    
    @Test
    void assertRegisterAndGetJobNotifyExecutor() {
        String jobName = "test_job";
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(jobName);
        assertThat(ListenerNotifierManager.getInstance().getJobNotifyExecutor(jobName), notNullValue(Executor.class));
    }
    
    @Test
    void assertRemoveAndShutDownJobNotifyExecutor() {
        String jobName = "test_job";
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(jobName);
        ListenerNotifierManager.getInstance().removeJobNotifyExecutor(jobName);
    }
    
    @Test
    void assertRunDelayedTaskByJobNotifyScheduler() throws InterruptedException {
        String jobName = "test_job_for_notify_scheduler";
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(jobName);
        ScheduledExecutorService notifyScheduler = ListenerNotifierManager.getInstance().getJobNotifyScheduler(jobName);
        assertThat(notifyScheduler, notNullValue(ScheduledExecutorService.class));
        CountDownLatch latch = new CountDownLatch(1);
        notifyScheduler.schedule(latch::countDown, 10L, TimeUnit.MILLISECONDS);
        assertTrue(latch.await(5L, TimeUnit.SECONDS));
        ListenerNotifierManager.getInstance().removeJobNotifyExecutor(jobName);
    }
    
    @Test
    void assertRemoveJobNotifyExecutorDiscardsDelayedTasks() throws InterruptedException {
        String jobName = "test_job_for_discarding_delayed_tasks";
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(jobName);
        ScheduledExecutorService notifyScheduler = ListenerNotifierManager.getInstance().getJobNotifyScheduler(jobName);
        ScheduledFuture<?> delayedTask = notifyScheduler.schedule(() -> {
        }, 1L, TimeUnit.HOURS);
        ListenerNotifierManager.getInstance().removeJobNotifyExecutor(jobName);
        assertNull(ListenerNotifierManager.getInstance().getJobNotifyScheduler(jobName));
        assertTrue(delayedTask.isCancelled());
        assertTrue(notifyScheduler.awaitTermination(5L, TimeUnit.SECONDS));
    }
    
    @Test
    void assertNotifyThreadIsNamedAfterJobAndDaemon() throws Exception {
        String jobName = "test_notify_thread_job";
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(jobName);
        try {
            CompletableFuture<Thread> actual = new CompletableFuture<>();
            ListenerNotifierManager.getInstance().getJobNotifyExecutor(jobName).execute(() -> actual.complete(Thread.currentThread()));
            Thread notifyThread = actual.get(5L, TimeUnit.SECONDS);
            assertThat(notifyThread.getName(), is("ListenerNotify-test_notify_thread_job-0"));
            assertThat(notifyThread.isDaemon(), is(true));
        } finally {
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor(jobName);
        }
    }
    
    @Test
    void assertLogUncaughtExceptionOfNotifyThread() throws InterruptedException {
        BlockingQueue<ILoggingEvent> events = new LinkedBlockingQueue<>();
        AppenderBase<ILoggingEvent> appender = new AppenderBase<ILoggingEvent>() {
            
            @Override
            protected void append(final ILoggingEvent event) {
                events.add(event);
            }
        };
        appender.start();
        Logger logger = (Logger) LoggerFactory.getLogger(ListenerNotifierManager.class);
        logger.addAppender(appender);
        logger.setAdditive(false);
        String jobName = "test_uncaught_exception_job";
        ListenerNotifierManager.getInstance().registerJobNotifyExecutor(jobName);
        try {
            ListenerNotifierManager.getInstance().getJobNotifyExecutor(jobName).execute(() -> {
                throw new IllegalStateException("expected");
            });
            ILoggingEvent actual = events.poll(5L, TimeUnit.SECONDS);
            assertThat(actual, notNullValue());
            assertThat(actual.getLevel(), is(Level.ERROR));
            assertThat(actual.getFormattedMessage(), containsString("ListenerNotify-test_uncaught_exception_job-0"));
            assertThat(actual.getThrowableProxy().getMessage(), is("expected"));
        } finally {
            ListenerNotifierManager.getInstance().removeJobNotifyExecutor(jobName);
            logger.setAdditive(true);
            logger.detachAppender(appender);
        }
    }
}
