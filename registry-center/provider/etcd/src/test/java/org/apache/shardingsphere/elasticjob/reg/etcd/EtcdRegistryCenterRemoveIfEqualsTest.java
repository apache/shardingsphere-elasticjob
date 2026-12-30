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

import io.etcd.jetcd.Client;
import io.etcd.jetcd.KV;
import io.etcd.jetcd.Txn;
import io.etcd.jetcd.kv.TxnResponse;
import io.etcd.jetcd.op.Cmp;
import io.etcd.jetcd.op.Op;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.internal.configuration.plugins.Plugins;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EtcdRegistryCenterRemoveIfEqualsTest {
    
    private EtcdRegistryCenter registryCenter;
    
    @Mock
    private Client client;
    
    @Mock
    private KV kvClient;
    
    @Mock
    private Txn txn;
    
    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        registryCenter = new EtcdRegistryCenter(new EtcdConfiguration("http://localhost:2379", "test"));
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("client"), registryCenter, client);
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("kvClient"), registryCenter, kvClient);
    }
    
    @Test
    void assertRemoveIfEqualsDeletesInTransactionWhenValueMatches() {
        mockTransaction(true);
        assertTrue(registryCenter.removeIfEquals("/job/sharding/0/running", "instance-a"));
        verify(txn).If(any(Cmp.class));
        verify(txn).Then(any(Op.class));
    }
    
    @Test
    void assertRemoveIfEqualsKeepsDataWhenTransactionFails() {
        mockTransaction(false);
        assertFalse(registryCenter.removeIfEquals("/job/sharding/0/running", "instance-a"));
        verify(txn).If(any(Cmp.class));
        verify(txn).Then(any(Op.class));
    }
    
    @Test
    void assertRemoveIfEqualsKeepsDataWhenRegistryCenterIsUnavailable() {
        CompletableFuture<TxnResponse> failed = new CompletableFuture<>();
        failed.completeExceptionally(new StatusRuntimeException(Status.UNAVAILABLE));
        mockTransaction(failed);
        assertFalse(registryCenter.removeIfEquals("/job/sharding/0/running", "instance-a"));
        verify(txn).Then(any(Op.class));
    }
    
    @Test
    void assertRemoveIfEqualsThrowsExceptionWhenTransactionCannotBeCreated() {
        when(kvClient.txn()).thenThrow(new IllegalStateException("The client is closed."));
        assertThrows(RegException.class, () -> registryCenter.removeIfEquals("/job/sharding/0/running", "instance-a"));
    }
    
    @Test
    void assertRemoveIfEqualsKeepsInterruptedStatusWhenInterrupted() {
        CompletableFuture<TxnResponse> interrupted = new CompletableFuture<TxnResponse>() {
            
            @Override
            public TxnResponse get() throws InterruptedException {
                throw new InterruptedException();
            }
        };
        mockTransaction(interrupted);
        try {
            assertFalse(registryCenter.removeIfEquals("/job/sharding/0/running", "instance-a"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
    
    private void mockTransaction(final boolean succeeded) {
        TxnResponse response = mock(TxnResponse.class);
        when(response.isSucceeded()).thenReturn(succeeded);
        mockTransaction(CompletableFuture.completedFuture(response));
    }
    
    private void mockTransaction(final CompletableFuture<TxnResponse> commit) {
        when(kvClient.txn()).thenReturn(txn);
        when(txn.If(any(Cmp.class))).thenReturn(txn);
        when(txn.Then(any(Op.class))).thenReturn(txn);
        when(txn.commit()).thenReturn(commit);
    }
}
