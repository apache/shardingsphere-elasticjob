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
import io.etcd.jetcd.Response;
import io.etcd.jetcd.Txn;
import io.etcd.jetcd.api.Compare;
import io.etcd.jetcd.kv.GetResponse;
import io.etcd.jetcd.kv.TxnResponse;
import io.etcd.jetcd.op.Cmp;
import io.etcd.jetcd.op.Op;
import io.etcd.jetcd.options.GetOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.internal.configuration.plugins.Plugins;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EtcdRegistryCenterSequentialLocaleTest {
    
    private EtcdRegistryCenter registryCenter;
    
    @Mock
    private KV kvClient;
    
    @Mock
    private GetResponse getResponse;
    
    @Mock
    private Response.Header header;
    
    @Mock
    private Txn txn;
    
    @Mock
    private TxnResponse txnResponse;
    
    @Mock
    private EtcdSession session;
    
    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        registryCenter = new EtcdRegistryCenter(new EtcdConfiguration("http://localhost:2379", "test"));
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("kvClient"), registryCenter, kvClient);
        Plugins.getMemberAccessor().set(EtcdRegistryCenter.class.getDeclaredField("session"), registryCenter, session);
        when(kvClient.get(any(ByteSequence.class), any(GetOption.class))).thenReturn(CompletableFuture.completedFuture(getResponse));
        when(getResponse.getHeader()).thenReturn(header);
        when(header.getRevision()).thenReturn(41L);
        when(kvClient.txn()).thenReturn(txn);
        when(txn.If(any(Cmp.class))).thenReturn(txn);
        when(txn.Then(any(Op.class))).thenReturn(txn);
        when(txn.commit()).thenReturn(CompletableFuture.completedFuture(txnResponse));
        when(txnResponse.isSucceeded()).thenReturn(true);
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"en-US", "ar-SA", "ar-EG", "fa-IR", "bn-BD", "mr-IN", "ne-NP", "my-MM"})
    @ResourceLock(Resources.LOCALE)
    void assertPersistSequentialUsesAsciiDigits(final String languageTag) throws ReflectiveOperationException {
        Locale previousLocale = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag(languageTag));
            String actual = registryCenter.persistSequential("/job/seq-", "value");
            assertThat(actual, is("/job/seq-0000000042"));
            ArgumentCaptor<Cmp> comparison = ArgumentCaptor.forClass(Cmp.class);
            verify(txn).If(comparison.capture());
            assertThat(toCompare(comparison.getValue()).getKey().toStringUtf8(), is("/job/seq-0000000042"));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previousLocale);
        }
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"en-US", "ar-SA", "ar-EG", "fa-IR", "bn-BD", "mr-IN", "ne-NP", "my-MM"})
    @ResourceLock(Resources.LOCALE)
    void assertPersistEphemeralSequentialUsesAsciiDigits(final String languageTag) throws ReflectiveOperationException {
        when(session.getLeaseId()).thenReturn(7L);
        Locale previousLocale = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag(languageTag));
            registryCenter.persistEphemeralSequential("/job/eseq-");
            ArgumentCaptor<Cmp> comparison = ArgumentCaptor.forClass(Cmp.class);
            verify(txn).If(comparison.capture());
            assertThat(toCompare(comparison.getValue()).getKey().toStringUtf8(), is("/job/eseq-0000000042"));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previousLocale);
        }
    }
    
    private Compare toCompare(final Cmp comparison) throws ReflectiveOperationException {
        Method method = Cmp.class.getDeclaredMethod("toCompare", ByteSequence.class);
        method.setAccessible(true);
        return (Compare) method.invoke(comparison, ByteSequence.EMPTY);
    }
}
