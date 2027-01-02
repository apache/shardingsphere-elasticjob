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

import com.google.common.util.concurrent.Uninterruptibles;
import io.etcd.jetcd.Lease;
import io.etcd.jetcd.lease.LeaseGrantResponse;
import io.etcd.jetcd.lease.LeaseKeepAliveResponse;
import io.etcd.jetcd.lease.LeaseRevokeResponse;
import io.etcd.jetcd.lease.LeaseTimeToLiveResponse;
import io.etcd.jetcd.support.CloseableClient;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EtcdSessionTest {
    
    private static final long TTL_SECONDS = 30L;
    
    private static final long TIMEOUT_MILLISECONDS = 5000L;
    
    private static final long RETRY_INTERVAL_MILLISECONDS = 10L;
    
    @Mock
    private Lease leaseClient;
    
    private final AtomicInteger grantCount = new AtomicInteger();
    
    private final AtomicLong nanoClock = new AtomicLong();
    
    private final List<String> events = new CopyOnWriteArrayList<>();
    
    private final AtomicReference<Thread> notifyThread = new AtomicReference<>();
    
    private final Map<Long, CloseableClient> keepAliveClients = new HashMap<>();
    
    private EtcdSession session;
    
    @BeforeEach
    void setUp() {
        lenient().when(leaseClient.revoke(anyLong())).thenReturn(CompletableFuture.completedFuture(mock(LeaseRevokeResponse.class)));
        session = new EtcdSession(leaseClient, TTL_SECONDS, TIMEOUT_MILLISECONDS, RETRY_INTERVAL_MILLISECONDS, nanoClock::get, this::record);
    }
    
    @AfterEach
    void tearDown() {
        session.close();
    }
    
    @Test
    void assertReconnectionIsReportedOnceWhenLeaseIsKeptAliveTwiceBeforeItIsReported() {
        session.close();
        CountDownLatch release = new CountDownLatch(1);
        session = new EtcdSession(leaseClient, TTL_SECONDS, TIMEOUT_MILLISECONDS, RETRY_INTERVAL_MILLISECONDS, nanoClock::get, state -> {
            record(state);
            Uninterruptibles.awaitUninterruptibly(release, 10L, TimeUnit.SECONDS);
        });
        stubGrant(1L);
        stubKeepAlive(1L);
        session.start();
        setClockMilliseconds(23000L);
        awaitEvents("LOST@grant1");
        StreamObserver<LeaseKeepAliveResponse> observer = keepAliveObserver(1L);
        // The thread which reports is still busy with the loss, so both renewals are handled before either reconnection is reported.
        observer.onNext(keepAliveResponse(TTL_SECONDS));
        observer.onNext(keepAliveResponse(TTL_SECONDS));
        release.countDown();
        assertEventsStay("LOST@grant1", "RECONNECTED@grant1");
    }
    
    private void record(final State state) {
        notifyThread.set(Thread.currentThread());
        events.add(state + "@grant" + grantCount.get());
    }
    
    @Test
    void assertStartGrantsLeaseAndKeepsItAlive() {
        stubGrant(1L);
        stubKeepAlive(1L);
        session.start();
        verify(keepAliveClients.get(1L), never()).close();
        verify(leaseClient, never()).revoke(anyLong());
        assertThat(session.getLeaseId(), is(1L));
        verify(leaseClient).grant(TTL_SECONDS, TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS);
        verify(leaseClient).keepAlive(eq(1L), any());
        assertThat(events, is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertLeaseIdIsNotAvailableBeforeStart() {
        assertThrows(IllegalStateException.class, session::getLeaseId);
    }
    
    @Test
    void assertStartFailsIfLeaseCannotBeGranted() {
        stubGrant(new StatusRuntimeException(Status.DEADLINE_EXCEEDED));
        assertThrows(RegException.class, session::start);
        assertThrows(IllegalStateException.class, session::getLeaseId);
        verify(leaseClient, never()).keepAlive(anyLong(), any());
    }
    
    @Test
    void assertCloseRevokesLeaseAndStopsKeepAlive() {
        stubGrant(1L);
        stubKeepAlive(1L);
        session.start();
        session.close();
        InOrder inOrder = inOrder(keepAliveClients.get(1L), leaseClient);
        inOrder.verify(keepAliveClients.get(1L)).close();
        inOrder.verify(leaseClient).revoke(1L);
        assertThrows(IllegalStateException.class, session::getLeaseId);
        session.close();
        verify(leaseClient, times(1)).revoke(1L);
    }
    
    @Test
    void assertCloseToleratesExpiredLease() {
        stubGrant(1L);
        stubKeepAlive(1L);
        when(leaseClient.revoke(1L)).thenReturn(failedFuture(new StatusRuntimeException(Status.NOT_FOUND.withDescription("etcdserver: requested lease not found"))));
        session.start();
        assertDoesNotThrow(session::close);
        verify(leaseClient).revoke(1L);
    }
    
    @Test
    void assertCloseDoesNotWaitForeverIfEtcdIsUnreachable() {
        LeaseGrantResponse grantResponse = grantResponse(1L);
        when(leaseClient.grant(TTL_SECONDS, 50L, TimeUnit.MILLISECONDS)).thenReturn(CompletableFuture.completedFuture(grantResponse));
        stubKeepAlive(1L);
        when(leaseClient.revoke(1L)).thenReturn(new CompletableFuture<>());
        EtcdSession shortTimeoutSession = new EtcdSession(leaseClient, TTL_SECONDS, 50L, RETRY_INTERVAL_MILLISECONDS, nanoClock::get, this::record);
        shortTimeoutSession.start();
        assertDoesNotThrow(shortTimeoutSession::close);
        verify(leaseClient).revoke(1L);
    }
    
    @Test
    void assertLostLeaseIsReplacedWhenKeepAliveCompletes() {
        stubGrant(1L, 2L);
        stubKeepAlive(1L);
        stubKeepAlive(2L);
        session.start();
        keepAliveObserver(1L).onCompleted();
        awaitEvents("LOST@grant1", "RECONNECTED@grant2");
        assertThat(session.getLeaseId(), is(2L));
        InOrder inOrder = inOrder(keepAliveClients.get(1L), leaseClient);
        inOrder.verify(keepAliveClients.get(1L)).close();
        inOrder.verify(leaseClient).revoke(1L);
        inOrder.verify(leaseClient).grant(TTL_SECONDS, TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS);
        inOrder.verify(leaseClient).keepAlive(eq(2L), any());
        assertThat(notifyThread.get().getName(), startsWith("ElasticJob-Etcd-Session-"));
        assertTrue(notifyThread.get().isDaemon());
    }
    
    @Test
    void assertLostLeaseIsReplacedWhenKeepAliveFails() {
        stubGrant(1L, 2L);
        stubKeepAlive(1L);
        stubKeepAlive(2L);
        when(leaseClient.revoke(1L)).thenReturn(failedFuture(new StatusRuntimeException(Status.NOT_FOUND.withDescription("etcdserver: requested lease not found"))));
        session.start();
        keepAliveObserver(1L).onError(new StatusRuntimeException(Status.NOT_FOUND.withDescription("etcdserver: requested lease not found")));
        awaitEvents("LOST@grant1", "RECONNECTED@grant2");
        assertThat(session.getLeaseId(), is(2L));
    }
    
    @Test
    void assertLeaseUnknownToEtcdIsReplacedWithoutWaitingForKeepAlive() {
        stubGrant(1L, 2L);
        stubKeepAlive(1L);
        stubKeepAlive(2L);
        LeaseTimeToLiveResponse unknownLeaseResponse = timeToLiveResponse(-1L);
        LeaseTimeToLiveResponse aliveLeaseResponse = timeToLiveResponse(TTL_SECONDS);
        when(leaseClient.timeToLive(eq(1L), any())).thenReturn(CompletableFuture.completedFuture(unknownLeaseResponse));
        lenient().when(leaseClient.timeToLive(eq(2L), any())).thenReturn(CompletableFuture.completedFuture(aliveLeaseResponse));
        session.start();
        awaitEvents("LOST@grant1", "RECONNECTED@grant2");
        assertThat(session.getLeaseId(), is(2L));
    }
    
    @Test
    void assertLeaseIsKeptIfItCannotBeChecked() {
        stubGrant(1L);
        stubKeepAlive(1L);
        AtomicInteger checkCount = new AtomicInteger();
        when(leaseClient.timeToLive(eq(1L), any())).thenAnswer(invocation -> {
            checkCount.incrementAndGet();
            return failedFuture(new StatusRuntimeException(Status.UNAVAILABLE));
        });
        session.start();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> 3 <= checkCount.get());
        assertThat(events, is(Collections.<String>emptyList()));
        assertThat(session.getLeaseId(), is(1L));
    }
    
    @Test
    void assertSessionIsReportedLostOnceWhenLeaseIsNotKeptAliveForThreeQuartersOfItsTtl() {
        stubGrant(1L);
        stubKeepAlive(1L);
        session.start();
        setClockMilliseconds(22499L);
        assertEventsStay();
        setClockMilliseconds(22500L);
        awaitEvents("LOST@grant1");
        setClockMilliseconds(29000L);
        assertEventsStay("LOST@grant1");
    }
    
    @Test
    void assertKeepAlivePutsOffReportOfLoss() {
        stubGrant(1L);
        stubKeepAlive(1L);
        session.start();
        setClockMilliseconds(20000L);
        keepAliveObserver(1L).onNext(keepAliveResponse(TTL_SECONDS));
        setClockMilliseconds(42499L);
        assertEventsStay();
        setClockMilliseconds(42500L);
        awaitEvents("LOST@grant1");
    }
    
    @Test
    void assertSessionIsReportedReconnectedWhenLeaseIsKeptAliveAfterItWasReportedLost() {
        stubGrant(1L);
        stubKeepAlive(1L);
        session.start();
        setClockMilliseconds(23000L);
        awaitEvents("LOST@grant1");
        keepAliveObserver(1L).onNext(keepAliveResponse(TTL_SECONDS));
        awaitEvents("LOST@grant1", "RECONNECTED@grant1");
        assertThat(session.getLeaseId(), is(1L));
        setClockMilliseconds(45500L);
        awaitEvents("LOST@grant1", "RECONNECTED@grant1", "LOST@grant1");
    }
    
    @Test
    void assertLossOfLeaseWhichWasReportedBeforeIsNotReportedAgain() {
        stubGrant(1L, 2L);
        stubKeepAlive(1L);
        stubKeepAlive(2L);
        session.start();
        setClockMilliseconds(23000L);
        awaitEvents("LOST@grant1");
        keepAliveObserver(1L).onCompleted();
        awaitEvents("LOST@grant1", "RECONNECTED@grant2");
        assertThat(session.getLeaseId(), is(2L));
        setClockMilliseconds(45499L);
        assertEventsStay("LOST@grant1", "RECONNECTED@grant2");
        setClockMilliseconds(45500L);
        awaitEvents("LOST@grant1", "RECONNECTED@grant2", "LOST@grant2");
    }
    
    @Test
    void assertKeepAliveOfLostLeaseIsNotReportedAsReconnection() {
        stubGrant(1L, new StatusRuntimeException(Status.UNAVAILABLE));
        stubKeepAlive(1L);
        session.start();
        setClockMilliseconds(23000L);
        awaitEvents("LOST@grant1");
        StreamObserver<LeaseKeepAliveResponse> observer = keepAliveObserver(1L);
        observer.onCompleted();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> 3 <= grantCount.get());
        observer.onNext(keepAliveResponse(TTL_SECONDS));
        assertEventsStay("LOST@grant1");
    }
    
    @Test
    void assertKeepAliveOfReplacedLeaseDoesNotPutOffReportOfLoss() {
        stubGrant(1L, 2L);
        stubKeepAlive(1L);
        stubKeepAlive(2L);
        session.start();
        StreamObserver<LeaseKeepAliveResponse> replacedObserver = keepAliveObserver(1L);
        replacedObserver.onCompleted();
        awaitEvents("LOST@grant1", "RECONNECTED@grant2");
        setClockMilliseconds(20000L);
        replacedObserver.onNext(keepAliveResponse(TTL_SECONDS));
        setClockMilliseconds(22500L);
        awaitEvents("LOST@grant1", "RECONNECTED@grant2", "LOST@grant2");
    }
    
    @Test
    void assertLongerTtlWhichEtcdGrantsPutsOffReportOfLoss() {
        stubGrant(1L);
        stubKeepAlive(1L);
        session.start();
        keepAliveObserver(1L).onNext(keepAliveResponse(40L));
        setClockMilliseconds(29999L);
        assertEventsStay();
        setClockMilliseconds(30000L);
        awaitEvents("LOST@grant1");
    }
    
    @Test
    void assertShortTtlIsCheckedMoreOftenThanTheInterval() {
        stubGrantOfTtl(1L, 1L);
        stubKeepAlive(1L);
        EtcdSession rarelyCheckingSession = new EtcdSession(leaseClient, 1L, TIMEOUT_MILLISECONDS, 60000L, nanoClock::get, this::record);
        try {
            rarelyCheckingSession.start();
            setClockMilliseconds(750L);
            awaitEvents("LOST@grant1");
        } finally {
            rarelyCheckingSession.close();
        }
    }
    
    @Test
    void assertNewLeaseIsGrantedAgainUntilItSucceeds() {
        stubGrant(1L, new StatusRuntimeException(Status.UNAVAILABLE), new StatusRuntimeException(Status.DEADLINE_EXCEEDED), 2L);
        stubKeepAlive(1L);
        stubKeepAlive(2L);
        session.start();
        keepAliveObserver(1L).onCompleted();
        awaitEvents("LOST@grant1", "RECONNECTED@grant4");
        verify(leaseClient, times(4)).grant(TTL_SECONDS, TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS);
        assertThat(session.getLeaseId(), is(2L));
    }
    
    @Test
    void assertLeaseIsNotChangedWhileNewLeaseCannotBeGranted() {
        stubGrant(1L, new StatusRuntimeException(Status.UNAVAILABLE));
        stubKeepAlive(1L);
        session.start();
        keepAliveObserver(1L).onCompleted();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> 4 <= grantCount.get());
        assertThat(events, is(Arrays.asList("LOST@grant1")));
        assertThat(session.getLeaseId(), is(1L));
    }
    
    @Test
    void assertLossOfLeaseWhichCannotBeReplacedIsNotReportedAgainWhenItIsOverdue() {
        stubGrant(1L, new StatusRuntimeException(Status.UNAVAILABLE));
        stubKeepAlive(1L);
        session.start();
        keepAliveObserver(1L).onCompleted();
        awaitEvents("LOST@grant1");
        setClockMilliseconds(22500L);
        assertEventsStay("LOST@grant1");
    }
    
    @Test
    void assertTimeWhichTheGrantOfLeaseTakesCountsAgainstItsTtl() {
        LeaseGrantResponse response = grantResponse(1L);
        when(leaseClient.grant(TTL_SECONDS, TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS)).thenAnswer(invocation -> {
            grantCount.incrementAndGet();
            // The lease may have been granted as soon as it was asked for, and its response takes long to arrive.
            setClockMilliseconds(5000L);
            return CompletableFuture.completedFuture(response);
        });
        stubKeepAlive(1L);
        session.start();
        setClockMilliseconds(22500L);
        awaitEvents("LOST@grant1");
    }
    
    @Test
    void assertNotificationOfReplacedLeaseIsIgnored() {
        stubGrant(1L, 2L);
        stubKeepAlive(1L);
        stubKeepAlive(2L);
        session.start();
        StreamObserver<LeaseKeepAliveResponse> replacedObserver = keepAliveObserver(1L);
        replacedObserver.onCompleted();
        awaitEvents("LOST@grant1", "RECONNECTED@grant2");
        replacedObserver.onCompleted();
        replacedObserver.onError(new StatusRuntimeException(Status.NOT_FOUND));
        Awaitility.await().during(300L, TimeUnit.MILLISECONDS).atMost(5L, TimeUnit.SECONDS).until(() -> 2 == events.size());
        verify(leaseClient, times(2)).grant(TTL_SECONDS, TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS);
        assertThat(session.getLeaseId(), is(2L));
    }
    
    @Test
    void assertRepeatedNotificationOfLostLeaseIsIgnored() {
        stubGrant(1L, 2L);
        stubKeepAlive(1L);
        stubKeepAlive(2L);
        session.start();
        StreamObserver<LeaseKeepAliveResponse> lostObserver = keepAliveObserver(1L);
        lostObserver.onCompleted();
        lostObserver.onError(new StatusRuntimeException(Status.NOT_FOUND));
        lostObserver.onCompleted();
        awaitEvents("LOST@grant1", "RECONNECTED@grant2");
        Awaitility.await().during(300L, TimeUnit.MILLISECONDS).atMost(5L, TimeUnit.SECONDS).until(() -> 2 == events.size());
        verify(leaseClient, times(2)).grant(TTL_SECONDS, TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS);
        verify(leaseClient, times(1)).revoke(1L);
    }
    
    @Test
    void assertReplacedLeaseCanBeLostAgain() {
        stubGrant(1L, 2L, 3L);
        stubKeepAlive(1L);
        stubKeepAlive(2L);
        stubKeepAlive(3L);
        session.start();
        keepAliveObserver(1L).onCompleted();
        awaitEvents("LOST@grant1", "RECONNECTED@grant2");
        keepAliveObserver(2L).onCompleted();
        awaitEvents("LOST@grant1", "RECONNECTED@grant2", "LOST@grant2", "RECONNECTED@grant3");
        assertThat(session.getLeaseId(), is(3L));
        verify(leaseClient).revoke(2L);
    }
    
    @Test
    void assertFailureOfListenerDoesNotStopRecovery() {
        List<State> states = new CopyOnWriteArrayList<>();
        EtcdSession failingSession = new EtcdSession(leaseClient, TTL_SECONDS, TIMEOUT_MILLISECONDS, RETRY_INTERVAL_MILLISECONDS, nanoClock::get, state -> {
            states.add(state);
            throw new IllegalStateException("listener failure");
        });
        try {
            stubGrant(1L, 2L);
            stubKeepAlive(1L);
            stubKeepAlive(2L);
            failingSession.start();
            keepAliveObserver(1L).onCompleted();
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> 2 == states.size());
            assertThat(states, is(Arrays.asList(State.LOST, State.RECONNECTED)));
            assertThat(failingSession.getLeaseId(), is(2L));
        } finally {
            failingSession.close();
        }
    }
    
    @Test
    void assertCloseWhileRecoveringStopsGrantingLeases() {
        stubGrant(1L, new StatusRuntimeException(Status.UNAVAILABLE));
        stubKeepAlive(1L);
        session.start();
        keepAliveObserver(1L).onCompleted();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> 3 <= grantCount.get());
        Thread sessionThread = notifyThread.get();
        session.close();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> !sessionThread.isAlive());
        int grantsAfterClose = grantCount.get();
        Awaitility.await().during(200L, TimeUnit.MILLISECONDS).atMost(5L, TimeUnit.SECONDS).until(() -> grantsAfterClose == grantCount.get());
        assertThat(events, is(Arrays.asList("LOST@grant1")));
    }
    
    @Test
    void assertNotificationAfterCloseIsIgnored() {
        stubGrant(1L);
        stubKeepAlive(1L);
        session.start();
        StreamObserver<LeaseKeepAliveResponse> observer = keepAliveObserver(1L);
        session.close();
        assertDoesNotThrow(() -> observer.onError(new StatusRuntimeException(Status.CANCELLED)));
        assertDoesNotThrow(observer::onCompleted);
        assertDoesNotThrow(() -> observer.onNext(keepAliveResponse(TTL_SECONDS)));
        assertThat(events, is(Collections.<String>emptyList()));
        verify(leaseClient, times(1)).grant(TTL_SECONDS, TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS);
    }
    
    private LeaseTimeToLiveResponse timeToLiveResponse(final long ttl) {
        LeaseTimeToLiveResponse result = mock(LeaseTimeToLiveResponse.class);
        lenient().when(result.getTTL()).thenReturn(ttl);
        return result;
    }
    
    private LeaseGrantResponse grantResponse(final long leaseId) {
        LeaseGrantResponse result = mock(LeaseGrantResponse.class);
        when(result.getID()).thenReturn(leaseId);
        return result;
    }
    
    private void stubGrant(final Object... outcomes) {
        stubGrantOfTtl(TTL_SECONDS, outcomes);
    }
    
    private void stubGrantOfTtl(final long ttlSeconds, final Object... outcomes) {
        List<CompletableFuture<LeaseGrantResponse>> futures = new CopyOnWriteArrayList<>();
        for (Object each : outcomes) {
            futures.add(each instanceof Throwable ? failedFuture((Throwable) each) : CompletableFuture.completedFuture(grantResponse((Long) each)));
        }
        when(leaseClient.grant(ttlSeconds, TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS)).thenAnswer(invocation -> futures.get(Math.min(grantCount.incrementAndGet(), futures.size()) - 1));
    }
    
    private void stubKeepAlive(final long leaseId) {
        CloseableClient keepAliveClient = mock(CloseableClient.class);
        keepAliveClients.put(leaseId, keepAliveClient);
        when(leaseClient.keepAlive(eq(leaseId), any())).thenReturn(keepAliveClient);
    }
    
    @SuppressWarnings("unchecked")
    private StreamObserver<LeaseKeepAliveResponse> keepAliveObserver(final long leaseId) {
        ArgumentCaptor<StreamObserver<LeaseKeepAliveResponse>> captor = ArgumentCaptor.forClass(StreamObserver.class);
        verify(leaseClient).keepAlive(eq(leaseId), captor.capture());
        return captor.getValue();
    }
    
    private LeaseKeepAliveResponse keepAliveResponse(final long ttl) {
        LeaseKeepAliveResponse result = mock(LeaseKeepAliveResponse.class);
        lenient().when(result.getTTL()).thenReturn(ttl);
        return result;
    }
    
    private void setClockMilliseconds(final long milliseconds) {
        nanoClock.set(TimeUnit.MILLISECONDS.toNanos(milliseconds));
    }
    
    // The session checks the clock every few milliseconds, so what stays for a while has been checked.
    private void assertEventsStay(final String... expected) {
        Awaitility.await().pollInterval(10L, TimeUnit.MILLISECONDS).during(100L, TimeUnit.MILLISECONDS).atMost(10L, TimeUnit.SECONDS).until(() -> Arrays.asList(expected).equals(events));
    }
    
    private void awaitEvents(final String... expected) {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> expected.length <= events.size());
        assertThat(events, is(Arrays.asList(expected)));
    }
    
    private <T> CompletableFuture<T> failedFuture(final Throwable cause) {
        CompletableFuture<T> result = new CompletableFuture<>();
        result.completeExceptionally(cause);
        return result;
    }
}
