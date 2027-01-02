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

import io.etcd.jetcd.ByteSequence;
import io.etcd.jetcd.KV;
import io.etcd.jetcd.Lease;
import io.etcd.jetcd.Lock;
import io.etcd.jetcd.Response;
import io.etcd.jetcd.Txn;
import io.etcd.jetcd.kv.GetResponse;
import io.etcd.jetcd.kv.PutResponse;
import io.etcd.jetcd.kv.TxnResponse;
import io.etcd.jetcd.lease.LeaseGrantResponse;
import io.etcd.jetcd.lease.LeaseKeepAliveResponse;
import io.etcd.jetcd.lease.LeaseRevokeResponse;
import io.etcd.jetcd.lock.LockResponse;
import io.etcd.jetcd.lock.UnlockResponse;
import io.etcd.jetcd.op.Cmp;
import io.etcd.jetcd.op.Op;
import io.etcd.jetcd.options.GetOption;
import io.etcd.jetcd.options.PutOption;
import io.etcd.jetcd.support.CloseableClient;
import io.grpc.stub.StreamObserver;
import org.apache.curator.test.InstanceSpec;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.internal.configuration.plugins.Plugins;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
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
class EtcdRegistryCenterSessionTest {
    
    private static final String KEY = "/job/instances/127.0.0.1@-@1";
    
    private static final String LOCK_KEY = "/job/leader/election/latch";
    
    @Mock
    private KV kvClient;
    
    @Mock
    private Lease leaseClient;
    
    @Mock
    private Lock lockClient;
    
    @Mock
    private CloseableClient sessionKeepAliveClient;
    
    private EtcdRegistryCenter registryCenter;
    
    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        registryCenter = new EtcdRegistryCenter(new EtcdConfiguration("http://localhost:2379", "test"));
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("kvClient"), registryCenter, kvClient);
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("leaseClient"), registryCenter, leaseClient);
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("lockClient"), registryCenter, lockClient);
        lenient().when(leaseClient.revoke(anyLong())).thenReturn(CompletableFuture.completedFuture(mock(LeaseRevokeResponse.class)));
    }
    
    @Test
    void assertPersistEphemeralAttachesKeyToSessionLease() throws ReflectiveOperationException {
        stubGrant(1L);
        stubSessionKeepAlive(1L);
        startSession();
        stubPut();
        registryCenter.persistEphemeral(KEY, "value");
        ArgumentCaptor<PutOption> optionCaptor = ArgumentCaptor.forClass(PutOption.class);
        verify(kvClient).put(eq(toByteSequence(KEY)), eq(toByteSequence("value")), optionCaptor.capture());
        assertThat(optionCaptor.getValue().getLeaseId(), is(1L));
        verify(leaseClient).keepAlive(eq(1L), any());
    }
    
    @Test
    void assertPersistEphemeralSequentialAttachesKeyToSessionLease() throws ReflectiveOperationException {
        stubGrant(1L);
        stubSessionKeepAlive(1L);
        startSession();
        GetResponse revisionResponse = mock(GetResponse.class);
        Response.Header header = mock(Response.Header.class);
        when(header.getRevision()).thenReturn(10L);
        when(revisionResponse.getHeader()).thenReturn(header);
        when(kvClient.get(any(ByteSequence.class), any(GetOption.class))).thenReturn(CompletableFuture.completedFuture(revisionResponse));
        Txn txn = stubTransaction();
        registryCenter.persistEphemeralSequential("/job/sharding/0/running-");
        ArgumentCaptor<Op> opCaptor = ArgumentCaptor.forClass(Op.class);
        verify(txn).Then(opCaptor.capture());
        ArgumentCaptor<Cmp> cmpCaptor = ArgumentCaptor.forClass(Cmp.class);
        verify(txn).If(cmpCaptor.capture());
        ByteSequence actualKey = ByteSequence.from((com.google.protobuf.ByteString) ReflectionUtils.getFieldValue(cmpCaptor.getValue(), "key"));
        assertThat(actualKey.toString(StandardCharsets.UTF_8), startsWith("/job/sharding/0/running-"));
        assertThat(((PutOption) ReflectionUtils.getFieldValue(opCaptor.getValue(), "option")).getLeaseId(), is(1L));
    }
    
    @Test
    void assertCompareAndSetEphemeralAttachesKeyToSessionLease() throws ReflectiveOperationException {
        stubGrant(1L);
        stubSessionKeepAlive(1L);
        startSession();
        Txn txn = stubTransaction();
        assertTrue(registryCenter.compareAndSet(KEY, null, "value", true));
        assertThat(getLeaseIdOfPut(txn), is(1L));
    }
    
    @Test
    void assertCompareAndSetWhichIsNotEphemeralDoesNotAttachKeyToSessionLease() {
        Txn txn = stubTransaction();
        assertTrue(registryCenter.compareAndSet(KEY, "old", "value", false));
        assertThat(getLeaseIdOfPut(txn), is(0L));
    }
    
    @Test
    void assertCompareAndSetEphemeralFailsAfterClose() throws ReflectiveOperationException {
        stubGrant(1L);
        stubSessionKeepAlive(1L);
        startSession();
        registryCenter.close();
        assertThrows(RegException.class, () -> registryCenter.compareAndSet(KEY, null, "value", true));
        verify(kvClient, never()).txn();
    }
    
    @Test
    void assertEphemeralKeysAreNotPersistedAfterClose() throws ReflectiveOperationException {
        stubGrant(1L);
        stubSessionKeepAlive(1L);
        startSession();
        registryCenter.close();
        assertThrows(RegException.class, () -> registryCenter.persistEphemeral(KEY, "value"));
        assertThrows(RegException.class, () -> registryCenter.persistEphemeralSequential(KEY));
        verify(kvClient, never()).put(any(ByteSequence.class), any(ByteSequence.class), any(PutOption.class));
    }
    
    @Test
    void assertConnectionStateListenersAreNotifiedWhenSessionIsLost() throws ReflectiveOperationException {
        stubGrant(1L, 2L);
        stubSessionKeepAlive(1L);
        stubSessionKeepAlive(2L);
        startSession();
        RecordingListener firstListener = new RecordingListener();
        RecordingListener secondListener = new RecordingListener();
        registryCenter.addConnectionStateChangedEventListener("/first", firstListener);
        registryCenter.addConnectionStateChangedEventListener("/second", secondListener);
        keepAliveObserver(1L).onCompleted();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> 2 == firstListener.getStates().size() && 2 == secondListener.getStates().size());
        assertThat(firstListener.getStates(), is(Arrays.asList(State.LOST, State.RECONNECTED)));
        assertThat(secondListener.getStates(), is(Arrays.asList(State.LOST, State.RECONNECTED)));
        assertThat(firstListener.getRegistryCenters(), is(Arrays.<CoordinatorRegistryCenter>asList(registryCenter, registryCenter)));
        stubPut();
        registryCenter.persistEphemeral(KEY, "value");
        ArgumentCaptor<PutOption> optionCaptor = ArgumentCaptor.forClass(PutOption.class);
        verify(kvClient).put(eq(toByteSequence(KEY)), eq(toByteSequence("value")), optionCaptor.capture());
        assertThat(optionCaptor.getValue().getLeaseId(), is(2L));
    }
    
    @Test
    void assertRemovedConnectionStateListenerIsNotNotified() throws ReflectiveOperationException {
        stubGrant(1L, 2L);
        stubSessionKeepAlive(1L);
        stubSessionKeepAlive(2L);
        startSession();
        RecordingListener removedListener = new RecordingListener();
        RecordingListener remainingListener = new RecordingListener();
        registryCenter.addConnectionStateChangedEventListener("/removed", removedListener);
        registryCenter.addConnectionStateChangedEventListener("/remaining", remainingListener);
        registryCenter.removeConnStateListener("/removed");
        keepAliveObserver(1L).onCompleted();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> 2 == remainingListener.getStates().size());
        assertThat(removedListener.getStates(), is(Collections.<State>emptyList()));
    }
    
    @Test
    void assertFailureOfListenerDoesNotAffectOtherListeners() throws ReflectiveOperationException {
        stubGrant(1L, 2L);
        stubSessionKeepAlive(1L);
        stubSessionKeepAlive(2L);
        startSession();
        RecordingListener listener = new RecordingListener();
        registryCenter.addConnectionStateChangedEventListener("/job", (regCenter, newState) -> {
            throw new IllegalStateException("listener failure");
        });
        registryCenter.addConnectionStateChangedEventListener("/job", listener);
        keepAliveObserver(1L).onCompleted();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> 2 == listener.getStates().size());
        assertThat(listener.getStates(), is(Arrays.asList(State.LOST, State.RECONNECTED)));
    }
    
    @Test
    void assertExecuteInLeaderKeepsLockLeaseAliveWhileHoldingLock() throws ReflectiveOperationException {
        stubGrant(1L, 2L);
        stubSessionKeepAlive(1L);
        CloseableClient lockKeepAliveClient = mock(CloseableClient.class);
        when(leaseClient.keepAlive(eq(2L), any())).thenReturn(lockKeepAliveClient);
        LockResponse lockResponse = mockLockResponse();
        when(lockClient.lock(toByteSequence(LOCK_KEY), 2L)).thenReturn(CompletableFuture.completedFuture(lockResponse));
        when(lockClient.unlock(toByteSequence(LOCK_KEY + "/2"))).thenReturn(CompletableFuture.completedFuture(mock(UnlockResponse.class)));
        startSession();
        AtomicBoolean executed = new AtomicBoolean();
        registryCenter.executeInLeader(LOCK_KEY, () -> {
            // A renewal of the lock lease leaves the lock as it is.
            keepAliveObserver(2L).onNext(mock(LeaseKeepAliveResponse.class));
            verify(lockKeepAliveClient, never()).close();
            verify(leaseClient, never()).revoke(2L);
            executed.set(true);
        });
        assertTrue(executed.get());
        InOrder inOrder = inOrder(leaseClient, lockClient, lockKeepAliveClient);
        inOrder.verify(leaseClient).keepAlive(eq(2L), any());
        inOrder.verify(lockClient).lock(toByteSequence(LOCK_KEY), 2L);
        inOrder.verify(lockClient).unlock(toByteSequence(LOCK_KEY + "/2"));
        inOrder.verify(lockKeepAliveClient).close();
        inOrder.verify(leaseClient).revoke(2L);
        verify(leaseClient, never()).revoke(1L);
        registryCenter.close();
        verify(leaseClient, times(1)).revoke(2L);
        verify(leaseClient, times(1)).revoke(1L);
    }
    
    @Test
    void assertCloseRevokesLockLeaseOfRunningLeaderExecution() throws ReflectiveOperationException {
        stubGrant(1L, 2L);
        stubSessionKeepAlive(1L);
        when(leaseClient.keepAlive(eq(2L), any())).thenReturn(mock(CloseableClient.class));
        LockResponse lockResponse = mockLockResponse();
        when(lockClient.lock(toByteSequence(LOCK_KEY), 2L)).thenReturn(CompletableFuture.completedFuture(lockResponse));
        when(lockClient.unlock(toByteSequence(LOCK_KEY + "/2"))).thenReturn(CompletableFuture.completedFuture(mock(UnlockResponse.class)));
        startSession();
        registryCenter.executeInLeader(LOCK_KEY, () -> {
            registryCenter.close();
            verify(leaseClient).revoke(2L);
            verify(leaseClient).revoke(1L);
        });
    }
    
    @Test
    void assertExecuteInLeaderReleasesLockAndLeaseIfCallbackFails() throws ReflectiveOperationException {
        stubGrant(1L, 2L);
        stubSessionKeepAlive(1L);
        CloseableClient lockKeepAliveClient = mock(CloseableClient.class);
        when(leaseClient.keepAlive(eq(2L), any())).thenReturn(lockKeepAliveClient);
        LockResponse lockResponse = mockLockResponse();
        when(lockClient.lock(toByteSequence(LOCK_KEY), 2L)).thenReturn(CompletableFuture.completedFuture(lockResponse));
        when(lockClient.unlock(toByteSequence(LOCK_KEY + "/2"))).thenReturn(CompletableFuture.completedFuture(mock(UnlockResponse.class)));
        startSession();
        assertThrows(RegException.class, () -> registryCenter.executeInLeader(LOCK_KEY, () -> {
            throw new IllegalStateException("callback failure");
        }));
        verify(lockClient).unlock(toByteSequence(LOCK_KEY + "/2"));
        verify(lockKeepAliveClient).close();
        verify(leaseClient).revoke(2L);
    }
    
    @Test
    void assertInitFailsIfSessionCannotBeEstablished() {
        EtcdConfiguration config = new EtcdConfiguration("http://127.0.0.1:" + InstanceSpec.getRandomPort(), "test");
        config.setConnectionTimeoutMilliseconds(500L);
        EtcdRegistryCenter unreachableRegistryCenter = new EtcdRegistryCenter(config);
        assertThrows(RegException.class, unreachableRegistryCenter::init);
        unreachableRegistryCenter.close();
    }
    
    @Test
    void assertInitRejectsNonPositiveSessionTimeout() {
        EtcdConfiguration config = new EtcdConfiguration("http://localhost:2379", "test");
        config.setSessionTimeoutMilliseconds(0L);
        assertThrows(IllegalArgumentException.class, new EtcdRegistryCenter(config)::init);
    }
    
    private void startSession() throws ReflectiveOperationException {
        Method method = EtcdRegistryCenter.class.getDeclaredMethod("startSession");
        Plugins.getMemberAccessor().invoke(method, registryCenter);
    }
    
    private void stubGrant(final long first, final long... others) {
        LeaseGrantResponse firstResponse = mockGrantResponse(first);
        CompletableFuture<LeaseGrantResponse>[] otherFutures = newFutures(others);
        when(leaseClient.grant(30L, 5000L, TimeUnit.MILLISECONDS)).thenReturn(CompletableFuture.completedFuture(firstResponse), otherFutures);
    }
    
    @SuppressWarnings("unchecked")
    private CompletableFuture<LeaseGrantResponse>[] newFutures(final long... leaseIds) {
        CompletableFuture<LeaseGrantResponse>[] result = new CompletableFuture[leaseIds.length];
        for (int i = 0; i < leaseIds.length; i++) {
            result[i] = CompletableFuture.completedFuture(mockGrantResponse(leaseIds[i]));
        }
        return result;
    }
    
    private LeaseGrantResponse mockGrantResponse(final long leaseId) {
        LeaseGrantResponse result = mock(LeaseGrantResponse.class);
        when(result.getID()).thenReturn(leaseId);
        return result;
    }
    
    private LockResponse mockLockResponse() {
        LockResponse result = mock(LockResponse.class);
        when(result.getKey()).thenReturn(toByteSequence(LOCK_KEY + "/2"));
        return result;
    }
    
    private void stubSessionKeepAlive(final long leaseId) {
        when(leaseClient.keepAlive(eq(leaseId), any())).thenReturn(sessionKeepAliveClient);
    }
    
    private Txn stubTransaction() {
        Txn result = mock(Txn.class);
        TxnResponse response = mock(TxnResponse.class);
        when(response.isSucceeded()).thenReturn(true);
        when(kvClient.txn()).thenReturn(result);
        when(result.If(any(Cmp.class))).thenReturn(result);
        when(result.Then(any(Op.class))).thenReturn(result);
        when(result.commit()).thenReturn(CompletableFuture.completedFuture(response));
        return result;
    }
    
    private long getLeaseIdOfPut(final Txn txn) {
        ArgumentCaptor<Op> captor = ArgumentCaptor.forClass(Op.class);
        verify(txn).Then(captor.capture());
        return ((PutOption) ReflectionUtils.getFieldValue(captor.getValue(), "option")).getLeaseId();
    }
    
    private void stubPut() {
        when(kvClient.put(any(ByteSequence.class), any(ByteSequence.class), any(PutOption.class))).thenReturn(CompletableFuture.completedFuture(mock(PutResponse.class)));
    }
    
    @SuppressWarnings("unchecked")
    private StreamObserver<LeaseKeepAliveResponse> keepAliveObserver(final long leaseId) {
        ArgumentCaptor<StreamObserver<LeaseKeepAliveResponse>> captor = ArgumentCaptor.forClass(StreamObserver.class);
        verify(leaseClient).keepAlive(eq(leaseId), captor.capture());
        return captor.getValue();
    }
    
    private ByteSequence toByteSequence(final String value) {
        return ByteSequence.from(value, StandardCharsets.UTF_8);
    }
    
    private static final class RecordingListener implements ConnectionStateChangedEventListener {
        
        private final List<State> states = new CopyOnWriteArrayList<>();
        
        private final List<CoordinatorRegistryCenter> registryCenters = new CopyOnWriteArrayList<>();
        
        @Override
        public void onStateChanged(final CoordinatorRegistryCenter registryCenter, final State newState) {
            registryCenters.add(registryCenter);
            states.add(newState);
        }
        
        List<State> getStates() {
            return states;
        }
        
        List<CoordinatorRegistryCenter> getRegistryCenters() {
            return registryCenters;
        }
    }
}
