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

import io.etcd.jetcd.KV;
import io.etcd.jetcd.Txn;
import io.etcd.jetcd.kv.TxnResponse;
import io.etcd.jetcd.op.Cmp;
import io.etcd.jetcd.op.Op;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.internal.configuration.plugins.Plugins;

import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EtcdRegistryCenterCompareAndSetTest {
    
    private EtcdRegistryCenter registryCenter;
    
    private KV kvClient;
    
    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        registryCenter = new EtcdRegistryCenter(new EtcdConfiguration("http://localhost:2379", "test"));
        kvClient = mock(KV.class);
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("kvClient"), registryCenter, kvClient);
    }
    
    @Test
    void assertCompareAndSetWritesOnlyWhenTransactionSucceeds() {
        Txn txn = mock(Txn.class);
        TxnResponse response = mock(TxnResponse.class);
        when(kvClient.txn()).thenReturn(txn);
        when(txn.If(any(Cmp.class))).thenReturn(txn);
        when(txn.Then(any(Op.class))).thenReturn(txn);
        when(txn.commit()).thenReturn(CompletableFuture.completedFuture(response));
        when(response.isSucceeded()).thenReturn(true, false);
        assertTrue(registryCenter.compareAndSet("/job/counter", "1", "2"));
        assertFalse(registryCenter.compareAndSet("/job/counter", "1", "3"));
        verify(txn, times(2)).If(any(Cmp.class));
        verify(txn, times(2)).Then(any(Op.class));
    }
    
    @Test
    void assertCompareAndSetFailsWhenRegistryCenterIsUnavailable() {
        Txn txn = mock(Txn.class);
        CompletableFuture<TxnResponse> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("The etcd cluster is unavailable."));
        when(kvClient.txn()).thenReturn(txn);
        when(txn.If(any(Cmp.class))).thenReturn(txn);
        when(txn.Then(any(Op.class))).thenReturn(txn);
        when(txn.commit()).thenReturn(failed);
        assertFalse(registryCenter.compareAndSet("/job/counter", null, "1"));
    }
}
