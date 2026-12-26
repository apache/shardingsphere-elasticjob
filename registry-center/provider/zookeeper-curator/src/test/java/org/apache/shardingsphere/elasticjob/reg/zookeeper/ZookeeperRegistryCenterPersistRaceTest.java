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
import org.apache.curator.framework.CuratorFrameworkFactory;
import org.apache.curator.framework.api.ACLBackgroundPathAndBytesable;
import org.apache.curator.retry.RetryOneTime;
import org.apache.curator.utils.CloseableUtils;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.zookeeper.CreateMode;
import org.apache.zookeeper.KeeperException;
import org.apache.zookeeper.data.Stat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.AdditionalAnswers;
import org.mockito.stubbing.Answer;

import java.nio.charset.StandardCharsets;
import java.util.LinkedList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * An instance which has just started writes its nodes while the nodes of the instance it replaces may still exist, until the session of that instance expires.
 *
 * <p>Each test makes another session, or another writer, change the node at the moment between two calls of the registry center to the client.</p>
 */
@Timeout(value = 30L, unit = TimeUnit.SECONDS)
class ZookeeperRegistryCenterPersistRaceTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static final String KEY = "/test_job/instances/127.0.0.1@-@1";
    
    private final List<CuratorFramework> sessions = new LinkedList<>();
    
    private String namespace;
    
    private ZookeeperRegistryCenter regCenter;
    
    private CuratorFramework regCenterClient;
    
    private CuratorFramework observer;
    
    @BeforeAll
    static void startServer() {
        EMBED_TESTING_SERVER.start();
    }
    
    @BeforeEach
    void setUp() {
        namespace = ZookeeperRegistryCenterPersistRaceTest.class.getSimpleName() + "-" + UUID.randomUUID();
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), namespace);
        zookeeperConfiguration.setConnectionTimeoutMilliseconds(30000);
        regCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
        regCenter.init();
        regCenterClient = regCenter.getClient();
        observer = newSession();
    }
    
    @AfterEach
    void tearDown() {
        sessions.forEach(CloseableUtils::closeQuietly);
        CloseableUtils.closeQuietly(regCenterClient);
    }
    
    @Test
    void assertPersistEphemeralCreatesNodeOfCurrentSession() throws Exception {
        regCenter.persistEphemeral(KEY, "new");
        assertEphemeralNodeOfRegistryCenter("new");
    }
    
    @Test
    void assertPersistEphemeralReplacesNodeOfOtherSession() throws Exception {
        CuratorFramework otherSession = newSession();
        createEphemeral(otherSession, "old");
        regCenter.persistEphemeral(KEY, "new");
        assertEphemeralNodeOfRegistryCenter("new");
        otherSession.close();
        assertEphemeralNodeOfRegistryCenter("new");
    }
    
    @Test
    void assertPersistEphemeralReplacesNodeOfCurrentSession() throws Exception {
        createEphemeral(regCenterClient, "old");
        long oldCreatedZxid = observer.checkExists().forPath(KEY).getCzxid();
        regCenter.persistEphemeral(KEY, "new");
        assertEphemeralNodeOfRegistryCenter("new");
        assertThat(observer.checkExists().forPath(KEY).getCzxid(), not(oldCreatedZxid));
    }
    
    @Test
    void assertPersistEphemeralReplacesPersistentNodeWithChildren() throws Exception {
        observer.create().creatingParentsIfNeeded().forPath(KEY + "/child", "child".getBytes(StandardCharsets.UTF_8));
        regCenter.persistEphemeral(KEY, "new");
        assertEphemeralNodeOfRegistryCenter("new");
        assertThat(observer.getChildren().forPath(KEY).size(), is(0));
    }
    
    @Test
    void assertPersistEphemeralKeepsNodePresentWhileReplacingIt() throws Exception {
        regCenter.persistEphemeral(KEY, "old");
        CountDownLatch reading = new CountDownLatch(1);
        AtomicBoolean written = new AtomicBoolean();
        final CompletableFuture<Boolean> absent = CompletableFuture.supplyAsync(() -> {
            boolean result = false;
            while (!result && !written.get()) {
                result = isAbsent(observer);
                reading.countDown();
            }
            return result;
        });
        assertTrue(reading.await(10L, TimeUnit.SECONDS));
        for (int i = 0; i < 200; i++) {
            regCenter.persistEphemeral(KEY, "new-" + i);
        }
        written.set(true);
        assertFalse(absent.get(10L, TimeUnit.SECONDS));
    }
    
    @Test
    void assertPersistEphemeralWhenNodeOfOtherSessionExpiresBeforeItIsReplaced() throws Exception {
        CuratorFramework otherSession = newSession();
        createEphemeral(otherSession, "old");
        AtomicBoolean expired = new AtomicBoolean();
        interposeOnRegistryCenterClient(call -> {
            if ("transaction".equals(call) && expired.compareAndSet(false, true)) {
                otherSession.close();
            }
        });
        regCenter.persistEphemeral(KEY, "new");
        assertTrue(expired.get());
        assertEphemeralNodeOfRegistryCenter("new");
    }
    
    @Test
    void assertPersistEphemeralWhenOtherSessionCreatesNodeAfterItExpires() throws Exception {
        CuratorFramework otherSession = newSession();
        createEphemeral(otherSession, "old");
        CuratorFramework racingSession = newSession();
        AtomicBoolean expired = new AtomicBoolean();
        AtomicBoolean racing = new AtomicBoolean();
        interposeOnRegistryCenterClient(call -> {
            if ("transaction".equals(call) && expired.compareAndSet(false, true)) {
                otherSession.close();
            } else if ("create".equals(call) && expired.get() && racing.compareAndSet(false, true)) {
                createEphemeral(racingSession, "racing");
            }
        });
        regCenter.persistEphemeral(KEY, "new");
        assertTrue(racing.get());
        assertEphemeralNodeOfRegistryCenter("new");
    }
    
    @Test
    void assertPersistEphemeralWhenOtherSessionCreatesNodeAfterItIsChecked() throws Exception {
        CuratorFramework racingSession = newSession();
        AtomicBoolean racing = new AtomicBoolean();
        interposeOnRegistryCenterClient(call -> {
            if ("create".equals(call) && racing.compareAndSet(false, true)) {
                createEphemeral(racingSession, "racing");
            }
        });
        regCenter.persistEphemeral(KEY, "new");
        assertTrue(racing.get());
        assertEphemeralNodeOfRegistryCenter("new");
    }
    
    @Test
    void assertPersistEphemeralFailsWhenOtherSessionChangesNodeAgainAndAgain() {
        CuratorFramework racingSession = newSession();
        AtomicInteger creations = new AtomicInteger();
        interposeOnRegistryCenterClient(call -> {
            if ("create".equals(call)) {
                creations.incrementAndGet();
                createEphemeral(racingSession, "racing");
            } else if ("transaction".equals(call)) {
                removeNode(racingSession);
            }
        });
        RegException actual = assertThrows(RegException.class, () -> regCenter.persistEphemeral(KEY, "new"));
        assertTrue(actual.getMessage().contains(KEY));
        assertTrue(creations.get() > 1);
    }
    
    @Test
    void assertPersistEphemeralIgnoresConnectionLoss() throws Exception {
        ACLBackgroundPathAndBytesable<String> creator = failToCreateAbsentNode(CreateMode.EPHEMERAL, new KeeperException.ConnectionLossException());
        assertDoesNotThrow(() -> regCenter.persistEphemeral(KEY, "new"));
        verify(creator).forPath(eq(KEY), any(byte[].class));
    }
    
    @Test
    void assertPersistEphemeralIgnoresRemovedParent() throws Exception {
        ACLBackgroundPathAndBytesable<String> creator = failToCreateAbsentNode(CreateMode.EPHEMERAL, new KeeperException.NoNodeException());
        assertDoesNotThrow(() -> regCenter.persistEphemeral(KEY, "new"));
        verify(creator).forPath(eq(KEY), any(byte[].class));
    }
    
    @Test
    void assertPersistCreatesAbsentNode() throws Exception {
        regCenter.persist(KEY, "new");
        assertPersistentNode("new");
    }
    
    @Test
    void assertPersistUpdatesExistedNode() throws Exception {
        createPersistent(observer, "old");
        regCenter.persist(KEY, "new");
        assertPersistentNode("new");
    }
    
    @Test
    void assertPersistWhenOtherClientCreatesNodeAfterItIsChecked() throws Exception {
        AtomicBoolean racing = new AtomicBoolean();
        interposeOnRegistryCenterClient(call -> {
            if ("create".equals(call) && racing.compareAndSet(false, true)) {
                createPersistent(observer, "racing");
            }
        });
        regCenter.persist(KEY, "new");
        assertTrue(racing.get());
        assertPersistentNode("new");
    }
    
    @Test
    void assertPersistWhenOtherClientRemovesNodeAfterItIsChecked() throws Exception {
        createPersistent(observer, "old");
        AtomicBoolean removed = new AtomicBoolean();
        interposeOnRegistryCenterClient(call -> {
            if (("transaction".equals(call) || "setData".equals(call)) && removed.compareAndSet(false, true)) {
                removeNode(observer);
            }
        });
        regCenter.persist(KEY, "new");
        assertTrue(removed.get());
        assertPersistentNode("new");
    }
    
    @Test
    void assertPersistIgnoresConnectionLoss() throws Exception {
        ACLBackgroundPathAndBytesable<String> creator = failToCreateAbsentNode(CreateMode.PERSISTENT, new KeeperException.ConnectionLossException());
        assertDoesNotThrow(() -> regCenter.persist(KEY, "new"));
        verify(creator).forPath(eq(KEY), any(byte[].class));
    }
    
    @Test
    void assertPersistIgnoresRemovedParent() throws Exception {
        ACLBackgroundPathAndBytesable<String> creator = failToCreateAbsentNode(CreateMode.PERSISTENT, new KeeperException.NoNodeException());
        assertDoesNotThrow(() -> regCenter.persist(KEY, "new"));
        verify(creator).forPath(eq(KEY), any(byte[].class));
    }
    
    @Test
    void assertUpdateDoesNotCreateAbsentNode() throws Exception {
        assertDoesNotThrow(() -> regCenter.update(KEY, "new"));
        assertNull(observer.checkExists().forPath(KEY));
    }
    
    @Test
    void assertUpdateChangesExistedNode() throws Exception {
        createPersistent(observer, "old");
        regCenter.update(KEY, "new");
        assertPersistentNode("new");
    }
    
    private CuratorFramework newSession() {
        CuratorFramework result = CuratorFrameworkFactory.builder().connectString(EMBED_TESTING_SERVER.getConnectionString()).namespace(namespace).retryPolicy(new RetryOneTime(100)).build();
        result.start();
        try {
            assertTrue(result.blockUntilConnected(30, TimeUnit.SECONDS));
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        sessions.add(result);
        return result;
    }
    
    private void createEphemeral(final CuratorFramework session, final String value) {
        try {
            session.create().creatingParentsIfNeeded().withMode(CreateMode.EPHEMERAL).forPath(KEY, value.getBytes(StandardCharsets.UTF_8));
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            throw new IllegalStateException(ex);
        }
    }
    
    private void createPersistent(final CuratorFramework session, final String value) {
        try {
            session.create().creatingParentsIfNeeded().forPath(KEY, value.getBytes(StandardCharsets.UTF_8));
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            throw new IllegalStateException(ex);
        }
    }
    
    private boolean isAbsent(final CuratorFramework session) {
        try {
            return null == session.checkExists().forPath(KEY);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            throw new IllegalStateException(ex);
        }
    }
    
    private void removeNode(final CuratorFramework session) {
        try {
            session.delete().forPath(KEY);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            throw new IllegalStateException(ex);
        }
    }
    
    // The registry center uses a client on which the node is absent and the creation of it fails with the given exception.
    private ACLBackgroundPathAndBytesable<String> failToCreateAbsentNode(final CreateMode createMode, final KeeperException cause) throws Exception {
        CuratorFramework client = mock(CuratorFramework.class, RETURNS_DEEP_STUBS);
        when(client.checkExists().forPath(KEY)).thenReturn(null);
        ACLBackgroundPathAndBytesable<String> result = client.create().creatingParentsIfNeeded().withMode(createMode);
        when(result.forPath(eq(KEY), any(byte[].class))).thenThrow(cause);
        ReflectionUtils.setFieldValue(regCenter, "client", client);
        return result;
    }
    
    // The registry center uses a client which tells the consumer which call is about to be made, before it makes the call.
    private void interposeOnRegistryCenterClient(final Consumer<String> beforeCall) {
        Answer<Object> forwardToRegistryCenterClient = AdditionalAnswers.delegatesTo(regCenterClient);
        CuratorFramework interposedClient = mock(CuratorFramework.class, withSettings().defaultAnswer(invocation -> {
            beforeCall.accept(invocation.getMethod().getName());
            return forwardToRegistryCenterClient.answer(invocation);
        }));
        ReflectionUtils.setFieldValue(regCenter, "client", interposedClient);
    }
    
    private void assertEphemeralNodeOfRegistryCenter(final String expectedValue) throws Exception {
        Stat actualStat = observer.checkExists().forPath(KEY);
        assertNotNull(actualStat);
        assertThat(new String(observer.getData().forPath(KEY), StandardCharsets.UTF_8), is(expectedValue));
        assertThat(actualStat.getEphemeralOwner(), is(regCenterClient.getZookeeperClient().getZooKeeper().getSessionId()));
    }
    
    private void assertPersistentNode(final String expectedValue) throws Exception {
        Stat actualStat = observer.checkExists().forPath(KEY);
        assertNotNull(actualStat);
        assertThat(new String(observer.getData().forPath(KEY), StandardCharsets.UTF_8), is(expectedValue));
        assertThat(actualStat.getEphemeralOwner(), is(0L));
    }
}
