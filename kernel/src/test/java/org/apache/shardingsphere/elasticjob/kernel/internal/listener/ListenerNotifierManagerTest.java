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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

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
}
