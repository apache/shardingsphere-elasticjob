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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.internal.configuration.plugins.Plugins;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
    
    private void mockTransaction(final boolean succeeded) {
        TxnResponse response = mock(TxnResponse.class);
        when(response.isSucceeded()).thenReturn(succeeded);
        when(kvClient.txn()).thenReturn(txn);
        when(txn.If(any(Cmp.class))).thenReturn(txn);
        when(txn.Then(any(Op.class))).thenReturn(txn);
        when(txn.commit()).thenReturn(CompletableFuture.completedFuture(response));
    }
}
