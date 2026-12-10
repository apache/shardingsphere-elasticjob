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
import io.etcd.jetcd.kv.DeleteResponse;
import io.etcd.jetcd.options.DeleteOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.internal.configuration.plugins.Plugins;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EtcdRegistryCenterRemoveTest {
    
    private EtcdRegistryCenter registryCenter;
    
    @Mock
    private Client client;
    
    @Mock
    private KV kvClient;
    
    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        registryCenter = new EtcdRegistryCenter(new EtcdConfiguration("http://localhost:2379", "test"));
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("client"), registryCenter, client);
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("kvClient"), registryCenter, kvClient);
        DeleteResponse deleteResponse = mock(DeleteResponse.class);
        when(kvClient.delete(any(ByteSequence.class), any(DeleteOption.class))).thenReturn(CompletableFuture.completedFuture(deleteResponse));
        when(kvClient.delete(any(ByteSequence.class))).thenReturn(CompletableFuture.completedFuture(deleteResponse));
    }
    
    @Test
    void assertRemoveKeyAndItsDescendantsOnly() {
        registryCenter.remove("/job");
        InOrder inOrder = inOrder(kvClient);
        ArgumentCaptor<DeleteOption> optionCaptor = ArgumentCaptor.forClass(DeleteOption.class);
        inOrder.verify(kvClient).delete(eq(toByteSequence("/job/")), optionCaptor.capture());
        inOrder.verify(kvClient).delete(toByteSequence("/job"));
        assertThat(optionCaptor.getValue().getEndKey().get(), is(toByteSequence("/job0")));
        verifyNoMoreInteractions(kvClient);
    }
    
    @Test
    void assertRemoveKeyEndingWithSlash() {
        registryCenter.remove("/job/");
        verify(kvClient).delete(eq(toByteSequence("/job/")), any(DeleteOption.class));
        verify(kvClient).delete(toByteSequence("/job/"));
        verifyNoMoreInteractions(kvClient);
    }
    
    private ByteSequence toByteSequence(final String value) {
        return ByteSequence.from(value, StandardCharsets.UTF_8);
    }
}
