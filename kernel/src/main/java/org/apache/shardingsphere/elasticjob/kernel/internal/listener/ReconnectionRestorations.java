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

import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;

import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * State of the restorations of one job after reconnections.
 *
 * <p>The schedulers of a job in this JVM share it, as the connection state listener of one of them restores the job for whichever of them is registered, and the
 * shutdown of a scheduler has to wait for the restorations which the listener of another one runs.</p>
 */
public final class ReconnectionRestorations {
    
    // The restorations in the background run one at a time.
    private final ReentrantLock restorationLock = new ReentrantLock();
    
    private final Object stateLock = new Object();
    
    // Guarded by the state lock.
    private long connectionLosses;
    
    // Guarded by the state lock: the connection losses as of the latest reconnection which the job has been restored and resumed for.
    private long restoredConnectionLosses;
    
    // Guarded by the state lock: replaced when the connection state listeners of the job are moved or removed. A listener of another generation is not registered
    // any more, and what it still reports is dropped.
    private Object listenerGeneration = new Object();
    
    // Guarded by the state lock: the generation which is being replaced, null otherwise, and what its listener has reported meanwhile.
    private Object replacedGeneration;
    
    private final List<State> missedStates = new ArrayList<>();
    
    // Guarded by the state lock: the restorations which are running or wait for their turn.
    private final List<Restoration> restorations = new ArrayList<>();
    
    // Guarded by the state lock: the scheduler whose shutdown has stopped the restorations, and whether that shutdown has stopped waiting for some of them.
    private JobScheduleController stoppedScheduler;
    
    private Abandonment abandonment;
    
    /**
     * Judge whether the job is still to be restored since its connection to the registry center was lost last, also when a restoration has failed.
     *
     * @return whether the job is still to be restored
     */
    public boolean isRestorationOutstanding() {
        synchronized (stateLock) {
            return !isRestoredSinceLatestLoss();
        }
    }
    
    ReentrantLock getRestorationLock() {
        return restorationLock;
    }
    
    Object getStateLock() {
        return stateLock;
    }
    
    // The callers of the following methods hold the state lock.
    
    void addConnectionLoss() {
        connectionLosses++;
    }
    
    long getConnectionLosses() {
        return connectionLosses;
    }
    
    void setRestoredConnectionLosses(final long restoredConnectionLosses) {
        this.restoredConnectionLosses = restoredConnectionLosses;
    }
    
    Object getListenerGeneration() {
        return listenerGeneration;
    }
    
    void newListenerGeneration() {
        missedStates.clear();
        listenerGeneration = new Object();
    }
    
    // Forget what the registered listener has reported, for one which is to be registered in its place, so the job is not to stay paused for the losses which have
    // been counted so far. What the registered one reports meanwhile is kept until the replacement is over. The result, which is run under the state lock as well,
    // ends the replacement: it takes it back if the other listener has not been registered.
    Consumer<Boolean> replaceListener() {
        final Object generationBefore = listenerGeneration;
        final long lossesBefore = connectionLosses;
        final long restoredLossesBefore = restoredConnectionLosses;
        newListenerGeneration();
        replacedGeneration = generationBefore;
        restoredConnectionLosses = connectionLosses;
        return registered -> {
            replacedGeneration = null;
            if (registered) {
                missedStates.clear();
                return;
            }
            listenerGeneration = generationBefore;
            restoredConnectionLosses = restoredLossesBefore == lossesBefore ? connectionLosses : restoredLossesBefore;
        };
    }
    
    // Keep what a listener reports while another one is about to take its place.
    void recordMissed(final Object generation, final State state) {
        if (generation == replacedGeneration) {
            missedStates.add(state);
        }
    }
    
    boolean hasMissed() {
        return !missedStates.isEmpty();
    }
    
    List<State> takeMissed() {
        if (null != replacedGeneration || missedStates.isEmpty()) {
            return Collections.emptyList();
        }
        List<State> result = new ArrayList<>(missedStates);
        missedStates.clear();
        return result;
    }
    
    boolean isRestoredSinceLatestLoss() {
        return restoredConnectionLosses == connectionLosses;
    }
    
    void add(final Restoration restoration) {
        restorations.add(restoration);
    }
    
    void remove(final Restoration restoration) {
        restorations.remove(restoration);
        stateLock.notifyAll();
    }
    
    // A restoration which the calling thread is running is not one to wait for.
    boolean isRunningOnOtherThread() {
        return restorations.stream().anyMatch(each -> each.thread != Thread.currentThread());
    }
    
    void stop(final JobScheduleController scheduler) {
        stoppedScheduler = scheduler;
        abandonment = null;
    }
    
    boolean isStopped(final JobScheduleController scheduler) {
        return null != scheduler && scheduler == stoppedScheduler;
    }
    
    // The restorations which run now, and the ones of the stopped scheduler which begin later, must not write to the registry center any more.
    void abandon(final CountDownLatch shutdownFinished) {
        abandonment = new Abandonment(stoppedScheduler, shutdownFinished);
        restorations.forEach(each -> each.abandon(abandonment));
    }
    
    void abandonIfStopped(final Restoration restoration, final JobScheduleController scheduler) {
        if (null != abandonment && isStopped(scheduler)) {
            restoration.abandon(abandonment);
        }
    }
    
    // A shutdown which has stopped waiting for restorations.
    static final class Abandonment {
        
        private final JobScheduleController scheduler;
        
        private final CountDownLatch shutdownFinished;
        
        private Abandonment(final JobScheduleController scheduler, final CountDownLatch shutdownFinished) {
            this.scheduler = scheduler;
            this.shutdownFinished = shutdownFinished;
        }
        
        JobScheduleController getScheduler() {
            return scheduler;
        }
        
        CountDownLatch getShutdownFinished() {
            return shutdownFinished;
        }
    }
    
    static final class Restoration {
        
        private final Thread thread;
        
        private final Runnable stopRemovingRunningNodes;
        
        private volatile Abandonment abandonment;
        
        Restoration(final Thread thread, final Runnable stopRemovingRunningNodes) {
            this.thread = thread;
            this.stopRemovingRunningNodes = stopRemovingRunningNodes;
        }
        
        private void abandon(final Abandonment abandonment) {
            this.abandonment = abandonment;
            stopRemovingRunningNodes.run();
        }
        
        Abandonment getAbandonment() {
            return abandonment;
        }
        
        boolean isAbandoned() {
            return null != abandonment;
        }
    }
}
