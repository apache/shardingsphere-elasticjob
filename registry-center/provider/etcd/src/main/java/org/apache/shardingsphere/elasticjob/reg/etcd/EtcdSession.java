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

package org.apache.shardingsphere.elasticjob.reg.etcd;

import com.google.common.base.Preconditions;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import io.etcd.jetcd.Lease;
import io.etcd.jetcd.options.LeaseOption;
import io.etcd.jetcd.support.CloseableClient;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Session of etcd registry center.
 *
 * <p>
 * Like a ZooKeeper session, the session holds a lease which is kept alive as long as the session is open.
 * Ephemeral keys are attached to the lease, so they are removed when the session is closed,
 * or when the lease is lost because etcd has not heard from the session for longer than the TTL of the lease,
 * for example during a long network partition.
 * </p>
 *
 * <p>
 * The keep alive finds out the loss of the lease only when it renews the lease the next time, which is a third of the TTL away,
 * while watchers see the removal of the ephemeral keys immediately. So the session also asks etcd about the lease once per interval.
 * </p>
 *
 * <p>
 * When the lease is lost, the session reports {@link State#UNAVAILABLE}, revokes the lost lease so that all of its keys are removed,
 * grants a new lease until it succeeds, then reports {@link State#RECONNECTED}.
 * The states are reported one by one by a single thread of the session, never on a thread of the jetcd client,
 * so the listener is free to access etcd.
 * </p>
 */
@Slf4j
final class EtcdSession {
    
    private static final long DEFAULT_INTERVAL_MILLISECONDS = 1000L;
    
    private final Lease leaseClient;
    
    private final long ttlSeconds;
    
    private final long timeoutMilliseconds;
    
    private final long intervalMilliseconds;
    
    private final Consumer<State> stateListener;
    
    private final ScheduledThreadPoolExecutor executor;
    
    private long leaseId;
    
    private long lastLostLeaseId;
    
    private CloseableClient keepAliveClient;
    
    private boolean closed;
    
    EtcdSession(final Lease leaseClient, final long ttlSeconds, final long timeoutMilliseconds, final Consumer<State> stateListener) {
        this(leaseClient, ttlSeconds, timeoutMilliseconds, DEFAULT_INTERVAL_MILLISECONDS, stateListener);
    }
    
    EtcdSession(final Lease leaseClient, final long ttlSeconds, final long timeoutMilliseconds, final long intervalMilliseconds, final Consumer<State> stateListener) {
        this.leaseClient = leaseClient;
        this.ttlSeconds = ttlSeconds;
        this.timeoutMilliseconds = timeoutMilliseconds;
        this.intervalMilliseconds = intervalMilliseconds;
        this.stateListener = stateListener;
        executor = new ScheduledThreadPoolExecutor(1, new ThreadFactoryBuilder().setNameFormat("ElasticJob-Etcd-Session-%d").setDaemon(true).build());
    }
    
    /**
     * Start the session, grant a lease and keep it alive.
     *
     * @throws RegException if the lease cannot be granted
     */
    void start() {
        long newLeaseId = grant();
        synchronized (this) {
            leaseId = newLeaseId;
        }
        attachKeepAlive(newLeaseId);
        executor.scheduleWithFixedDelay(this::checkLease, intervalMilliseconds, intervalMilliseconds, TimeUnit.MILLISECONDS);
    }
    
    /**
     * Get the id of the lease which ephemeral keys are attached to.
     *
     * @return id of the lease
     * @throws IllegalStateException if the session is not started or has been closed
     */
    synchronized long getLeaseId() {
        Preconditions.checkState(!closed && 0L != leaseId, "Etcd session is not started or has been closed.");
        return leaseId;
    }
    
    /**
     * Close the session, revoke the lease so that all the ephemeral keys are removed immediately.
     */
    void close() {
        CloseableClient keepAliveClientToClose;
        long leaseIdToRevoke;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            keepAliveClientToClose = keepAliveClient;
            keepAliveClient = null;
            leaseIdToRevoke = leaseId;
        }
        executor.shutdownNow();
        if (null != keepAliveClientToClose) {
            keepAliveClientToClose.close();
        }
        if (0L != leaseIdToRevoke) {
            EtcdRegistryCenter.revokeLease(leaseClient, leaseIdToRevoke, timeoutMilliseconds);
        }
    }
    
    private long grant() {
        try {
            return leaseClient.grant(ttlSeconds, timeoutMilliseconds, TimeUnit.MILLISECONDS).get().getID();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new RegException(new IllegalStateException(String.format("Cannot grant etcd session lease of %s seconds.", ttlSeconds), ex));
        }
    }
    
    private void attachKeepAlive(final long targetLeaseId) {
        CloseableClient newKeepAliveClient = leaseClient.keepAlive(targetLeaseId, new EtcdKeepAliveObserver(targetLeaseId, this::onLeaseLost));
        boolean stale;
        synchronized (this) {
            stale = closed || targetLeaseId != leaseId;
            if (!stale) {
                keepAliveClient = newKeepAliveClient;
            }
        }
        if (stale) {
            newKeepAliveClient.close();
        }
    }
    
    private void onLeaseLost(final long lostLeaseId) {
        try {
            executor.execute(() -> recover(lostLeaseId));
        } catch (final RejectedExecutionException ex) {
            log.debug("Elastic job: etcd session is closed, ignore the lost lease {}.", Long.toHexString(lostLeaseId), ex);
        }
    }
    
    private void checkLease() {
        long checkedLeaseId;
        synchronized (this) {
            if (closed || leaseId == lastLostLeaseId) {
                return;
            }
            checkedLeaseId = leaseId;
        }
        try {
            // The TTL of a lease which does not exist is -1
            if (0L > leaseClient.timeToLive(checkedLeaseId, LeaseOption.DEFAULT).get(timeoutMilliseconds, TimeUnit.MILLISECONDS).getTTL()) {
                recover(checkedLeaseId);
            }
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.debug("Elastic job: cannot check etcd session lease {}.", Long.toHexString(checkedLeaseId), ex);
        }
    }
    
    private void recover(final long lostLeaseId) {
        CloseableClient lostKeepAliveClient;
        synchronized (this) {
            if (closed || lostLeaseId != leaseId || lostLeaseId == lastLostLeaseId) {
                return;
            }
            lastLostLeaseId = lostLeaseId;
            lostKeepAliveClient = keepAliveClient;
            keepAliveClient = null;
        }
        log.warn("Elastic job: etcd session lease {} is lost, grant a new one.", Long.toHexString(lostLeaseId));
        fire(State.UNAVAILABLE);
        if (null != lostKeepAliveClient) {
            lostKeepAliveClient.close();
        }
        EtcdRegistryCenter.revokeLease(leaseClient, lostLeaseId, timeoutMilliseconds);
        reestablish();
    }
    
    private void reestablish() {
        long newLeaseId;
        try {
            newLeaseId = grant();
        } catch (final RegException ex) {
            retryReestablish(ex);
            return;
        }
        boolean stale;
        synchronized (this) {
            stale = closed;
            if (!stale) {
                leaseId = newLeaseId;
            }
        }
        if (stale) {
            EtcdRegistryCenter.revokeLease(leaseClient, newLeaseId, timeoutMilliseconds);
            return;
        }
        try {
            attachKeepAlive(newLeaseId);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            EtcdRegistryCenter.revokeLease(leaseClient, newLeaseId, timeoutMilliseconds);
            retryReestablish(ex);
            return;
        }
        log.info("Elastic job: etcd session lease {} is granted.", Long.toHexString(newLeaseId));
        fire(State.RECONNECTED);
    }
    
    private void retryReestablish(final Exception cause) {
        if (isClosed()) {
            return;
        }
        log.warn("Elastic job: cannot grant a new etcd session lease, retry after {} milliseconds: {}", intervalMilliseconds, cause.toString());
        log.debug("Elastic job: failure of granting a new etcd session lease.", cause);
        try {
            executor.schedule(this::reestablish, intervalMilliseconds, TimeUnit.MILLISECONDS);
        } catch (final RejectedExecutionException ex) {
            log.debug("Elastic job: etcd session is closed, stop granting a new lease.", ex);
        }
    }
    
    private synchronized boolean isClosed() {
        return closed;
    }
    
    private void fire(final State state) {
        try {
            stateListener.accept(state);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            log.error("Elastic job: failed to notify the connection state {} of etcd session.", state, ex);
        }
    }
}
