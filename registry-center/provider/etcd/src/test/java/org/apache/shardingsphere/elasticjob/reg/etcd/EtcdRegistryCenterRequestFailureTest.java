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
import io.etcd.jetcd.Client;
import io.etcd.jetcd.KV;
import io.etcd.jetcd.Txn;
import io.etcd.jetcd.common.exception.EtcdExceptionFactory;
import io.etcd.jetcd.kv.GetResponse;
import io.etcd.jetcd.kv.PutResponse;
import io.etcd.jetcd.op.Cmp;
import io.etcd.jetcd.op.Op;
import io.etcd.jetcd.options.DeleteOption;
import io.etcd.jetcd.options.GetOption;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.exception.RegExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.internal.configuration.plugins.Plugins;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.channels.ClosedChannelException;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EtcdRegistryCenterRequestFailureTest {
    
    @Mock
    private Client client;
    
    @Mock
    private KV kvClient;
    
    private EtcdRegistryCenter registryCenter;
    
    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        registryCenter = new EtcdRegistryCenter(new EtcdConfiguration("http://localhost:2379", "test"));
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("client"), registryCenter, client);
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("kvClient"), registryCenter, kvClient);
    }
    
    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {"PERMISSION_DENIED", "INVALID_ARGUMENT", "RESOURCE_EXHAUSTED", "UNAUTHENTICATED", "UNKNOWN"})
    void assertRejectedRequestThrows(final Status.Code code) {
        failRequestsWith(new StatusRuntimeException(code.toStatus()));
        assertThrows(RegException.class, () -> registryCenter.get("/key"));
        assertThrows(RegException.class, () -> registryCenter.getDirectly("/key"));
        assertThrows(RegException.class, () -> registryCenter.getChildrenKeys("/key"));
        assertThrows(RegException.class, () -> registryCenter.isExisted("/key"));
        assertThrows(RegException.class, () -> registryCenter.persist("/key", "value"));
        assertThrows(RegException.class, () -> registryCenter.update("/key", "value"));
        assertThrows(RegException.class, () -> registryCenter.remove("/key"));
        assertThrows(RegException.class, () -> registryCenter.removeIfEquals("/key", "value"));
        assertThrows(RegException.class, () -> registryCenter.compareAndSet("/key", "value", "other"));
        assertThrows(RegException.class, () -> registryCenter.addCacheData("/key"));
    }
    
    @Test
    void assertRejectedRequestOfTransactionIsNotIgnoredByTheHandlerOfTheCaller() {
        failRequestsWith(new StatusRuntimeException(Status.PERMISSION_DENIED));
        RegException actual = assertThrows(RegException.class,
                () -> registryCenter.executeInTransaction(Collections.singletonList(TransactionOperation.opAdd("/key", "value"))));
        assertThrows(RegException.class, () -> RegExceptionHandler.handleException(actual));
    }
    
    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {"UNAVAILABLE", "DEADLINE_EXCEEDED", "CANCELLED"})
    void assertRequestOfLostConnectionIsIgnored(final Status.Code code) {
        assertIgnored(new StatusRuntimeException(code.toStatus()));
    }
    
    @Test
    void assertRequestWhoseAuthenticationCannotReachEtcdIsIgnored() {
        assertIgnored(new StatusRuntimeException(Status.UNAUTHENTICATED.withCause(new StatusRuntimeException(Status.UNAVAILABLE))));
    }
    
    // gRPC fails a request like this if it notices that the connection is closed before it knows why.
    @ParameterizedTest
    @ValueSource(strings = {"channel closed", "Channel closed but for unknown reason"})
    void assertRequestOfClosedChannelIsIgnored(final String description) {
        assertIgnored(new StatusRuntimeException(Status.UNKNOWN.withDescription(description).withCause(new ClosedChannelException())));
    }
    
    @Test
    void assertUnknownFailureWithAnotherCauseThrows() {
        failRequestsWith(new StatusRuntimeException(Status.UNKNOWN.withDescription("channel closed").withCause(new IllegalStateException())));
        assertThrows(RegException.class, () -> registryCenter.getDirectly("/key"));
    }
    
    @Test
    void assertRequestWithLostLeaseIsIgnored() {
        assertIgnored(new StatusRuntimeException(Status.NOT_FOUND.withDescription("etcdserver: requested lease not found")));
    }
    
    @Test
    void assertRequestAfterCloseIsIgnored() {
        assertIgnored(new RejectedExecutionException());
    }
    
    @Test
    void assertWatchOfClosedClientIsIgnored() {
        assertTrue(EtcdRequestFailures.isIgnorable(EtcdExceptionFactory.newClosedWatchClientException()));
    }
    
    private void assertIgnored(final Exception cause) {
        failRequestsWith(cause);
        assertNull(registryCenter.getDirectly("/key"));
        assertTrue(registryCenter.getChildrenKeys("/key").isEmpty());
        assertFalse(registryCenter.isExisted("/key"));
        assertDoesNotThrow(() -> registryCenter.persist("/key", "value"));
        assertDoesNotThrow(() -> registryCenter.remove("/key"));
        assertFalse(registryCenter.compareAndSet("/key", "value", "other"));
    }
    
    private void failRequestsWith(final Exception cause) {
        CompletableFuture<GetResponse> get = failed(cause);
        CompletableFuture<PutResponse> put = failed(cause);
        when(kvClient.get(any(ByteSequence.class))).thenReturn(get);
        when(kvClient.get(any(ByteSequence.class), any(GetOption.class))).thenReturn(get);
        when(kvClient.put(any(ByteSequence.class), any(ByteSequence.class))).thenReturn(put);
        when(kvClient.delete(any(ByteSequence.class))).thenReturn(failed(cause));
        when(kvClient.delete(any(ByteSequence.class), any(DeleteOption.class))).thenReturn(failed(cause));
        Txn txn = mock(Txn.class);
        when(kvClient.txn()).thenReturn(txn);
        when(txn.If(any(Cmp.class))).thenReturn(txn);
        when(txn.Then(any(Op.class))).thenReturn(txn);
        when(txn.commit()).thenReturn(failed(cause));
    }
    
    private <T> CompletableFuture<T> failed(final Exception cause) {
        CompletableFuture<T> result = new CompletableFuture<>();
        result.completeExceptionally(cause instanceof StatusRuntimeException ? cause : new ExecutionException(cause));
        return result;
    }
}
