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

package org.apache.shardingsphere.elasticjob.reg.zookeeper;

import com.google.common.util.concurrent.Uninterruptibles;
import org.apache.curator.CuratorZookeeperClient;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.listen.Listenable;
import org.apache.curator.framework.recipes.cache.CuratorCache;
import org.apache.curator.framework.recipes.cache.CuratorCacheListener;
import org.apache.curator.framework.state.ConnectionState;
import org.apache.curator.framework.state.ConnectionStateListener;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ZookeeperRegistryCenterListenerTest {
    
    @Mock
    private Map<String, CuratorCache> caches;
    
    @Mock
    private CuratorFramework client;
    
    @Mock
    private CuratorCache cache;
    
    @Mock
    private CuratorZookeeperClient zookeeperClient;
    
    @Mock
    private Listenable<ConnectionStateListener> connStateListenable;
    
    @Mock
    private Listenable<CuratorCacheListener> dataListenable;
    
    private ZookeeperRegistryCenter regCenter;
    
    private final String jobPath = "/test_job";
    
    @BeforeEach
    void setUp() {
        regCenter = new ZookeeperRegistryCenter(null);
        ReflectionUtils.setFieldValue(regCenter, "caches", caches);
        ReflectionUtils.setFieldValue(regCenter, "client", client);
    }
    
    @Test
    void testAddConnectionStateChangedEventListener() {
        when(client.getConnectionStateListenable()).thenReturn(connStateListenable);
        regCenter.addConnectionStateChangedEventListener(jobPath, null);
        verify(client.getConnectionStateListenable()).addListener(any());
        assertEquals(1, getConnStateListeners().get(jobPath).size());
    }
    
    @Test
    void assertSessionIsReportedLostWhileConnectionStaysInterrupted() {
        List<State> states = new CopyOnWriteArrayList<>();
        ConnectionStateListener curatorListener = addRecordingListener(states);
        givenNegotiatedSessionTimeout(2000);
        long start = System.nanoTime();
        curatorListener.stateChanged(client, ConnectionState.SUSPENDED);
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> states.contains(State.LOST));
        // A quarter of the session timeout after the interruption.
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= 450L);
        assertThat(states, is(Arrays.asList(State.UNAVAILABLE, State.LOST)));
    }
    
    @Test
    void assertSessionIsNotReportedLostWhenConnectionIsRestoredBeforehand() {
        List<State> states = new CopyOnWriteArrayList<>();
        ConnectionStateListener curatorListener = addRecordingListener(states);
        givenNegotiatedSessionTimeout(2000);
        curatorListener.stateChanged(client, ConnectionState.SUSPENDED);
        curatorListener.stateChanged(client, ConnectionState.RECONNECTED);
        Uninterruptibles.sleepUninterruptibly(1L, TimeUnit.SECONDS);
        assertThat(states, is(Arrays.asList(State.UNAVAILABLE, State.RECONNECTED)));
    }
    
    @Test
    void assertSessionIsNotReportedLostOnceListenerIsRemoved() {
        List<State> states = new CopyOnWriteArrayList<>();
        ConnectionStateListener curatorListener = addRecordingListener(states);
        givenNegotiatedSessionTimeout(2000);
        curatorListener.stateChanged(client, ConnectionState.SUSPENDED);
        regCenter.removeConnStateListener(jobPath);
        Uninterruptibles.sleepUninterruptibly(1L, TimeUnit.SECONDS);
        assertThat(states, is(Collections.singletonList(State.UNAVAILABLE)));
    }
    
    @Test
    void assertLostSessionIsReportedAtOnce() {
        List<State> states = new CopyOnWriteArrayList<>();
        ConnectionStateListener curatorListener = addRecordingListener(states);
        curatorListener.stateChanged(client, ConnectionState.LOST);
        assertThat(states, is(Collections.singletonList(State.LOST)));
    }
    
    @Test
    void assertConnectedStateIsReported() {
        List<State> states = new CopyOnWriteArrayList<>();
        addRecordingListener(states).stateChanged(client, ConnectionState.CONNECTED);
        assertThat(states, is(Collections.singletonList(State.CONNECTED)));
    }
    
    @Test
    void assertReadOnlyStateIsRejected() {
        List<State> states = new CopyOnWriteArrayList<>();
        ConnectionStateListener curatorListener = addRecordingListener(states);
        assertThrows(IllegalStateException.class, () -> curatorListener.stateChanged(client, ConnectionState.READ_ONLY));
        assertThat(states, is(Collections.emptyList()));
    }
    
    private ConnectionStateListener addRecordingListener(final List<State> states) {
        when(client.getConnectionStateListenable()).thenReturn(connStateListenable);
        regCenter.addConnectionStateChangedEventListener(jobPath, (registryCenter, newState) -> states.add(newState));
        ArgumentCaptor<ConnectionStateListener> result = ArgumentCaptor.forClass(ConnectionStateListener.class);
        verify(connStateListenable).addListener(result.capture());
        return result.getValue();
    }
    
    private void givenNegotiatedSessionTimeout(final int sessionTimeoutMilliseconds) {
        when(client.getZookeeperClient()).thenReturn(zookeeperClient);
        when(zookeeperClient.getLastNegotiatedSessionTimeoutMs()).thenReturn(sessionTimeoutMilliseconds);
    }
    
    @Test
    void testWatch() {
        when(caches.get(jobPath + "/")).thenReturn(cache);
        when(cache.listenable()).thenReturn(dataListenable);
        regCenter.watch(jobPath, null, null);
        verify(cache.listenable()).addListener(any());
        assertEquals(1, getDataListeners().get(jobPath).size());
    }
    
    @Test
    void testRemoveDataListenersNonCache() {
        when(cache.listenable()).thenReturn(dataListenable);
        regCenter.removeDataListeners(jobPath);
        verify(cache.listenable(), never()).removeListener(any());
        assertNull(getDataListeners().get(jobPath));
    }
    
    @Test
    void testRemoveDataListenersHasCache() {
        when(caches.get(jobPath + "/")).thenReturn(cache);
        when(cache.listenable()).thenReturn(dataListenable);
        List<CuratorCacheListener> list = new ArrayList<>();
        list.add(null);
        list.add(null);
        getDataListeners().put(jobPath, list);
        regCenter.removeDataListeners(jobPath);
        assertNull(getDataListeners().get(jobPath));
        verify(cache.listenable(), times(2)).removeListener(null);
    }
    
    @Test
    void testRemoveDataListenersHasCacheEmptyListeners() {
        when(caches.get(jobPath + "/")).thenReturn(cache);
        when(cache.listenable()).thenReturn(dataListenable);
        regCenter.removeDataListeners(jobPath);
        assertNull(getDataListeners().get(jobPath));
        verify(cache.listenable(), never()).removeListener(null);
    }
    
    @Test
    void testRemoveConnStateListener() {
        when(client.getConnectionStateListenable()).thenReturn(connStateListenable);
        List<ConnectionStateListener> list = new ArrayList<>();
        list.add(null);
        list.add(null);
        getConnStateListeners().put(jobPath, list);
        assertEquals(2, getConnStateListeners().get(jobPath).size());
        regCenter.removeConnStateListener(jobPath);
        assertNull(getConnStateListeners().get(jobPath));
        verify(client.getConnectionStateListenable(), times(2)).removeListener(null);
    }
    
    @Test
    void testRemoveConnStateListenerEmptyListeners() {
        when(client.getConnectionStateListenable()).thenReturn(connStateListenable);
        regCenter.removeConnStateListener(jobPath);
        assertNull(getConnStateListeners().get(jobPath));
        verify(client.getConnectionStateListenable(), never()).removeListener(null);
    }
    
    @SuppressWarnings("unchecked")
    private Map<String, List<ConnectionStateListener>> getConnStateListeners() {
        return (Map<String, List<ConnectionStateListener>>) ReflectionUtils.getFieldValue(regCenter, "connStateListeners");
    }
    
    @SuppressWarnings("unchecked")
    private Map<String, List<CuratorCacheListener>> getDataListeners() {
        return (Map<String, List<CuratorCacheListener>>) ReflectionUtils.getFieldValue(regCenter, "dataListeners");
    }
}
