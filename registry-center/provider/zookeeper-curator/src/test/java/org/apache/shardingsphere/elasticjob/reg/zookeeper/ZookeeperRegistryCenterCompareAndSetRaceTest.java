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
import org.apache.curator.retry.RetryOneTime;
import org.apache.curator.utils.CloseableUtils;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.stubbing.Answer;

import java.nio.charset.StandardCharsets;
import java.util.LinkedList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

class ZookeeperRegistryCenterCompareAndSetRaceTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static final String KEY = "/test_job/sharding/0/running";
    
    private final List<CuratorFramework> sessions = new LinkedList<>();
    
    private String namespace;
    
    private ZookeeperRegistryCenter regCenter;
    
    private CuratorFramework regCenterClient;
    
    private CuratorFramework racingSession;
    
    @BeforeAll
    static void startServer() {
        EMBED_TESTING_SERVER.start();
    }
    
    @BeforeEach
    void setUp() {
        namespace = ZookeeperRegistryCenterCompareAndSetRaceTest.class.getSimpleName() + "-" + UUID.randomUUID();
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), namespace);
        zookeeperConfiguration.setConnectionTimeoutMilliseconds(30000);
        regCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
        regCenter.init();
        regCenterClient = regCenter.getClient();
        racingSession = newSession();
    }
    
    @AfterEach
    void tearDown() {
        sessions.forEach(CloseableUtils::closeQuietly);
        CloseableUtils.closeQuietly(regCenterClient);
    }
    
    @Test
    void assertCompareAndSetFailsWhenOtherClientCreatesNodeAfterItIsChecked() throws Exception {
        AtomicBoolean racing = new AtomicBoolean();
        interposeOnRegistryCenterClient(call -> {
            if ("create".equals(call) && racing.compareAndSet(false, true)) {
                createNode(racingSession, "racing");
            }
        });
        assertFalse(regCenter.compareAndSet(KEY, null, "new", false));
        assertTrue(racing.get());
        assertThat(getNodeData(), is("racing"));
    }
    
    @Test
    void assertCompareAndSetFailsWhenOtherClientRemovesNodeAfterItIsChecked() throws Exception {
        createNode(racingSession, "old");
        AtomicBoolean racing = new AtomicBoolean();
        interposeOnRegistryCenterClient(call -> {
            if ("setData".equals(call) && racing.compareAndSet(false, true)) {
                removeNode(racingSession);
            }
        });
        assertFalse(regCenter.compareAndSet(KEY, "old", "new", false));
        assertTrue(racing.get());
        assertNull(racingSession.checkExists().forPath(KEY));
    }
    
    @Test
    void assertCompareAndSetFailsWhenOtherClientChangesNodeAfterItIsChecked() throws Exception {
        createNode(racingSession, "old");
        AtomicBoolean racing = new AtomicBoolean();
        interposeOnRegistryCenterClient(call -> {
            if ("setData".equals(call) && racing.compareAndSet(false, true)) {
                changeNode(racingSession, "racing");
            }
        });
        assertFalse(regCenter.compareAndSet(KEY, "old", "new", false));
        assertTrue(racing.get());
        assertThat(getNodeData(), is("racing"));
    }
    
    @Test
    void assertCompareAndRemoveFailsWhenOtherClientRemovesNodeAfterItIsChecked() throws Exception {
        createNode(racingSession, "owner");
        AtomicBoolean racing = new AtomicBoolean();
        interposeOnRegistryCenterClient(call -> {
            if ("delete".equals(call) && racing.compareAndSet(false, true)) {
                removeNode(racingSession);
            }
        });
        assertFalse(regCenter.compareAndRemove(KEY, "owner"));
        assertTrue(racing.get());
        assertNull(racingSession.checkExists().forPath(KEY));
    }
    
    @Test
    void assertCompareAndRemoveFailsWhenOtherClientChangesNodeAfterItIsChecked() throws Exception {
        createNode(racingSession, "owner");
        AtomicBoolean racing = new AtomicBoolean();
        interposeOnRegistryCenterClient(call -> {
            if ("delete".equals(call) && racing.compareAndSet(false, true)) {
                changeNode(racingSession, "other-owner");
            }
        });
        assertFalse(regCenter.compareAndRemove(KEY, "owner"));
        assertTrue(racing.get());
        assertThat(getNodeData(), is("other-owner"));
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
    
    private void createNode(final CuratorFramework session, final String value) {
        try {
            session.create().creatingParentsIfNeeded().forPath(KEY, value.getBytes(StandardCharsets.UTF_8));
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            throw new IllegalStateException(ex);
        }
    }
    
    private void changeNode(final CuratorFramework session, final String value) {
        try {
            session.setData().forPath(KEY, value.getBytes(StandardCharsets.UTF_8));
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
    
    private String getNodeData() throws Exception {
        return new String(racingSession.getData().forPath(KEY), StandardCharsets.UTF_8);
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
}
