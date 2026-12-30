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
import io.etcd.jetcd.KeyValue;
import io.etcd.jetcd.Response;
import io.etcd.jetcd.Watch;
import io.etcd.jetcd.Watch.Watcher;
import io.etcd.jetcd.kv.GetResponse;
import io.etcd.jetcd.options.GetOption;
import io.etcd.jetcd.options.WatchOption;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

@ExtendWith(MockitoExtension.class)
class EtcdDataWatchTest {
    
    private final ScheduledExecutorService recoveryExecutor = Executors.newSingleThreadScheduledExecutor();
    
    @Mock
    private KV kvClient;
    
    @Mock
    private Watch watchClient;
    
    @Mock
    private Watcher watcher;
    
    @AfterEach
    void tearDown() {
        recoveryExecutor.shutdownNow();
    }
    
    @Test
    void assertDifferencesAreReportedWhenEndedWatchIsCreatedAgain() {
        GetResponse first = mockResponse(10L, mockKeyValue("/job/kept", "a", 1L), mockKeyValue("/job/changed", "b", 2L), mockKeyValue("/job/removed", "c", 3L));
        GetResponse second = mockResponse(20L, mockKeyValue("/job/kept", "a", 1L), mockKeyValue("/job/changed", "d", 12L), mockKeyValue("/job/added", "e", 11L));
        CompletableFuture<GetResponse> failed = new CompletableFuture<>();
        failed.completeExceptionally(new ExecutionException(new IllegalStateException("unavailable")));
        when(kvClient.get(any(ByteSequence.class), any(GetOption.class)))
                .thenReturn(CompletableFuture.completedFuture(first), failed, CompletableFuture.completedFuture(second));
        when(watchClient.watch(any(ByteSequence.class), any(WatchOption.class), any(Watch.Listener.class))).thenReturn(watcher);
        List<String> events = new CopyOnWriteArrayList<>();
        EtcdDataWatch dataWatch = new EtcdDataWatch("/job", kvClient, watchClient, 60000L, recoveryExecutor,
                event -> events.add(event.getType() + " " + event.getKey() + "=" + event.getValue()), null);
        dataWatch.start();
        ArgumentCaptor<Watch.Listener> listenerCaptor = ArgumentCaptor.forClass(Watch.Listener.class);
        ArgumentCaptor<WatchOption> optionCaptor = ArgumentCaptor.forClass(WatchOption.class);
        verify(watchClient).watch(any(ByteSequence.class), optionCaptor.capture(), listenerCaptor.capture());
        assertThat(optionCaptor.getValue().getRevision(), is(11L));
        listenerCaptor.getValue().onCompleted();
        verify(watchClient, timeout(60000L).times(2)).watch(any(ByteSequence.class), optionCaptor.capture(), any(Watch.Listener.class));
        assertThat(optionCaptor.getValue().getRevision(), is(21L));
        assertThat(events, is(Arrays.asList("DELETED /job/removed=c", "ADDED /job/added=e", "UPDATED /job/changed=d")));
        dataWatch.close();
    }
    
    @Test
    void assertClosedWatchIsNotCreatedAgain() throws InterruptedException {
        GetResponse response = mockResponse(10L);
        when(kvClient.get(any(ByteSequence.class), any(GetOption.class))).thenReturn(CompletableFuture.completedFuture(response));
        when(watchClient.watch(any(ByteSequence.class), any(WatchOption.class), any(Watch.Listener.class))).thenReturn(watcher);
        EtcdDataWatch dataWatch = new EtcdDataWatch("/job", kvClient, watchClient, 60000L, recoveryExecutor, event -> {
        }, null);
        dataWatch.start();
        ArgumentCaptor<Watch.Listener> listenerCaptor = ArgumentCaptor.forClass(Watch.Listener.class);
        verify(watchClient).watch(any(ByteSequence.class), any(WatchOption.class), listenerCaptor.capture());
        dataWatch.close();
        // The client calls this when the watch is closed.
        listenerCaptor.getValue().onCompleted();
        recoveryExecutor.shutdown();
        verify(watcher, times(1)).close();
        verify(kvClient).get(any(ByteSequence.class), any(GetOption.class));
        verifyNoMoreInteractions(watchClient);
    }
    
    @Test
    void assertWatchStartsWhenKeysCannotBeReadInTime() {
        when(kvClient.get(any(ByteSequence.class), any(GetOption.class))).thenReturn(new CompletableFuture<>());
        when(watchClient.watch(any(ByteSequence.class), any(WatchOption.class), any(Watch.Listener.class))).thenReturn(watcher);
        EtcdDataWatch dataWatch = new EtcdDataWatch("/job", kvClient, watchClient, 100L, recoveryExecutor, event -> {
        }, null);
        assertTimeoutPreemptively(Duration.ofSeconds(60L), dataWatch::start);
        verify(watchClient).watch(any(ByteSequence.class), any(WatchOption.class), any(Watch.Listener.class));
        dataWatch.close();
    }
    
    @Test
    void assertNoDifferenceIsReportedAfterWatchIsClosed() throws InterruptedException {
        GetResponse first = mockResponse(10L);
        GetResponse second = mockResponse(20L, mockKeyValue("/job/first", "a", 11L), mockKeyValue("/job/second", "b", 12L));
        when(kvClient.get(any(ByteSequence.class), any(GetOption.class))).thenReturn(CompletableFuture.completedFuture(first), CompletableFuture.completedFuture(second));
        when(watchClient.watch(any(ByteSequence.class), any(WatchOption.class), any(Watch.Listener.class))).thenReturn(watcher);
        List<String> events = new CopyOnWriteArrayList<>();
        AtomicReference<EtcdDataWatch> dataWatch = new AtomicReference<>();
        dataWatch.set(new EtcdDataWatch("/job", kvClient, watchClient, 60000L, recoveryExecutor, event -> {
            events.add(event.getKey());
            dataWatch.get().close();
        }, null));
        dataWatch.get().start();
        ArgumentCaptor<Watch.Listener> listenerCaptor = ArgumentCaptor.forClass(Watch.Listener.class);
        verify(watchClient).watch(any(ByteSequence.class), any(WatchOption.class), listenerCaptor.capture());
        listenerCaptor.getValue().onCompleted();
        // The recovery which is scheduled already still runs.
        recoveryExecutor.shutdown();
        assertTrue(recoveryExecutor.awaitTermination(60L, TimeUnit.SECONDS));
        assertThat(events, is(Collections.singletonList("/job/first")));
    }
    
    private GetResponse mockResponse(final long revision, final KeyValue... keyValues) {
        GetResponse result = mock(GetResponse.class);
        Response.Header header = mock(Response.Header.class);
        when(header.getRevision()).thenReturn(revision);
        when(result.getHeader()).thenReturn(header);
        when(result.getKvs()).thenReturn(Arrays.asList(keyValues));
        return result;
    }
    
    private KeyValue mockKeyValue(final String key, final String value, final long modRevision) {
        KeyValue result = mock(KeyValue.class, withSettings().lenient());
        when(result.getKey()).thenReturn(ByteSequence.from(key, StandardCharsets.UTF_8));
        when(result.getValue()).thenReturn(ByteSequence.from(value, StandardCharsets.UTF_8));
        when(result.getModRevision()).thenReturn(modRevision);
        return result;
    }
}
