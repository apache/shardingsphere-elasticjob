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

package org.apache.shardingsphere.elasticjob.kernel.internal.schedule;

import org.junit.jupiter.api.Test;
import org.quartz.CronScheduleBuilder;
import org.quartz.Scheduler;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LastFireShutdownListenerTest {
    
    private static final String JOB_NAME = "test_job";
    
    private final Collection<Runnable> handedOverTasks = new ArrayList<>();
    
    private final AtomicInteger shutdownCount = new AtomicInteger();
    
    @Test
    void assertShutdownOnSeparateDaemonThreadWhenCronTriggerOfJobFinalized() throws Exception {
        CountDownLatch shutdownRelease = new CountDownLatch(1);
        CompletableFuture<Thread> shutdownThread = new CompletableFuture<>();
        LastFireShutdownListener listener = new LastFireShutdownListener(JOB_NAME, () -> true, lastTrigger -> {
            shutdownThread.complete(Thread.currentThread());
            awaitQuietly(shutdownRelease);
        });
        listener.triggerFinalized(createCronTrigger(JOB_NAME, Scheduler.DEFAULT_GROUP));
        Thread actual = shutdownThread.get(5L, TimeUnit.SECONDS);
        assertThat(actual, not(Thread.currentThread()));
        assertTrue(actual.isDaemon());
        assertThat(actual.getName(), is("LastFireShutdown-test_job"));
        assertTrue(actual.isAlive(), "triggerFinalized should return while the shutdown is still running");
        shutdownRelease.countDown();
    }
    
    @Test
    void assertShutdownIsHandedOverInsteadOfRunByTheCaller() {
        LastFireShutdownListener listener = createListener(() -> true);
        listener.triggerFinalized(createCronTrigger(JOB_NAME, Scheduler.DEFAULT_GROUP));
        assertThat(handedOverTasks.size(), is(1));
        assertThat(shutdownCount.get(), is(0));
        handedOverTasks.forEach(Runnable::run);
        assertThat(shutdownCount.get(), is(1));
    }
    
    @Test
    void assertPassFinalizedTriggerToShutdownAction() {
        Collection<Trigger> actual = new ArrayList<>();
        LastFireShutdownListener listener = new LastFireShutdownListener(JOB_NAME, () -> true, actual::add, handedOverTasks::add);
        Trigger trigger = createCronTrigger(JOB_NAME, Scheduler.DEFAULT_GROUP);
        listener.triggerFinalized(trigger);
        handedOverTasks.forEach(Runnable::run);
        assertThat(actual, is(Collections.singletonList(trigger)));
    }
    
    @Test
    void assertSkipShutdownWhenNotEnabled() {
        LastFireShutdownListener listener = createListener(() -> false);
        listener.triggerFinalized(createCronTrigger(JOB_NAME, Scheduler.DEFAULT_GROUP));
        assertTrue(handedOverTasks.isEmpty());
        assertThat(shutdownCount.get(), is(0));
    }
    
    @Test
    void assertEnabledIsReadWhenTriggerFinalized() {
        AtomicBoolean enabled = new AtomicBoolean();
        LastFireShutdownListener listener = createListener(enabled::get);
        listener.triggerFinalized(createCronTrigger(JOB_NAME, Scheduler.DEFAULT_GROUP));
        assertTrue(handedOverTasks.isEmpty());
        enabled.set(true);
        listener.triggerFinalized(createCronTrigger(JOB_NAME, Scheduler.DEFAULT_GROUP));
        assertThat(handedOverTasks.size(), is(1));
    }
    
    @Test
    void assertSkipShutdownWhenOneOffTriggerOfJobFinalized() {
        LastFireShutdownListener listener = createListener(() -> true);
        listener.triggerFinalized(createSimpleTrigger(JOB_NAME, Scheduler.DEFAULT_GROUP));
        assertTrue(handedOverTasks.isEmpty());
    }
    
    @Test
    void assertSkipShutdownWhenManualTriggerFinalized() {
        LastFireShutdownListener listener = createListener(() -> true);
        listener.triggerFinalized(createSimpleTrigger("MT_5gq2m7e1zhu", Scheduler.DEFAULT_GROUP));
        assertTrue(handedOverTasks.isEmpty());
    }
    
    @Test
    void assertSkipShutdownWhenCronTriggerOfOtherJobFinalized() {
        LastFireShutdownListener listener = createListener(() -> true);
        listener.triggerFinalized(createCronTrigger("other_job", Scheduler.DEFAULT_GROUP));
        assertTrue(handedOverTasks.isEmpty());
    }
    
    @Test
    void assertSkipShutdownWhenCronTriggerOfOtherGroupFinalized() {
        LastFireShutdownListener listener = createListener(() -> true);
        listener.triggerFinalized(createCronTrigger(JOB_NAME, "other_group"));
        assertTrue(handedOverTasks.isEmpty());
    }
    
    @Test
    void assertShutdownFailureDoesNotEscapeFromShutdownThread() {
        AtomicInteger attemptCount = new AtomicInteger();
        LastFireShutdownListener listener = new LastFireShutdownListener(JOB_NAME, () -> true, lastTrigger -> {
            attemptCount.incrementAndGet();
            throw new IllegalStateException("Shutdown failed.");
        }, handedOverTasks::add);
        listener.triggerFinalized(createCronTrigger(JOB_NAME, Scheduler.DEFAULT_GROUP));
        assertThat(handedOverTasks.size(), is(1));
        assertDoesNotThrow(() -> handedOverTasks.forEach(Runnable::run));
        assertThat(attemptCount.get(), is(1));
    }
    
    private LastFireShutdownListener createListener(final BooleanSupplier enabled) {
        return new LastFireShutdownListener(JOB_NAME, enabled, lastTrigger -> shutdownCount.incrementAndGet(), handedOverTasks::add);
    }
    
    private Trigger createCronTrigger(final String name, final String group) {
        return TriggerBuilder.newTrigger().withIdentity(name, group).withSchedule(CronScheduleBuilder.cronSchedule("0 0 6-23 24 10 ? 2099")).build();
    }
    
    private Trigger createSimpleTrigger(final String name, final String group) {
        return TriggerBuilder.newTrigger().withIdentity(name, group).withSchedule(SimpleScheduleBuilder.simpleSchedule()).build();
    }
    
    private void awaitQuietly(final CountDownLatch latch) {
        try {
            latch.await(5L, TimeUnit.SECONDS);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
