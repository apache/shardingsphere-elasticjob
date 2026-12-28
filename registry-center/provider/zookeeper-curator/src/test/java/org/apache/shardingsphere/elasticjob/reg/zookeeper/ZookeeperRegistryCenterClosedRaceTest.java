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

import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.api.BackgroundPathable;
import org.apache.curator.framework.api.BackgroundVersionable;
import org.apache.curator.framework.api.DeleteBuilder;
import org.apache.curator.framework.api.ExistsBuilder;
import org.apache.curator.framework.api.GetChildrenBuilder;
import org.apache.curator.framework.api.GetDataBuilder;
import org.apache.curator.framework.api.WatchPathable;
import org.apache.curator.framework.imps.CuratorFrameworkState;
import org.apache.curator.framework.recipes.cache.CuratorCache;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.zookeeper.KeeperException;
import org.apache.zookeeper.data.Stat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.stubbing.OngoingStubbing;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ZookeeperRegistryCenterClosedRaceTest {
    
    @Mock
    private CuratorFramework client;
    
    @Mock
    private GetDataBuilder getDataBuilder;
    
    @Mock
    private WatchPathable<byte[]> getDataStatBuilder;
    
    @Mock
    private GetChildrenBuilder getChildrenBuilder;
    
    @Mock
    private ExistsBuilder existsBuilder;
    
    @Mock
    private DeleteBuilder deleteBuilder;
    
    @Mock
    private BackgroundVersionable deleteChildrenBuilder;
    
    @Mock
    private BackgroundPathable<Void> deleteVersionBuilder;
    
    @Mock
    private CuratorCache cache;
    
    @Test
    void assertCloseClosesCacheBeforeClient() {
        ZookeeperRegistryCenter regCenter = newRegCenter();
        Map<String, CuratorCache> caches = new ConcurrentHashMap<>();
        caches.put("/test/", cache);
        ReflectionUtils.setFieldValue(regCenter, "caches", caches);
        AtomicLong cacheClosedAt = new AtomicLong();
        AtomicLong clientClosedAt = new AtomicLong();
        doAnswer(invocation -> {
            cacheClosedAt.set(System.nanoTime());
            return null;
        }).when(cache).close();
        doAnswer(invocation -> {
            clientClosedAt.set(System.nanoTime());
            return null;
        }).when(client).close();
        regCenter.close();
        InOrder inOrder = inOrder(cache, client);
        inOrder.verify(cache).close();
        inOrder.verify(client).close();
        // Curator removes the watches of a closed cache asynchronously, so the client is only closed after a short pause.
        assertThat(clientClosedAt.get() - cacheClosedAt.get() >= TimeUnit.MILLISECONDS.toNanos(450L), is(true));
    }
    
    @Test
    void assertGetDirectlyReturnsNullWhenClosedAfterCheck() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED, CuratorFrameworkState.STOPPED);
        when(client.getData()).thenReturn(getDataBuilder);
        when(getDataBuilder.forPath("/test")).thenThrow(new IllegalStateException("Client is not started or has been closed"));
        assertNull(newRegCenter().getDirectly("/test"));
    }
    
    @Test
    void assertGetChildrenKeysReturnsEmptyWhenClosedAfterCheck() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED, CuratorFrameworkState.STOPPED);
        when(client.getChildren()).thenReturn(getChildrenBuilder);
        when(getChildrenBuilder.forPath("/test")).thenThrow(new IllegalStateException("Client is not started or has been closed"));
        assertThat(newRegCenter().getChildrenKeys("/test").isEmpty(), is(true));
    }
    
    @Test
    void assertIsExistedReturnsFalseWhenClosedAfterCheck() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED, CuratorFrameworkState.STOPPED);
        when(client.checkExists()).thenReturn(existsBuilder);
        when(existsBuilder.forPath("/test")).thenThrow(new IllegalStateException("Client is not started or has been closed"));
        assertFalse(newRegCenter().isExisted("/test"));
    }
    
    @Test
    void assertGetNumChildrenReturnsZeroWhenClosedAfterCheck() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED, CuratorFrameworkState.STOPPED);
        when(client.checkExists()).thenReturn(existsBuilder);
        when(existsBuilder.forPath("/test")).thenThrow(new IllegalStateException("Client is not started or has been closed"));
        assertThat(newRegCenter().getNumChildren("/test"), is(0));
    }
    
    @Test
    void assertRemoveReturnsWhenClosedAfterCheck() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED, CuratorFrameworkState.STOPPED);
        mockDelete().thenThrow(new IllegalStateException("Client is not started or has been closed"));
        ZookeeperRegistryCenter regCenter = newRegCenter();
        assertDoesNotThrow(() -> regCenter.remove("/test"));
    }
    
    @Test
    void assertGetDirectlyStillThrowsWhenNotClosed() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        when(client.getData()).thenReturn(getDataBuilder);
        when(getDataBuilder.forPath("/test")).thenThrow(new RuntimeException("boom"));
        ZookeeperRegistryCenter regCenter = newRegCenter();
        assertThrows(RegException.class, () -> regCenter.getDirectly("/test"));
    }
    
    @Test
    void assertGetNumChildrenStillThrowsWhenNotClosed() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        when(client.checkExists()).thenReturn(existsBuilder);
        when(existsBuilder.forPath("/test")).thenThrow(new RuntimeException("boom"));
        ZookeeperRegistryCenter regCenter = newRegCenter();
        assertThrows(RegException.class, () -> regCenter.getNumChildren("/test"));
    }
    
    @Test
    void assertRemoveStillThrowsWhenNotClosed() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        mockDelete().thenThrow(new RuntimeException("boom"));
        ZookeeperRegistryCenter regCenter = newRegCenter();
        assertThrows(RegException.class, () -> regCenter.remove("/test"));
    }
    
    @Test
    void assertCompareAndSetReturnsFalseWhenClosed() {
        when(client.getState()).thenReturn(CuratorFrameworkState.STOPPED);
        assertFalse(newRegCenter().compareAndSet("/test", null, "1", false));
        verify(client, never()).getData();
        verify(client, never()).create();
        verify(client, never()).setData();
    }
    
    @Test
    void assertRemoveIfEqualsReturnsFalseWithoutAccessingClientWhenClosed() {
        when(client.getState()).thenReturn(CuratorFrameworkState.STOPPED);
        assertFalse(newRegCenter().removeIfEquals("/test", "instance-a"));
        verify(client, never()).getData();
        verify(client, never()).delete();
    }
    
    @Test
    void assertCompareAndSetReturnsFalseWhenClosedAfterCheck() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED, CuratorFrameworkState.STOPPED);
        mockReadData().thenThrow(new IllegalStateException("Client is not started or has been closed"));
        assertFalse(newRegCenter().compareAndSet("/test", null, "1", false));
    }
    
    @Test
    void assertCompareAndSetStillThrowsWhenNotClosed() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        mockReadData().thenThrow(new RuntimeException("boom"));
        ZookeeperRegistryCenter regCenter = newRegCenter();
        assertThrows(RegException.class, () -> regCenter.compareAndSet("/test", null, "1", false));
    }
    
    @Test
    void assertCompareAndSetIgnoresConnectionLoss() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        mockReadData().thenThrow(new KeeperException.ConnectionLossException());
        assertFalse(newRegCenter().compareAndSet("/test", null, "1", false));
    }
    
    @Test
    void assertRemoveIfEqualsDeletesNodeWithVersionWhichWasRead() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        mockGetData(7, "instance-a".getBytes(StandardCharsets.UTF_8));
        mockDeleteWithVersion(7);
        assertTrue(newRegCenter().removeIfEquals("/test", "instance-a"));
        verify(deleteVersionBuilder).forPath("/test");
    }
    
    @Test
    void assertRemoveIfEqualsKeepsNodeWithOtherValue() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        mockGetData(7, "instance-b".getBytes(StandardCharsets.UTF_8));
        assertFalse(newRegCenter().removeIfEquals("/test", "instance-a"));
        verify(client, never()).delete();
    }
    
    @Test
    void assertRemoveIfEqualsKeepsNodeWithoutData() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        mockGetData(7, null);
        assertFalse(newRegCenter().removeIfEquals("/test", "instance-a"));
        verify(client, never()).delete();
    }
    
    @Test
    void assertRemoveIfEqualsKeepsNodeWrittenAfterRead() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        mockGetData(7, "instance-a".getBytes(StandardCharsets.UTF_8));
        mockDeleteWithVersion(7);
        when(deleteVersionBuilder.forPath("/test")).thenThrow(new KeeperException.BadVersionException("/test"));
        assertFalse(newRegCenter().removeIfEquals("/test", "instance-a"));
        verify(deleteBuilder).withVersion(7);
    }
    
    @Test
    void assertRemoveIfEqualsReturnsFalseWhenNodeIsRemovedAfterRead() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        mockGetData(7, "instance-a".getBytes(StandardCharsets.UTF_8));
        mockDeleteWithVersion(7);
        when(deleteVersionBuilder.forPath("/test")).thenThrow(new KeeperException.NoNodeException("/test"));
        assertFalse(newRegCenter().removeIfEquals("/test", "instance-a"));
    }
    
    @Test
    void assertRemoveIfEqualsReturnsFalseWhenClosedAfterCheck() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED, CuratorFrameworkState.STOPPED);
        when(client.getData()).thenReturn(getDataBuilder);
        when(getDataBuilder.storingStatIn(any(Stat.class))).thenReturn(getDataStatBuilder);
        when(getDataStatBuilder.forPath("/test")).thenThrow(new IllegalStateException("Client is not started or has been closed"));
        assertFalse(newRegCenter().removeIfEquals("/test", "instance-a"));
        verify(client, never()).delete();
    }
    
    @Test
    void assertRemoveIfEqualsReturnsFalseWhenConnectionIsLost() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        when(client.getData()).thenReturn(getDataBuilder);
        when(getDataBuilder.storingStatIn(any(Stat.class))).thenReturn(getDataStatBuilder);
        when(getDataStatBuilder.forPath("/test")).thenThrow(new KeeperException.ConnectionLossException());
        assertFalse(newRegCenter().removeIfEquals("/test", "instance-a"));
        verify(client, never()).delete();
    }
    
    @Test
    void assertRemoveIfEqualsStillThrowsWhenNotClosed() throws Exception {
        when(client.getState()).thenReturn(CuratorFrameworkState.STARTED);
        when(client.getData()).thenReturn(getDataBuilder);
        when(getDataBuilder.storingStatIn(any(Stat.class))).thenReturn(getDataStatBuilder);
        when(getDataStatBuilder.forPath("/test")).thenThrow(new RuntimeException("boom"));
        ZookeeperRegistryCenter regCenter = newRegCenter();
        assertThrows(RegException.class, () -> regCenter.removeIfEquals("/test", "instance-a"));
        verify(client, never()).delete();
    }
    
    private OngoingStubbing<byte[]> mockReadData() throws Exception {
        when(client.getData()).thenReturn(getDataBuilder);
        when(getDataBuilder.storingStatIn(any(Stat.class))).thenReturn(getDataStatBuilder);
        return when(getDataStatBuilder.forPath("/test"));
    }
    
    private void mockGetData(final int version, final byte[] data) throws Exception {
        when(client.getData()).thenReturn(getDataBuilder);
        when(getDataBuilder.storingStatIn(any(Stat.class))).thenAnswer(invocation -> {
            invocation.<Stat>getArgument(0).setVersion(version);
            return getDataStatBuilder;
        });
        when(getDataStatBuilder.forPath("/test")).thenReturn(data);
    }
    
    private void mockDeleteWithVersion(final int version) {
        when(client.delete()).thenReturn(deleteBuilder);
        when(deleteBuilder.withVersion(version)).thenReturn(deleteVersionBuilder);
    }
    
    private OngoingStubbing<Void> mockDelete() throws Exception {
        when(client.delete()).thenReturn(deleteBuilder);
        when(deleteBuilder.deletingChildrenIfNeeded()).thenReturn(deleteChildrenBuilder);
        return when(deleteChildrenBuilder.forPath("/test"));
    }
    
    private ZookeeperRegistryCenter newRegCenter() {
        ZookeeperRegistryCenter result = new ZookeeperRegistryCenter(null);
        ReflectionUtils.setFieldValue(result, "client", client);
        return result;
    }
}
