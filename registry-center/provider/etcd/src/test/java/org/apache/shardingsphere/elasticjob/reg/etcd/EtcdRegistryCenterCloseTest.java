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
import io.etcd.jetcd.Lease;
import io.etcd.jetcd.Response;
import io.etcd.jetcd.Watch;
import io.etcd.jetcd.Watch.Watcher;
import io.etcd.jetcd.kv.GetResponse;
import io.etcd.jetcd.lease.LeaseGrantResponse;
import io.etcd.jetcd.lease.LeaseRevokeResponse;
import io.etcd.jetcd.lease.LeaseTimeToLiveResponse;
import io.etcd.jetcd.options.GetOption;
import io.etcd.jetcd.options.LeaseOption;
import io.etcd.jetcd.options.WatchOption;
import io.etcd.jetcd.support.CloseableClient;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.internal.configuration.plugins.Plugins;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EtcdRegistryCenterCloseTest {
    
    private static final String CACHE_PATH = "/job";
    
    @Mock
    private Client client;
    
    @Mock
    private KV kvClient;
    
    @Mock
    private Lease leaseClient;
    
    @Mock
    private Watch watchClient;
    
    @Mock
    private Watcher watcher;
    
    private EtcdRegistryCenter registryCenter;
    
    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        registryCenter = new EtcdRegistryCenter(new EtcdConfiguration("http://localhost:2379", "test"));
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("client"), registryCenter, client);
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("kvClient"), registryCenter, kvClient);
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("leaseClient"), registryCenter, leaseClient);
    }
    
    @Test
    void assertIsLeaseNotFound() {
        StatusRuntimeException notFound = new StatusRuntimeException(Status.NOT_FOUND.withDescription("etcdserver: requested lease not found"));
        assertTrue(EtcdRegistryCenter.isLeaseNotFound(new ExecutionException(notFound)));
        assertTrue(EtcdRegistryCenter.isLeaseNotFound(notFound));
        assertFalse(EtcdRegistryCenter.isLeaseNotFound(new ExecutionException(new StatusRuntimeException(Status.UNAVAILABLE))));
        assertFalse(EtcdRegistryCenter.isLeaseNotFound(new IllegalStateException("other failure")));
    }
    
    @Test
    void assertCloseToleratesExpiredLease() throws ReflectiveOperationException {
        // All the stubs are made before the session starts, as the session checks its lease on a background thread, whose calls to the mocks must not
        // interleave with the stubbing of the test thread.
        CompletableFuture<LeaseRevokeResponse> revokeFuture = new CompletableFuture<>();
        revokeFuture.completeExceptionally(new StatusRuntimeException(Status.NOT_FOUND.withDescription("etcdserver: requested lease not found")));
        when(leaseClient.revoke(12345L)).thenReturn(revokeFuture);
        startSession();
        assertDoesNotThrow(registryCenter::close);
        verify(leaseClient).revoke(12345L);
        verify(client).close();
    }
    
    @Test
    void assertCloseRevokesSessionLeaseAfterClosingWatchersAndBeforeClosingClient() throws ReflectiveOperationException {
        // All the stubs are made before the session starts, see assertCloseToleratesExpiredLease().
        GetResponse snapshot = mock(GetResponse.class);
        when(snapshot.getKvs()).thenReturn(Collections.emptyList());
        Response.Header header = mock(Response.Header.class);
        when(header.getRevision()).thenReturn(10L);
        when(snapshot.getHeader()).thenReturn(header);
        when(kvClient.get(any(ByteSequence.class), any(GetOption.class))).thenReturn(CompletableFuture.completedFuture(snapshot));
        when(client.getWatchClient()).thenReturn(watchClient);
        when(watchClient.watch(any(ByteSequence.class), any(WatchOption.class), any(Watch.Listener.class))).thenReturn(watcher);
        when(leaseClient.revoke(12345L)).thenReturn(CompletableFuture.completedFuture(mock(LeaseRevokeResponse.class)));
        startSession();
        registryCenter.addCacheData(CACHE_PATH);
        registryCenter.close();
        InOrder inOrder = inOrder(watcher, leaseClient, client);
        inOrder.verify(watcher).close();
        inOrder.verify(leaseClient).revoke(12345L);
        inOrder.verify(client).close();
    }
    
    private void startSession() throws ReflectiveOperationException {
        LeaseGrantResponse grantResponse = mock(LeaseGrantResponse.class);
        when(grantResponse.getID()).thenReturn(12345L);
        when(leaseClient.grant(30L, 5000L, TimeUnit.MILLISECONDS)).thenReturn(CompletableFuture.completedFuture(grantResponse));
        when(leaseClient.keepAlive(eq(12345L), any())).thenReturn(mock(CloseableClient.class));
        // The session checks its lease once a second on a background thread. A healthy answer keeps the check from revoking the lease, and the stub is lenient,
        // as the check may not run before the test closes the registry center.
        LeaseTimeToLiveResponse timeToLiveResponse = mock(LeaseTimeToLiveResponse.class);
        lenient().when(timeToLiveResponse.getTTL()).thenReturn(30L);
        lenient().when(leaseClient.timeToLive(eq(12345L), any(LeaseOption.class))).thenReturn(CompletableFuture.completedFuture(timeToLiveResponse));
        Method method = EtcdRegistryCenter.class.getDeclaredMethod("startSession");
        Plugins.getMemberAccessor().invoke(method, registryCenter);
    }
}
