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

package org.apache.shardingsphere.elasticjob.reg.nacos;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.pojo.Instance;
import com.alibaba.nacos.api.utils.NetUtils;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.AdditionalAnswers;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

class NacosRegistryCenterTest {
    
    private static final String GROUP = "test-namespace";
    
    private static final String[] MALFORMED_CONTENTS = {"not json", "{}", "{\"epoch\":\"e\",\"revision\":1}", "{\"epoch\":\"e\",\"revision\":1,\"sequence\":0,\"nodes\":{\"/job/a\":{}}}"};
    
    private static final long SESSION_TIMEOUT_MILLISECONDS = 200L;
    
    private final FakeNacosServer server = new FakeNacosServer();
    
    private final List<NacosRegistryCenter> registryCenters = new LinkedList<>();
    
    private final ConfigService configService = server.createClient();
    
    private final NacosRegistryCenter registryCenter = createRegistryCenter(configService);
    
    private NacosRegistryCenter createRegistryCenter(final ConfigService client) {
        return createRegistryCenter(client, server.createNamingClient());
    }
    
    private NacosRegistryCenter createRegistryCenter(final ConfigService client, final NamingService namingClient) {
        NacosConfiguration config = new NacosConfiguration("nacos://127.0.0.1:8848", GROUP);
        config.setSessionTimeoutMilliseconds(SESSION_TIMEOUT_MILLISECONDS);
        NacosRegistryCenter result = new NacosRegistryCenter(config, client, namingClient);
        registryCenters.add(result);
        return result;
    }
    
    @AfterEach
    void tearDown() {
        server.setAvailable(true);
        registryCenters.forEach(NacosRegistryCenter::close);
    }
    
    @Test
    void assertNormalizeKeys() {
        assertThat(NacosRegistryCenter.normalizeKey("/job/"), is("/job"));
        assertThat(NacosRegistryCenter.normalizeKey("job"), is("/job"));
        assertThat(NacosRegistryCenter.normalizeKey(""), is("/"));
        assertThat(NacosRegistryCenter.resolveServerAddr("nacos://127.0.0.1:8848"), is("127.0.0.1:8848"));
        assertThat(NacosRegistryCenter.resolveServerAddr("127.0.0.1:8848"), is("127.0.0.1:8848"));
        assertThat(NacosRegistryCenter.toDataId("/"), is("elasticjob.jobs"));
        assertThat(NacosRegistryCenter.toDataId("/job/config"), is(NacosRegistryCenter.toDataId("/job/servers/127.0.0.1")));
        assertTrue(NacosRegistryCenter.toDataId("/中文 job").matches("elasticjob\\.job\\.[A-Za-z0-9_-]+"));
    }
    
    @Test
    void assertPersistAndGet() {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        registryCenter.persist("/job/config", "yaml");
        registryCenter.persist("/job/leader/sharding/necessary", "");
        for (NacosRegistryCenter each : Arrays.asList(registryCenter, other)) {
            assertThat(each.get("/job/config"), is("yaml"));
            assertThat(each.getDirectly("/job/config"), is("yaml"));
            assertThat(each.get("/job/leader/sharding/necessary"), is(""));
            assertTrue(each.isExisted("/job/config"));
            assertFalse(each.isExisted("/job/leader"));
            assertNull(each.get("/job/missing"));
            assertNull(each.getDirectly("/"));
        }
        registryCenter.update("/job/config", "changed");
        assertThat(other.get("/job/config"), is("changed"));
        assertTrue(registryCenter.isExisted("/"));
        assertNull(registryCenter.get("/"));
    }
    
    @Test
    void assertCompareAndSetReplacesOnlyExpectedValueAcrossClients() {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        registryCenter.persist("/job/counter", "1");
        assertTrue(other.compareAndSet("/job/counter", "1", "2"));
        assertFalse(registryCenter.compareAndSet("/job/counter", "1", "3"));
        assertThat(registryCenter.getDirectly("/job/counter"), is("2"));
        assertTrue(registryCenter.compareAndSet("/job/absent", null, "1"));
        assertFalse(other.compareAndSet("/job/absent", null, "2"));
        assertThat(other.getDirectly("/job/absent"), is("1"));
    }
    
    @Test
    void assertGetChildrenKeys() {
        registryCenter.persist("/job/sharding/0/instance", "a");
        registryCenter.persist("/job/sharding/1/instance", "b");
        registryCenter.persist("/job/config", "yaml");
        registryCenter.persist("/other-job", "class");
        assertThat(registryCenter.getChildrenKeys("/job/sharding"), is(Arrays.asList("1", "0")));
        assertThat(registryCenter.getChildrenKeys("/job"), is(Arrays.asList("sharding", "config")));
        assertThat(registryCenter.getNumChildren("/job"), is(2));
        assertThat(registryCenter.getChildrenKeys("/job/missing"), is(Collections.<String>emptyList()));
        assertThat(createRegistryCenter(server.createClient()).getChildrenKeys("/"), is(Arrays.asList("other-job", "job")));
    }
    
    @Test
    void assertGetChildrenKeysWithIpv6Servers() {
        registryCenter.persist("/job/servers/2001:db8::1", "ENABLED");
        registryCenter.persist("/job/servers/fd00::", "DISABLED");
        registryCenter.persist("/job/servers/192.168.0.1", "ENABLED");
        registryCenter.persist("/job/instances/2001:db8::1@-@1234-0123abcd", "instance");
        assertThat(registryCenter.getChildrenKeys("/job/servers"), is(Arrays.asList("fd00::", "2001:db8::1", "192.168.0.1")));
        assertThat(registryCenter.getChildrenKeys("/job/instances"), is(Collections.singletonList("2001:db8::1@-@1234-0123abcd")));
        assertThat(registryCenter.getDirectly("/job/servers/2001:db8::1"), is("ENABLED"));
    }
    
    @Test
    void assertRemove() {
        registryCenter.persist("/job/sharding/0/instance", "a");
        registryCenter.persist("/job/sharding/0/running", "a");
        registryCenter.persist("/job/sharding-other", "b");
        registryCenter.persist("/other-job/config", "yaml");
        registryCenter.remove("/job/sharding");
        assertThat(registryCenter.getChildrenKeys("/job"), is(Collections.singletonList("sharding-other")));
        registryCenter.remove("/job");
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.singletonList("other-job")));
        assertFalse(registryCenter.isExisted("/job/sharding-other"));
        registryCenter.remove("/");
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.<String>emptyList()));
        assertFalse(registryCenter.isExisted("/other-job/config"));
    }
    
    @Test
    void assertRemoveSubtreeKeepsKeysWithSamePrefix() {
        registryCenter.persist("/job/config", "yaml");
        registryCenter.persist("/job/servers/192.168.0.1", "");
        registryCenter.persist("/job2/config", "yaml");
        registryCenter.remove("/job");
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.singletonList("job2")));
        assertTrue(registryCenter.isExisted("/job2/config"));
        assertFalse(registryCenter.isExisted("/job/config"));
        assertFalse(registryCenter.isExisted("/job/servers/192.168.0.1"));
    }
    
    @Test
    void assertRemoveIfEqualsRemovesOnlyNodeWithExpectedValue() {
        registryCenter.persistEphemeral("/job/sharding/0/running", "instance-a");
        assertFalse(registryCenter.removeIfEquals("/job/sharding/0/running", "instance-b"));
        assertThat(registryCenter.getDirectly("/job/sharding/0/running"), is("instance-a"));
        assertTrue(registryCenter.removeIfEquals("/job/sharding/0/running", "instance-a"));
        assertFalse(registryCenter.isExisted("/job/sharding/0/running"));
        assertFalse(registryCenter.removeIfEquals("/job/sharding/0/running", "instance-a"));
    }
    
    @Test
    void assertRemoveIfEqualsKeepsOtherNodesOfJob() {
        registryCenter.persist("/job/sharding/0/running", "instance-a");
        registryCenter.persist("/job/sharding/1/running", "instance-a");
        assertTrue(registryCenter.removeIfEquals("/job/sharding/0/running", "instance-a"));
        assertThat(registryCenter.getDirectly("/job/sharding/1/running"), is("instance-a"));
    }
    
    @Test
    void assertRemoveIfEqualsWhenServerCannotBeReached() {
        registryCenter.persist("/job/sharding/0/running", "instance-a");
        server.setAvailable(false);
        assertFalse(registryCenter.removeIfEquals("/job/sharding/0/running", "instance-a"));
        server.setAvailable(true);
        assertThat(registryCenter.getDirectly("/job/sharding/0/running"), is("instance-a"));
    }
    
    @Test
    void assertRemoveIfEqualsKeepsNodeAfterClose() {
        registryCenter.persist("/job/sharding/0/running", "instance-a");
        registryCenter.close();
        assertFalse(registryCenter.removeIfEquals("/job/sharding/0/running", "instance-a"));
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        assertThat(other.getDirectly("/job/sharding/0/running"), is("instance-a"));
    }
    
    @Test
    void assertRemoveEphemeralNodesWhenClosed() {
        registryCenter.persist("/job/config", "yaml");
        registryCenter.persistEphemeral("/job/instances/1", "instance");
        registryCenter.persistEphemeralSequential("/job/sequence/node");
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        assertThat(other.getNumChildren("/job/sequence"), is(1));
        registryCenter.close();
        assertFalse(other.isExisted("/job/instances/1"));
        assertThat(other.getNumChildren("/job/sequence"), is(0));
        assertThat(other.get("/job/config"), is("yaml"));
    }
    
    @Test
    void assertKeepEphemeralNodesWrittenByAnotherSessionWhenClosed() {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        registryCenter.persistEphemeral("/job/leader/election/instance", "first");
        other.persistEphemeral("/job/leader/election/instance", "second");
        registryCenter.close();
        assertThat(other.get("/job/leader/election/instance"), is("second"));
    }
    
    @Test
    void assertRegisterNoSessionWithoutEphemeralNodes() {
        registryCenter.persist("/job/config", "yaml");
        registryCenter.checkSession();
        assertThat(server.countInstances(), is(0));
        registryCenter.persistEphemeral("/job/instances/1", "");
        assertThat(server.countInstances(), is(1));
        registryCenter.close();
        assertThat(server.countInstances(), is(0));
    }
    
    @Test
    void assertFailToPersistEphemeralNodeWhenSessionIsRefused() {
        server.setRejectingRegistrations(true);
        assertThrows(RegException.class, () -> registryCenter.persistEphemeral("/job/instances/1", ""));
        assertFalse(registryCenter.isExisted("/job/instances/1"));
    }
    
    @Test
    void assertRemoveEphemeralNodesOfSessionWhichIsGone() throws InterruptedException {
        NamingService crashedNamingClient = server.createNamingClient();
        NacosRegistryCenter crashed = createRegistryCenter(server.createClient(), crashedNamingClient);
        registryCenter.persistEphemeral("/job/instances/alive", "");
        crashed.persistEphemeral("/job/instances/crashed", "");
        crashed.persist("/job/servers/crashed", "");
        List<String> events = new LinkedList<>();
        registryCenter.watch("/job/instances", createRecordingListener(events), Runnable::run);
        server.disconnect(crashedNamingClient);
        registryCenter.checkSession();
        assertTrue(registryCenter.isExisted("/job/instances/crashed"));
        Thread.sleep(SESSION_TIMEOUT_MILLISECONDS);
        registryCenter.checkSession();
        assertThat(registryCenter.getChildrenKeys("/job/instances"), is(Collections.singletonList("alive")));
        assertTrue(registryCenter.isExisted("/job/servers/crashed"));
        assertThat(events, is(Collections.singletonList("DELETED /job/instances/crashed=")));
    }
    
    @Test
    void assertKeepEphemeralNodesWhileOwnSessionIsNotListed() throws InterruptedException {
        NamingService namingClient = server.createNamingClient();
        NacosRegistryCenter observer = createRegistryCenter(server.createClient(), namingClient);
        NamingService crashedNamingClient = server.createNamingClient();
        createRegistryCenter(server.createClient(), crashedNamingClient).persistEphemeral("/job/instances/crashed", "");
        observer.persistEphemeral("/job/instances/observer", "");
        server.disconnect(crashedNamingClient);
        server.disconnect(namingClient);
        observer.checkSession();
        assertThat(server.countInstances(), is(1));
        Thread.sleep(SESSION_TIMEOUT_MILLISECONDS);
        server.disconnect(namingClient);
        observer.checkSession();
        assertTrue(observer.isExisted("/job/instances/crashed"));
    }
    
    @Test
    void assertWaitForTheTimeoutAgainAfterReconnected() throws InterruptedException {
        NamingService crashedNamingClient = server.createNamingClient();
        createRegistryCenter(server.createClient(), crashedNamingClient).persistEphemeral("/job/instances/crashed", "");
        registryCenter.persistEphemeral("/job/instances/alive", "");
        server.disconnect(crashedNamingClient);
        registryCenter.checkSession();
        server.setAvailable(false);
        registryCenter.checkSession();
        server.setAvailable(true);
        registryCenter.checkSession();
        Thread.sleep(SESSION_TIMEOUT_MILLISECONDS);
        registryCenter.checkSession();
        assertTrue(registryCenter.isExisted("/job/instances/crashed"));
        Thread.sleep(SESSION_TIMEOUT_MILLISECONDS);
        registryCenter.checkSession();
        assertFalse(registryCenter.isExisted("/job/instances/crashed"));
    }
    
    @Test
    void assertRegisterAgainBeforeReadingAfterOthersRemovedItsNodes() throws InterruptedException {
        NamingService pausedNamingClient = server.createNamingClient();
        NacosRegistryCenter paused = createRegistryCenter(server.createClient(), pausedNamingClient);
        List<State> states = new LinkedList<>();
        paused.addConnectionStateChangedEventListener("/job", (registryCenter, state) -> {
            states.add(state);
            if (State.RECONNECTED == state) {
                paused.persistEphemeral("/job/instances/paused", "");
            }
        });
        expire(paused, pausedNamingClient, "/job/instances/paused");
        assertTrue(paused.isExisted("/job/instances/paused"));
        assertThat(states, is(Arrays.asList(State.LOST, State.RECONNECTED)));
        paused.checkSession();
        assertThat(states.size(), is(2));
        registryCenter.checkSession();
        Thread.sleep(SESSION_TIMEOUT_MILLISECONDS);
        registryCenter.checkSession();
        assertTrue(registryCenter.isExisted("/job/instances/paused"));
    }
    
    // A job is resumed under its lock, and reads the registry center, while another read renews the session and its listeners pause the job.
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertRenewExpiredSessionWhileReaderHoldsLockWhichListenerNeeds() throws InterruptedException {
        NamingService namingClient = server.createNamingClient();
        CountDownLatch deregistering = new CountDownLatch(1);
        CountDownLatch deregistered = new CountDownLatch(1);
        NamingService slowNamingClient = Mockito.mock(NamingService.class, invocation -> {
            if ("deregisterInstance".equals(invocation.getMethod().getName())) {
                deregistering.countDown();
                deregistered.await();
            }
            return invocation.getMethod().invoke(namingClient, invocation.getArguments());
        });
        NacosRegistryCenter paused = createRegistryCenter(server.createClient(), slowNamingClient);
        Object jobLock = new Object();
        List<State> states = new CopyOnWriteArrayList<>();
        paused.addConnectionStateChangedEventListener("/job", (registryCenter, state) -> {
            synchronized (jobLock) {
                states.add(state);
            }
        });
        expire(paused, namingClient, "/job/instances/paused");
        Thread reader = new Thread(() -> paused.getChildrenKeys("/job/instances"));
        reader.setDaemon(true);
        reader.start();
        assertTrue(deregistering.await(10L, TimeUnit.SECONDS));
        Thread resumer = new Thread(() -> {
            synchronized (jobLock) {
                paused.getChildrenKeys("/job/instances");
            }
        });
        resumer.setDaemon(true);
        resumer.start();
        while (Thread.State.BLOCKED != resumer.getState() && resumer.isAlive()) {
            Thread.sleep(10L);
        }
        deregistered.countDown();
        reader.join(10000L);
        resumer.join(10000L);
        assertFalse(reader.isAlive());
        assertFalse(resumer.isAlive());
        assertThat(states, is(Arrays.asList(State.LOST, State.RECONNECTED)));
    }
    
    @Test
    void assertRenewExpiredSessionWhenChecked() throws InterruptedException {
        NamingService pausedNamingClient = server.createNamingClient();
        NacosRegistryCenter paused = createRegistryCenter(server.createClient(), pausedNamingClient);
        List<State> states = new LinkedList<>();
        paused.addConnectionStateChangedEventListener("/job", (registryCenter, state) -> states.add(state));
        expire(paused, pausedNamingClient, "/job/instances/paused");
        paused.checkSession();
        assertThat(states, is(Arrays.asList(State.LOST, State.RECONNECTED)));
        assertFalse(paused.isExisted("/job/instances/paused"));
    }
    
    @Test
    void assertReportSessionExpiryWhenTheNewSessionCannotBeRegisteredAtOnce() throws InterruptedException {
        NamingService pausedNamingClient = server.createNamingClient();
        NacosRegistryCenter paused = createRegistryCenter(server.createClient(), pausedNamingClient);
        List<State> states = new LinkedList<>();
        paused.addConnectionStateChangedEventListener("/job", (registryCenter, state) -> states.add(state));
        expire(paused, pausedNamingClient, "/job/instances/paused");
        server.setRejectingRegistrations(true);
        paused.checkSession();
        assertThat(states, is(Arrays.asList(State.LOST, State.RECONNECTED)));
    }
    
    @Test
    void assertForgetClientsWhenTheServerCannotBeConnected() {
        server.setAvailable(false);
        NacosConfiguration config = new NacosConfiguration("nacos://127.0.0.1:8848", GROUP);
        config.setTimeoutMs(100L);
        NacosRegistryCenter unreachable = new NacosRegistryCenter(config, server.createClient(), server.createNamingClient());
        assertThrows(RegException.class, unreachable::awaitConnection);
        // So that init does not return as if the registry center was initialized.
        assertNull(unreachable.getConfigService());
    }
    
    @Test
    void assertCompareAndSetOnlyWhenExpectedValueMatchesAcrossClients() {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        assertTrue(registryCenter.compareAndSet("/job/token", null, "1", false));
        assertFalse(other.compareAndSet("/job/token", null, "2", false));
        assertFalse(registryCenter.compareAndSet("/job/token", "0", "3", false));
        assertTrue(other.compareAndSet("/job/token", "1", "2", false));
        assertThat(registryCenter.getDirectly("/job/token"), is("2"));
        assertThat(other.getDirectly("/job/token"), is("2"));
    }
    
    @Test
    void assertRemoveIfEqualsOnlyWhenExpectedValueMatchesAcrossClients() {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        registryCenter.persist("/job/running/0", "instance-a");
        assertFalse(other.removeIfEquals("/job/running/0", "instance-b"));
        assertTrue(other.removeIfEquals("/job/running/0", "instance-a"));
        assertFalse(registryCenter.isExisted("/job/running/0"));
        assertFalse(registryCenter.removeIfEquals("/job/running/0", "instance-a"));
    }
    
    @Test
    void assertCompareAndSetEphemeralNodeIsRemovedWhenSessionCloses() {
        NacosRegistryCenter owner = createRegistryCenter(server.createClient());
        assertTrue(owner.compareAndSet("/job/running/1", null, "instance-a", true));
        assertTrue(registryCenter.isExisted("/job/running/1"));
        owner.close();
        assertFalse(registryCenter.isExisted("/job/running/1"));
    }
    
    @Test
    void assertEphemeralNodeIsRemovedWhenSessionClosesAfterRemoveIfEqualsFailed() {
        NacosRegistryCenter owner = createRegistryCenter(server.createClient());
        assertTrue(owner.compareAndSet("/job/running/1", null, "instance-a", true));
        // The node which another client writes stays with the session which created it, as on ZooKeeper, so the owner has to remove it when its session closes.
        assertTrue(registryCenter.compareAndSet("/job/running/1", "instance-a", "instance-b", false));
        assertFalse(owner.removeIfEquals("/job/running/1", "instance-a"));
        owner.close();
        assertFalse(registryCenter.isExisted("/job/running/1"));
    }
    
    @Test
    void assertEphemeralNodeWhichAnotherClientRemovedAndCreatedAgainStaysWhenSessionOfCreatorCloses() {
        NacosRegistryCenter owner = createRegistryCenter(server.createClient());
        NacosRegistryCenter taker = createRegistryCenter(server.createClient());
        assertTrue(owner.compareAndSet("/job/running/1", null, "instance-a", true));
        assertTrue(taker.removeIfEquals("/job/running/1", "instance-a"));
        assertTrue(taker.compareAndSet("/job/running/1", null, "instance-b", true));
        owner.close();
        assertThat(registryCenter.getDirectly("/job/running/1"), is("instance-b"));
        taker.close();
        assertFalse(registryCenter.isExisted("/job/running/1"));
    }
    
    @Test
    void assertCompareAndSetChangesNothingWhenClosed() {
        registryCenter.persist("/job/token", "1");
        registryCenter.close();
        assertFalse(registryCenter.compareAndSet("/job/token", "1", "2", false));
        assertFalse(registryCenter.compareAndSet("/job/new", null, "1", true));
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        assertThat(other.getDirectly("/job/token"), is("1"));
        assertFalse(other.isExisted("/job/new"));
    }
    
    @Test
    void assertCompareAndSetAndRemoveIfEqualsChangeNothingOfRoot() {
        assertFalse(registryCenter.compareAndSet("/", null, "1", false));
        assertFalse(registryCenter.compareAndSet("", null, "1", true));
        assertFalse(registryCenter.removeIfEquals("/", "1"));
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertCompareAndSetWithoutValueStoresEmptyValue() {
        assertTrue(registryCenter.compareAndSet("/job/token", null, null, false));
        assertThat(registryCenter.getDirectly("/job/token"), is(""));
        assertFalse(registryCenter.compareAndSet("/job/token", null, "1", false));
        assertTrue(registryCenter.compareAndSet("/job/token", "", "1", false));
        assertThat(registryCenter.getDirectly("/job/token"), is("1"));
    }
    
    @Test
    void assertCompareAndSetFailsWhenTheServerCannotBeReached() {
        registryCenter.persist("/job/token", "1");
        server.setAvailable(false);
        // An interrupted thread gives up at once instead of waiting until the loss of the connection is reported
        Thread.currentThread().interrupt();
        try {
            RegException actual = assertThrows(RegException.class, () -> registryCenter.compareAndSet("/job/token", "1", "2", false));
            assertThat(actual.getCause().getMessage(), is("Cannot reach nacos to change key /job/token"));
        } finally {
            assertTrue(Thread.interrupted());
            server.setAvailable(true);
        }
        assertThat(registryCenter.getDirectly("/job/token"), is("1"));
    }
    
    // Lets the other registry center remove the ephemeral node of one whose session went missing.
    private void expire(final NacosRegistryCenter paused, final NamingService pausedNamingClient, final String key) throws InterruptedException {
        paused.persistEphemeral(key, "");
        registryCenter.persistEphemeral("/job/instances/alive", "");
        server.disconnect(pausedNamingClient);
        registryCenter.checkSession();
        Thread.sleep(SESSION_TIMEOUT_MILLISECONDS);
        registryCenter.checkSession();
        assertFalse(registryCenter.isExisted(key));
    }
    
    @Test
    void assertFailToInitWhenSessionTimeoutIsNotPositive() {
        for (long each : new long[]{0L, -1L}) {
            NacosConfiguration config = new NacosConfiguration("nacos://127.0.0.1:8848", GROUP);
            config.setSessionTimeoutMilliseconds(each);
            NacosRegistryCenter invalid = new NacosRegistryCenter(config, server.createClient(), server.createNamingClient());
            assertThrows(IllegalArgumentException.class, invalid::init);
        }
    }
    
    @Test
    void assertChoosePortWhichAnotherSessionOfTheHostDoesNotUse() throws NacosException {
        NamingService namingService = Mockito.mock(NamingService.class);
        NacosSessions sessions = new NacosSessions(namingService, GROUP);
        Instance other = new Instance();
        other.setIp(NetUtils.localIp());
        other.setPort(1 + Math.floorMod(sessions.getId().hashCode(), 65535));
        other.addMetadata("session", "other");
        Mockito.when(namingService.getAllInstances(NacosSessions.SERVICE_NAME, GROUP, false)).thenReturn(Collections.singletonList(other));
        sessions.register();
        ArgumentCaptor<Instance> captor = ArgumentCaptor.forClass(Instance.class);
        Mockito.verify(namingService).registerInstance(Mockito.eq(NacosSessions.SERVICE_NAME), Mockito.eq(GROUP), captor.capture());
        assertNotEquals(other.getPort(), captor.getValue().getPort());
        assertThat(captor.getValue().getMetadata().get("session"), is(sessions.getId()));
    }
    
    @Test
    void assertRegisterRetriesWhenChoosingThePortIsDisconnected() throws NacosException {
        NamingService namingService = Mockito.mock(NamingService.class);
        NacosSessions sessions = new NacosSessions(namingService, GROUP);
        Mockito.when(namingService.getAllInstances(NacosSessions.SERVICE_NAME, GROUP, false))
                .thenThrow(new NacosException(NacosException.CLIENT_DISCONNECT, "Client not connected"));
        sessions.register();
        // The instance was never passed to the naming client, so nothing is registered on reconnect and registering is tried again.
        Mockito.verify(namingService, Mockito.never()).registerInstance(Mockito.eq(NacosSessions.SERVICE_NAME), Mockito.eq(GROUP), Mockito.any(Instance.class));
        Mockito.doReturn(Collections.emptyList()).when(namingService).getAllInstances(NacosSessions.SERVICE_NAME, GROUP, false);
        sessions.register();
        Mockito.verify(namingService).registerInstance(Mockito.eq(NacosSessions.SERVICE_NAME), Mockito.eq(GROUP), Mockito.any(Instance.class));
    }
    
    @Test
    void assertSessionStaysRegisteredWhenRegisteringTheInstanceIsDisconnected() throws NacosException {
        NamingService namingService = Mockito.mock(NamingService.class);
        NacosSessions sessions = new NacosSessions(namingService, GROUP);
        Mockito.when(namingService.getAllInstances(NacosSessions.SERVICE_NAME, GROUP, false)).thenReturn(Collections.emptyList());
        Mockito.doThrow(new NacosException(NacosException.CLIENT_DISCONNECT, "Client not connected"))
                .when(namingService).registerInstance(Mockito.eq(NacosSessions.SERVICE_NAME), Mockito.eq(GROUP), Mockito.any(Instance.class));
        sessions.register();
        sessions.register();
        // The naming client has the instance in its cache and registers it once connected.
        Mockito.verify(namingService, Mockito.times(1)).registerInstance(Mockito.eq(NacosSessions.SERVICE_NAME), Mockito.eq(GROUP), Mockito.any(Instance.class));
    }
    
    @Test
    void assertKeepSessionWhichRegisteredAgainMeanwhile() throws NacosException {
        NamingService namingService = Mockito.mock(NamingService.class);
        NacosSessions sessions = new NacosSessions(namingService, GROUP);
        Instance back = new Instance();
        back.addMetadata("session", "back");
        Mockito.when(namingService.getAllInstances(NacosSessions.SERVICE_NAME, GROUP, false)).thenReturn(Collections.singletonList(back));
        assertThat(sessions.retainMissing(new HashSet<>(Arrays.asList("back", "gone"))), is(Collections.singleton("gone")));
    }
    
    @Test
    void assertRetainNothingWhenOwnSessionIsMissing() throws NacosException {
        NamingService namingService = Mockito.mock(NamingService.class);
        NacosSessions sessions = new NacosSessions(namingService, GROUP);
        sessions.register();
        Instance other = new Instance();
        other.addMetadata("session", "other");
        Mockito.when(namingService.getAllInstances(NacosSessions.SERVICE_NAME, GROUP, false)).thenReturn(Collections.singletonList(other));
        assertThat(sessions.retainMissing(new HashSet<>(Arrays.asList("other", "gone"))), is(Collections.<String>emptySet()));
        Mockito.verify(namingService, Mockito.times(2)).registerInstance(Mockito.eq(NacosSessions.SERVICE_NAME), Mockito.eq(GROUP), Mockito.any(Instance.class));
    }
    
    @Test
    void assertReuseThePortWhenRegisteringAgain() throws NacosException {
        NamingService namingService = Mockito.mock(NamingService.class);
        NacosSessions sessions = new NacosSessions(namingService, GROUP);
        sessions.register();
        Instance other = new Instance();
        other.setIp(NetUtils.localIp());
        other.setPort(1 + Math.floorMod(sessions.getId().hashCode(), 65535));
        other.addMetadata("session", "other");
        Mockito.when(namingService.getAllInstances(NacosSessions.SERVICE_NAME, GROUP, false)).thenReturn(Collections.singletonList(other));
        sessions.retainMissing(Collections.singleton("gone"));
        ArgumentCaptor<Instance> captor = ArgumentCaptor.forClass(Instance.class);
        Mockito.verify(namingService, Mockito.times(2)).registerInstance(Mockito.eq(NacosSessions.SERVICE_NAME), Mockito.eq(GROUP), captor.capture());
        assertThat(captor.getAllValues().get(1).getPort(), is(captor.getAllValues().get(0).getPort()));
    }
    
    @Test
    void assertWaitForTheConnection() {
        registryCenter.awaitConnection();
        server.setAvailable(false);
        NacosConfiguration config = new NacosConfiguration("nacos://127.0.0.1:8848", GROUP);
        config.setTimeoutMs(100L);
        NacosRegistryCenter unreachable = new NacosRegistryCenter(config, server.createClient(), server.createNamingClient());
        assertThrows(RegException.class, unreachable::awaitConnection);
    }
    
    @Test
    void assertIgnoreEphemeralNodeWhenTheServerCannotBeReached() {
        server.setAvailable(false);
        registryCenter.persistEphemeral("/job/instances/1", "");
        server.setAvailable(true);
        assertFalse(registryCenter.isExisted("/job/instances/1"));
    }
    
    @Test
    void assertReportConnectionState() {
        // The session timeout does not elapse between the checks of this test.
        NacosConfiguration config = new NacosConfiguration("nacos://127.0.0.1:8848", GROUP);
        config.setSessionTimeoutMilliseconds(60000L);
        NacosRegistryCenter patient = new NacosRegistryCenter(config, server.createClient(), server.createNamingClient());
        registryCenters.add(patient);
        List<State> states = new LinkedList<>();
        patient.addConnectionStateChangedEventListener("/job", (center, state) -> states.add(state));
        patient.checkSession();
        server.setAvailable(false);
        patient.checkSession();
        patient.checkSession();
        server.setAvailable(true);
        patient.checkSession();
        assertThat(states, is(Arrays.asList(State.UNAVAILABLE, State.RECONNECTED)));
    }
    
    @Test
    void assertReportSessionLossOnceWhenServerCannotBeReachedForSessionTimeout() throws InterruptedException {
        List<State> states = new LinkedList<>();
        registryCenter.addConnectionStateChangedEventListener("/job", (center, state) -> states.add(state));
        registryCenter.checkSession();
        server.setAvailable(false);
        registryCenter.checkSession();
        Thread.sleep(SESSION_TIMEOUT_MILLISECONDS);
        registryCenter.checkSession();
        registryCenter.checkSession();
        server.setAvailable(true);
        registryCenter.checkSession();
        assertThat(states, is(Arrays.asList(State.UNAVAILABLE, State.LOST, State.RECONNECTED)));
    }
    
    @Test
    void assertReportSessionLossBeforeSessionTimeoutElapses() throws InterruptedException {
        NacosConfiguration config = new NacosConfiguration("nacos://127.0.0.1:8848", GROUP);
        config.setSessionTimeoutMilliseconds(4000L);
        NacosRegistryCenter longSession = new NacosRegistryCenter(config, server.createClient(), server.createNamingClient());
        registryCenters.add(longSession);
        List<State> states = new LinkedList<>();
        longSession.addConnectionStateChangedEventListener("/job", (center, state) -> states.add(state));
        longSession.checkSession();
        server.setAvailable(false);
        longSession.checkSession();
        // More than three quarters of the session timeout, but less than all of it, so the others still keep the nodes of this session.
        Thread.sleep(3100L);
        longSession.checkSession();
        assertThat(states, is(Arrays.asList(State.UNAVAILABLE, State.LOST)));
    }
    
    @Test
    @Timeout(10)
    void assertOnlySessionCheckerThreadReportsConnectionStates() throws InterruptedException {
        assertFalse(registryCenter.isReportingConnectionStatesOnCurrentThread());
        AtomicBoolean reportingOnSessionChecker = new AtomicBoolean();
        Thread sessionChecker = registryCenter.createSessionCheckerThread(() -> reportingOnSessionChecker.set(registryCenter.isReportingConnectionStatesOnCurrentThread()));
        sessionChecker.start();
        sessionChecker.join();
        assertTrue(reportingOnSessionChecker.get());
        assertFalse(registryCenter.isReportingConnectionStatesOnCurrentThread());
    }
    
    @Test
    @Timeout(60)
    void assertThreadWhichInitStartsCountsAsOneWhichReportsConnectionStates() throws InterruptedException {
        NacosRegistryCenter initialized = new NacosRegistryCenter(new NacosConfiguration("nacos://127.0.0.1:8848", GROUP));
        registryCenters.add(initialized);
        NamingService namingClient = server.createNamingClient();
        try (MockedStatic<NacosFactory> nacosFactory = Mockito.mockStatic(NacosFactory.class)) {
            nacosFactory.when(() -> NacosFactory.createConfigService(any(Properties.class))).thenReturn(configService);
            nacosFactory.when(() -> NacosFactory.createNamingService(any(Properties.class))).thenReturn(namingClient);
            initialized.init();
        }
        BlockingQueue<Boolean> reportedOnCurrentThread = new LinkedBlockingQueue<>();
        initialized.addConnectionStateChangedEventListener("/job",
                (center, state) -> reportedOnCurrentThread.add(initialized.isReportingConnectionStatesOnCurrentThread()));
        // A state is only reported when the connection changes between two checks, so it is changed until one is.
        Boolean actual = null;
        for (int i = 0; null == actual && i < 20; i++) {
            server.setAvailable(1 == i % 2);
            actual = reportedOnCurrentThread.poll(1500L, TimeUnit.MILLISECONDS);
        }
        assertThat(actual, is(true));
    }
    
    // While its connection is lost, the naming client asks the server for its status over HTTP, which can block for as long as the server does not answer.
    @Test
    @Timeout(60)
    void assertLossIsReportedWhileStatusOfServerDoesNotAnswer() throws InterruptedException {
        NamingService namingClient = server.createNamingClient();
        CountDownLatch answer = new CountDownLatch(1);
        AtomicBoolean answering = new AtomicBoolean(true);
        Mockito.doAnswer(invocation -> {
            if (!answering.get()) {
                answer.await();
            }
            return "UP";
        }).when(namingClient).getServerStatus();
        NacosRegistryCenter center = createRegistryCenter(server.createClient(), namingClient);
        List<State> states = new CopyOnWriteArrayList<>();
        center.addConnectionStateChangedEventListener("/job", (client, state) -> states.add(state));
        center.checkSession();
        answering.set(false);
        center.checkSession();
        Thread.sleep(SESSION_TIMEOUT_MILLISECONDS);
        center.checkSession();
        assertThat(states, is(Arrays.asList(State.UNAVAILABLE, State.LOST)));
        answer.countDown();
        for (int i = 0; i < 100 && states.size() < 3; i++) {
            center.checkSession();
            Thread.sleep(50L);
        }
        assertThat(states, is(Arrays.asList(State.UNAVAILABLE, State.LOST, State.RECONNECTED)));
    }
    
    // The config client may lose its connection while the naming client takes long to answer.
    @Test
    @Timeout(60)
    void assertLateStatusOfServerDoesNotReportReconnectionWhileConfigClientIsDisconnected() throws InterruptedException {
        ConfigService configClient = server.createClient();
        NamingService namingClient = server.createNamingClient();
        AtomicBoolean configUp = new AtomicBoolean(true);
        AtomicBoolean answering = new AtomicBoolean(true);
        CountDownLatch answer = new CountDownLatch(1);
        Mockito.doAnswer(invocation -> configUp.get() ? "UP" : "DOWN").when(configClient).getServerStatus();
        Mockito.doAnswer(invocation -> {
            if (!answering.get()) {
                answer.await();
            }
            return "UP";
        }).when(namingClient).getServerStatus();
        NacosRegistryCenter center = createRegistryCenter(configClient, namingClient);
        List<State> states = new CopyOnWriteArrayList<>();
        center.addConnectionStateChangedEventListener("/job", (client, state) -> states.add(state));
        center.checkSession();
        answering.set(false);
        center.checkSession();
        configUp.set(false);
        answer.countDown();
        for (int i = 0; i < 5; i++) {
            Thread.sleep(50L);
            center.checkSession();
        }
        // LOST follows UNAVAILABLE, as the session timeout of these tests is short.
        assertTrue(states.contains(State.UNAVAILABLE));
        assertFalse(states.contains(State.RECONNECTED));
    }
    
    @Test
    @Timeout(60)
    void assertLossBeforeFirstCheckAfterInitIsReported() throws InterruptedException {
        NacosConfiguration config = new NacosConfiguration("nacos://127.0.0.1:8848", GROUP);
        config.setSessionTimeoutMilliseconds(SESSION_TIMEOUT_MILLISECONDS);
        ConfigService configClient = server.createClient();
        NamingService namingClient = server.createNamingClient();
        NacosRegistryCenter center = new NacosRegistryCenter(config);
        registryCenters.add(center);
        List<State> states = new CopyOnWriteArrayList<>();
        center.addConnectionStateChangedEventListener("/job", (client, state) -> states.add(state));
        try (MockedStatic<NacosFactory> nacosFactory = Mockito.mockStatic(NacosFactory.class)) {
            nacosFactory.when(() -> NacosFactory.createConfigService(any(Properties.class))).thenReturn(configClient);
            nacosFactory.when(() -> NacosFactory.createNamingService(any(Properties.class))).thenReturn(namingClient);
            center.init();
        }
        // The checks of the session checker start after its interval, so the server is lost before the first one.
        server.setAvailable(false);
        assertThat(awaitFirstState(states), is(State.UNAVAILABLE));
    }
    
    @Test
    @Timeout(60)
    void assertLossIsReportedAfterInitIsTriedAgainOnceClosed() throws InterruptedException {
        NacosConfiguration config = new NacosConfiguration("nacos://127.0.0.1:8848", GROUP);
        config.setTimeoutMs(100L);
        config.setSessionTimeoutMilliseconds(SESSION_TIMEOUT_MILLISECONDS);
        ConfigService configClient = server.createClient();
        NamingService namingClient = server.createNamingClient();
        NacosRegistryCenter center = new NacosRegistryCenter(config);
        registryCenters.add(center);
        List<State> states = new CopyOnWriteArrayList<>();
        center.addConnectionStateChangedEventListener("/job", (client, state) -> states.add(state));
        try (MockedStatic<NacosFactory> nacosFactory = Mockito.mockStatic(NacosFactory.class)) {
            nacosFactory.when(() -> NacosFactory.createConfigService(any(Properties.class))).thenReturn(configClient);
            nacosFactory.when(() -> NacosFactory.createNamingService(any(Properties.class))).thenReturn(namingClient);
            server.setAvailable(false);
            assertThrows(RegException.class, center::init);
            center.close();
            server.setAvailable(true);
            center.init();
        }
        server.setAvailable(false);
        assertThat(awaitFirstState(states), is(State.UNAVAILABLE));
    }
    
    // A check does not wait again for a query which an earlier check has waited for, so that the checks still follow each other at their interval.
    @Test
    @Timeout(60)
    void assertCheckDoesNotWaitAgainForStatusQueryWhichDoesNotAnswer() {
        NamingService namingClient = server.createNamingClient();
        CountDownLatch answer = new CountDownLatch(1);
        Mockito.doAnswer(invocation -> {
            answer.await();
            return "UP";
        }).when(namingClient).getServerStatus();
        NacosRegistryCenter center = createRegistryCenter(server.createClient(), namingClient);
        center.checkSession();
        long startedAt = System.nanoTime();
        for (int i = 0; i < 5; i++) {
            center.checkSession();
        }
        // Waiting for the status in each of these checks would take five seconds.
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt) < 4000L);
        answer.countDown();
    }
    
    private State awaitFirstState(final List<State> states) throws InterruptedException {
        for (int i = 0; i < 300 && states.isEmpty(); i++) {
            Thread.sleep(100L);
        }
        assertFalse(states.isEmpty());
        return states.get(0);
    }
    
    @Test
    @Timeout(60)
    void assertFailedStatusQueryDoesNotStopLaterOnes() {
        NamingService namingClient = server.createNamingClient();
        Mockito.doThrow(new IllegalStateException("The query fails.")).doReturn("UP").doReturn("DOWN").when(namingClient).getServerStatus();
        NacosRegistryCenter center = createRegistryCenter(server.createClient(), namingClient);
        List<State> states = new CopyOnWriteArrayList<>();
        center.addConnectionStateChangedEventListener("/job", (client, state) -> states.add(state));
        center.checkSession();
        center.checkSession();
        center.checkSession();
        assertThat(states, is(Collections.singletonList(State.UNAVAILABLE)));
    }
    
    @Test
    @Timeout(60)
    void assertNothingIsReportedWhenCheckIsInterruptedWhileWaitingForStatus() {
        NamingService namingClient = server.createNamingClient();
        CountDownLatch answer = new CountDownLatch(1);
        NacosRegistryCenter center = createRegistryCenter(server.createClient(), namingClient);
        List<State> states = new CopyOnWriteArrayList<>();
        center.addConnectionStateChangedEventListener("/job", (client, state) -> states.add(state));
        center.checkSession();
        Mockito.doAnswer(invocation -> {
            answer.await();
            return "UP";
        }).when(namingClient).getServerStatus();
        Thread.currentThread().interrupt();
        center.checkSession();
        assertTrue(Thread.interrupted());
        assertThat(states, is(Collections.emptyList()));
        answer.countDown();
    }
    
    @Test
    void assertPersistSequential() {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        String first = registryCenter.persistSequential("/job/sequence/node", "1");
        String second = other.persistSequential("/job/sequence/node", "2");
        assertNotEquals(first, second);
        assertTrue(first.matches("/job/sequence/node\\d{10}"));
        assertThat(registryCenter.get(second), is("2"));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"en-US", "ar-SA", "ar-EG", "fa-IR", "bn-BD", "mr-IN", "ne-NP", "my-MM"})
    @ResourceLock(Resources.LOCALE)
    void assertPersistSequentialUsesAsciiDigits(final String languageTag) {
        Locale previousLocale = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag(languageTag));
            String actual = registryCenter.persistSequential("/job/seq-", "value");
            assertTrue(actual.matches("/job/seq-[0-9]{10}"), () -> "Unexpected sequential key for locale " + languageTag + ": " + actual);
            assertThat(registryCenter.get(actual), is("value"));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previousLocale);
        }
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"en-US", "ar-SA", "ar-EG", "fa-IR", "bn-BD", "mr-IN", "ne-NP", "my-MM"})
    @ResourceLock(Resources.LOCALE)
    void assertPersistEphemeralSequentialUsesAsciiDigits(final String languageTag) {
        Locale previousLocale = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag(languageTag));
            registryCenter.persistEphemeralSequential("/job/eseq-");
            List<String> children = registryCenter.getChildrenKeys("/job");
            assertThat(children.size(), is(1));
            assertTrue(children.get(0).matches("eseq-[0-9]{10}"), () -> "Unexpected ephemeral sequential child for locale " + languageTag + ": " + children.get(0));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previousLocale);
        }
    }
    
    @Test
    void assertKeepConcurrentChangesOfSeveralClients() throws InterruptedException, ExecutionException, TimeoutException {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        ExecutorService executorService = Executors.newFixedThreadPool(8);
        try {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                NacosRegistryCenter each = 0 == i % 2 ? registryCenter : other;
                String key = "/job/instances/" + i;
                futures.add(CompletableFuture.runAsync(() -> each.persist(key, ""), executorService));
            }
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).get(30L, TimeUnit.SECONDS);
        } finally {
            executorService.shutdownNow();
        }
        assertThat(registryCenter.getNumChildren("/job/instances"), is(50));
        assertThat(other.getNumChildren("/job/instances"), is(50));
    }
    
    @Test
    void assertChangeFromNewerContentWhenAnotherClientChangedItFirst() {
        ConfigService otherClient = server.createClient();
        NacosRegistryCenter other = createRegistryCenter(otherClient);
        other.persist("/job/config", "yaml");
        server.pauseNotifications(otherClient);
        registryCenter.persist("/job/instances/1", "");
        other.persist("/job/instances/2", "");
        assertThat(registryCenter.getNumChildren("/job/instances"), is(2));
        assertThat(other.getNumChildren("/job/instances"), is(2));
    }
    
    @Test
    void assertIgnoreOlderContent() {
        registryCenter.persist("/job/config", "old");
        String older = server.read(NacosRegistryCenter.toDataId("/job"), GROUP);
        registryCenter.persist("/job/config", "new");
        server.overwrite(NacosRegistryCenter.toDataId("/job"), GROUP, older);
        server.resumeNotifications(configService);
        assertThat(registryCenter.get("/job/config"), is("new"));
    }
    
    @Test
    void assertFailWhenTheServerKeepsRejectingAChange() {
        registryCenter.persist("/job/config", "yaml");
        server.setRejectingChanges(true);
        // An interrupted thread gives up at once instead of retrying until the timeout
        Thread.currentThread().interrupt();
        try {
            RegException actual = assertThrows(RegException.class, () -> registryCenter.persist("/job/config", "changed"));
            assertTrue(actual.getCause() instanceof InterruptedException);
        } finally {
            assertTrue(Thread.interrupted());
            server.setRejectingChanges(false);
        }
    }
    
    @Test
    void assertKeepChangeMadeWhileTheConnectionIsLostForAMoment() throws InterruptedException, ExecutionException, TimeoutException {
        registryCenter.persist("/job/config", "yaml");
        server.setAvailable(false);
        CompletableFuture<Void> change = CompletableFuture.runAsync(() -> registryCenter.persist("/job/config", "changed"));
        Thread.sleep(300L);
        server.setAvailable(true);
        change.get(5L, TimeUnit.SECONDS);
        assertThat(registryCenter.getDirectly("/job/config"), is("changed"));
    }
    
    @Test
    void assertIgnoreChangeWhenTheServerCannotBeReached() {
        registryCenter.persist("/job/config", "yaml");
        server.setAvailable(false);
        assertThrows(RegException.class, () -> registryCenter.persist("/job/config", "changed"));
        assertThrows(RegException.class, () -> registryCenter.persistSequential("/job/seq", "a"));
        registryCenter.remove("/job/config");
        assertThrows(NacosException.class,
                () -> registryCenter.executeInTransaction(Collections.singletonList(TransactionOperation.opAdd("/job/sharding/0/instance", "a"))));
        server.setAvailable(true);
        assertThat(registryCenter.getDirectly("/job/config"), is("yaml"));
        assertFalse(registryCenter.isExisted("/job/sharding/0/instance"));
    }
    
    @Test
    void assertIgnoreMalformedContentWhenReading() {
        registryCenter.persist("/job/config", "yaml");
        String dataId = NacosRegistryCenter.toDataId("/job/config");
        for (String each : MALFORMED_CONTENTS) {
            server.overwrite(dataId, GROUP, each);
            // A registry center which has not read the config yet parses the malformed content from the server.
            NacosRegistryCenter fresh = createRegistryCenter(server.createClient());
            assertNull(fresh.getDirectly("/job/config"));
            assertFalse(fresh.isExisted("/job/config"));
        }
    }
    
    @Test
    void assertIgnoreMalformedContentWhenNotified() {
        registryCenter.persist("/job/config", "yaml");
        String dataId = NacosRegistryCenter.toDataId("/job/config");
        for (String each : MALFORMED_CONTENTS) {
            server.overwriteAndNotify(dataId, GROUP, each);
            assertThat(registryCenter.get("/job/config"), is("yaml"));
        }
    }
    
    @Test
    void assertStopChangingWhenClosedWhileTheServerRejectsChanges() throws Exception {
        registryCenter.persist("/job/config", "yaml");
        server.setRejectingChanges(true);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture<Boolean> future = CompletableFuture.supplyAsync(() -> {
                try {
                    registryCenter.persist("/job/config", "changed");
                    return true;
                } catch (final RegException ex) {
                    return false;
                }
            }, executor);
            Thread.sleep(500L);
            registryCenter.close();
            assertFalse(future.get(5L, TimeUnit.SECONDS));
        } finally {
            server.setRejectingChanges(false);
            executor.shutdownNow();
        }
    }
    
    @Test
    void assertRemoveJobAfterItsNodes() {
        registryCenter.persist("/job/config", "yaml");
        registryCenter.persist("/job/leader/election/instance", "a");
        registryCenter.remove("/job");
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.emptyList()));
        assertFalse(registryCenter.isExisted("/job/config"));
        // A job which has no nodes is not registered again
        assertThat(registryCenter.getChildrenKeys("/job"), is(Collections.emptyList()));
    }
    
    @Test
    void assertNoJobWithoutNodesWhenPersistingAndRemovingConcurrently() throws Exception {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> persisting = CompletableFuture.runAsync(() -> {
                for (int i = 0; i < 30; i++) {
                    registryCenter.persist("/job/config", "yaml" + i);
                }
            }, executor);
            CompletableFuture<Void> removing = CompletableFuture.runAsync(() -> {
                for (int i = 0; i < 30; i++) {
                    other.remove("/job");
                }
            }, executor);
            persisting.get(60L, TimeUnit.SECONDS);
            removing.get(60L, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
        NacosRegistryCenter checker = createRegistryCenter(server.createClient());
        if (checker.getChildrenKeys("/").contains("job")) {
            assertFalse(checker.getChildrenKeys("/job").isEmpty());
        }
    }
    
    @Test
    void assertNoJobWithoutNodesWhenRemovedWhileItIsBeingRegistered() throws NacosException {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        AtomicInteger jobsPublishes = new AtomicInteger();
        AtomicBoolean removedBeforeNodesWritten = new AtomicBoolean();
        Mockito.doAnswer(invocation -> {
            boolean jobs = "elasticjob.jobs".equals(invocation.getArgument(0));
            // The job is removed before the nodes are written, and again between the check of the nodes and the registration of the job.
            if (jobs ? 2 == jobsPublishes.incrementAndGet() : removedBeforeNodesWritten.compareAndSet(false, true)) {
                other.remove("/job");
            }
            return delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        createRegistryCenter(client).persist("/job/config", "yaml");
        NacosRegistryCenter checker = createRegistryCenter(server.createClient());
        assertThat(checker.getChildrenKeys("/"), is(Collections.<String>emptyList()));
        assertThat(checker.getChildrenKeys("/job"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertKeepJobRegisteredWhenItIsPersistedWhileBeingRemoved() throws NacosException {
        registryCenter.persist("/job/config", "yaml");
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        AtomicBoolean persisted = new AtomicBoolean();
        Mockito.doAnswer(invocation -> {
            // The nodes are removed already, and the job is about to be removed.
            if ("elasticjob.jobs".equals(invocation.getArgument(0)) && persisted.compareAndSet(false, true)) {
                registryCenter.persist("/job/config", "changed");
            }
            return delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        createRegistryCenter(client).remove("/job");
        NacosRegistryCenter checker = createRegistryCenter(server.createClient());
        assertThat(checker.get("/job/config"), is("changed"));
        assertThat(checker.getChildrenKeys("/"), is(Collections.singletonList("job")));
    }
    
    @Test
    void assertRegisterRemovedJobAgainWhenItsRemovalIsNotNotifiedYet() throws NacosException {
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        NacosRegistryCenter lagging = createRegistryCenter(client);
        lagging.persist("/job/config", "yaml");
        server.pauseNotifications(delegate);
        // Neither a notification nor a read tells the client that the job has been removed until it changes the list of jobs.
        AtomicBoolean stale = new AtomicBoolean(true);
        Mockito.doAnswer(invocation -> stale.get() && "elasticjob.jobs".equals(invocation.getArgument(0)) ? null
                : delegate.getConfig(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2))).when(client).getConfig(anyString(), anyString(), Mockito.anyLong());
        Mockito.doAnswer(invocation -> {
            if ("elasticjob.jobs".equals(invocation.getArgument(0))) {
                stale.set(false);
            }
            return delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        registryCenter.remove("/job");
        lagging.persist("/job/config", "changed");
        assertThat(createRegistryCenter(server.createClient()).getChildrenKeys("/"), is(Collections.singletonList("job")));
    }
    
    @Test
    void assertNotRegisterRemovedJobWhenComparedValueIsGone() {
        registryCenter.persist("/job/counter", "1");
        registryCenter.remove("/job");
        assertFalse(registryCenter.compareAndSet("/job/counter", "1", "2"));
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertNotRegisterRemovedJobWhenTransactionCheckFails() {
        registryCenter.persist("/job/config", "yaml");
        registryCenter.remove("/job");
        assertThrows(RegException.class, () -> registryCenter.executeInTransaction(
                Arrays.asList(TransactionOperation.opCheckExists("/job/config"), TransactionOperation.opAdd("/job/sharding/0/instance", "a"))));
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertRemoveEphemeralNodeWhenItsJobCannotBeListed() throws NacosException {
        assertRemoveNodeOnCloseWhenItsJobCannotBeListed(each -> each.persistEphemeral("/job/instances/a", ""));
    }
    
    @Test
    void assertRemoveEphemeralSequentialNodeWhenItsJobCannotBeListed() throws NacosException {
        assertRemoveNodeOnCloseWhenItsJobCannotBeListed(each -> each.persistEphemeralSequential("/job/instances/a"));
    }
    
    @Test
    void assertRemoveEphemeralNodeOfComparisonWhenItsJobCannotBeListed() throws NacosException {
        assertRemoveNodeOnCloseWhenItsJobCannotBeListed(each -> each.compareAndSet("/job/instances/a", null, "", true));
    }
    
    // The node is written, and the thread is interrupted while the list of jobs, which is read again after it, cannot be changed.
    private void assertRemoveNodeOnCloseWhenItsJobCannotBeListed(final Consumer<NacosRegistryCenter> write) throws NacosException {
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        AtomicInteger jobsPublishes = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if ("elasticjob.jobs".equals(invocation.getArgument(0)) && 2 == jobsPublishes.incrementAndGet()) {
                Thread.currentThread().interrupt();
                return false;
            }
            return delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        NacosRegistryCenter writer = createRegistryCenter(client);
        try {
            assertThrows(RegException.class, () -> write.accept(writer));
        } finally {
            Thread.interrupted();
        }
        assertThat(registryCenter.getChildrenKeys("/job/instances").size(), is(1));
        writer.close();
        assertThat(createRegistryCenter(server.createClient()).getChildrenKeys("/job/instances"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertKeepJobRegisteredWhenRemovalReadsOutdatedNodes() throws NacosException {
        registryCenter.persist("/job/config", "yaml");
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        String jobDataId = NacosRegistryCenter.toDataId("/job");
        AtomicBoolean persisted = new AtomicBoolean();
        AtomicBoolean outdated = new AtomicBoolean();
        String[] removed = new String[1];
        Mockito.doAnswer(invocation -> outdated.get() && jobDataId.equals(invocation.getArgument(0)) && outdated.compareAndSet(true, false) ? removed[0]
                : delegate.getConfig(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2))).when(client).getConfig(anyString(), anyString(), Mockito.anyLong());
        Mockito.doAnswer(invocation -> {
            // The server already returns the new list of jobs, but still the nodes from before the job was persisted again.
            if ("elasticjob.jobs".equals(invocation.getArgument(0)) && persisted.compareAndSet(false, true)) {
                removed[0] = delegate.getConfig(jobDataId, GROUP, 1000L);
                server.pauseNotifications(delegate);
                registryCenter.persist("/job/config", "changed");
                outdated.set(true);
            }
            return delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        createRegistryCenter(client).remove("/job");
        assertThat(createRegistryCenter(server.createClient()).getChildrenKeys("/"), is(Collections.singletonList("job")));
    }
    
    @Test
    void assertNotListRemovedJobWhenItsWriterReadsOutdatedNodes() throws NacosException {
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        String jobDataId = NacosRegistryCenter.toDataId("/job");
        AtomicInteger jobsPublishes = new AtomicInteger();
        AtomicBoolean outdated = new AtomicBoolean();
        String[] written = new String[1];
        Mockito.doAnswer(invocation -> jobDataId.equals(invocation.getArgument(0)) && outdated.compareAndSet(true, false) ? written[0]
                : delegate.getConfig(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2))).when(client).getConfig(anyString(), anyString(), Mockito.anyLong());
        Mockito.doAnswer(invocation -> {
            // The job is removed before it is listed, and the writer still reads its nodes.
            if ("elasticjob.jobs".equals(invocation.getArgument(0)) && 2 == jobsPublishes.incrementAndGet()) {
                written[0] = delegate.getConfig(jobDataId, GROUP, 1000L);
                server.pauseNotifications(delegate);
                registryCenter.remove("/job");
                outdated.set(true);
            }
            return delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        createRegistryCenter(client).persist("/job/config", "yaml");
        assertThat(createRegistryCenter(server.createClient()).getChildrenKeys("/"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertNotListRemovedJobWhenTransactionCheckFailsOnOutdatedNodes() throws Exception {
        registryCenter.persist("/job/config", "yaml");
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        NacosRegistryCenter lagging = createRegistryCenter(client);
        lagging.addCacheData("/job");
        server.pauseNotifications(delegate);
        String jobDataId = NacosRegistryCenter.toDataId("/job");
        String outdated = delegate.getConfig(jobDataId, GROUP, 1000L);
        Mockito.doAnswer(invocation -> jobDataId.equals(invocation.getArgument(0)) ? outdated
                : delegate.getConfig(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2))).when(client).getConfig(anyString(), anyString(), Mockito.anyLong());
        registryCenter.remove("/job");
        assertThrows(RegException.class, () -> lagging.executeInTransaction(
                Arrays.asList(TransactionOperation.opCheckExists("/job/missing"), TransactionOperation.opAdd("/job/sharding/0/instance", "a"))));
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertNotCreateConfigWhenTransactionCheckFailsForUnknownJob() {
        assertThrows(RegException.class, () -> registryCenter.executeInTransaction(
                Arrays.asList(TransactionOperation.opCheckExists("/job/config"), TransactionOperation.opAdd("/job/sharding/0/instance", "a"))));
        assertNull(server.read(NacosRegistryCenter.toDataId("/job"), GROUP));
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertNotRestoreConfigWhichIsDeletedBeforeItsJobIsListed() throws NacosException {
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        String jobDataId = NacosRegistryCenter.toDataId("/job");
        AtomicInteger jobsPublishes = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            // The config is deleted before the list of jobs is changed, which has to be tried again.
            if ("elasticjob.jobs".equals(invocation.getArgument(0)) && 2 == jobsPublishes.incrementAndGet()) {
                delegate.removeConfig(jobDataId, GROUP);
                return false;
            }
            return delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        createRegistryCenter(client).persist("/job/config", "yaml");
        assertNull(server.read(jobDataId, GROUP));
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertNotListRemovedJobWhenWriteFails() throws NacosException {
        registryCenter.persist("/job/config", "yaml");
        registryCenter.remove("/job");
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        String jobDataId = NacosRegistryCenter.toDataId("/job");
        AtomicBoolean failed = new AtomicBoolean();
        Mockito.doAnswer(invocation -> {
            // Only the write of the node fails.
            if (jobDataId.equals(invocation.getArgument(0)) && failed.compareAndSet(false, true)) {
                Thread.currentThread().interrupt();
                return false;
            }
            return delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        NacosRegistryCenter writer = createRegistryCenter(client);
        try {
            assertThrows(RegException.class, () -> writer.persist("/job/config", "changed"));
        } finally {
            Thread.interrupted();
        }
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertNotListRemovedJobWhenWriteOfOutdatedNodesFails() throws NacosException {
        registryCenter.persist("/job/config", "yaml");
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        NacosRegistryCenter writer = createRegistryCenter(client);
        writer.addCacheData("/job");
        server.pauseNotifications(delegate);
        registryCenter.remove("/job");
        String jobDataId = NacosRegistryCenter.toDataId("/job");
        AtomicBoolean failed = new AtomicBoolean();
        Mockito.doAnswer(invocation -> {
            // The write which is based on the removed nodes fails, before it is applied to newer content.
            if (jobDataId.equals(invocation.getArgument(0)) && failed.compareAndSet(false, true)) {
                Thread.currentThread().interrupt();
                return false;
            }
            return delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        try {
            assertThrows(RegException.class, () -> writer.persist("/job/config", "changed"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertKeepJobListedWhenItsContentIsEvictedWhileBeingWritten() throws NacosException {
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        NacosRegistryCenter writer = createRegistryCenter(client);
        String jobDataId = NacosRegistryCenter.toDataId("/job");
        Mockito.doAnswer(invocation -> {
            boolean result = delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
            if (jobDataId.equals(invocation.getArgument(0))) {
                writer.evictCacheData("/job");
                // The server does not answer reads with the new config yet.
                Mockito.doReturn(null).when(client).getConfig(Mockito.eq(jobDataId), anyString(), Mockito.anyLong());
            }
            return result;
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        writer.persist("/job/config", "yaml");
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.singletonList("job")));
    }
    
    @Test
    void assertExecuteInTransaction() throws Exception {
        registryCenter.persist("/job/leader/sharding/necessary", "");
        registryCenter.executeInTransaction(Arrays.asList(TransactionOperation.opCheckExists("/"), TransactionOperation.opAdd("/job/sharding/0/instance", "a"),
                TransactionOperation.opUpdate("/job/sharding/1/instance", "b"), TransactionOperation.opDelete("/job/leader/sharding/necessary")));
        assertThat(registryCenter.get("/job/sharding/0/instance"), is("a"));
        assertThat(registryCenter.get("/job/sharding/1/instance"), is("b"));
        assertFalse(registryCenter.isExisted("/job/leader/sharding/necessary"));
        assertThat(registryCenter.getChildrenKeys("/"), is(Collections.singletonList("job")));
    }
    
    @Test
    void assertExecuteNothingOfTransactionWhoseCheckFails() {
        assertThrows(RegException.class, () -> registryCenter.executeInTransaction(
                Arrays.asList(TransactionOperation.opAdd("/job/sharding/0/instance", "a"), TransactionOperation.opCheckExists("/job/missing"))));
        assertFalse(registryCenter.isExisted("/job/sharding/0/instance"));
    }
    
    @Test
    void assertFinishChangeWhenTheDocumentIsEvictedMeanwhile() throws NacosException {
        ConfigService delegate = server.createClient();
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(delegate));
        NacosRegistryCenter writer = createRegistryCenter(client);
        writer.addCacheData("/job");
        server.pauseNotifications(client);
        AtomicBoolean evicted = new AtomicBoolean();
        Mockito.doAnswer(invocation -> {
            if (invocation.<String>getArgument(0).startsWith("elasticjob.job.") && evicted.compareAndSet(false, true)) {
                // Another client writes first, then the job is shut down on this instance.
                registryCenter.persist("/job/other", "");
                writer.evictCacheData("/job");
            }
            return delegate.publishConfigCas(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
        }).when(client).publishConfigCas(anyString(), anyString(), anyString(), anyString());
        writer.persist("/job/mine", "");
        assertTrue(registryCenter.isExisted("/job/mine"));
    }
    
    @Test
    void assertExecuteTransactionWhoseCheckedNodeIsNotNotifiedYet() throws Exception {
        ConfigService client = server.createClient();
        NacosRegistryCenter lagging = createRegistryCenter(client);
        lagging.persist("/job", "");
        server.pauseNotifications(client);
        registryCenter.persist("/job/created", "");
        lagging.executeInTransaction(Arrays.asList(TransactionOperation.opCheckExists("/job/created"), TransactionOperation.opAdd("/job/mine", "")));
        assertTrue(registryCenter.isExisted("/job/mine"));
    }
    
    @Test
    void assertWatch() {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        List<String> events = new LinkedList<>();
        registryCenter.watch("/job", createRecordingListener(events), Runnable::run);
        other.persist("/job/config", "a");
        other.persist("/job/config", "a");
        other.update("/job/config", "b");
        other.persist("/other-job/config", "c");
        other.remove("/job/config");
        assertThat(events, is(Arrays.asList("ADDED /job/config=a", "UPDATED /job/config=a", "UPDATED /job/config=b", "DELETED /job/config=b")));
        events.clear();
        registryCenter.removeDataListeners("/job");
        other.persist("/job/config", "d");
        assertThat(events, is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertReportNodeCreatedAgainWhenChangesAreMerged() {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        other.persist("/job/trigger/1", "");
        List<String> events = new LinkedList<>();
        registryCenter.watch("/job", createRecordingListener(events), Runnable::run);
        server.pauseNotifications(configService);
        other.remove("/job/trigger/1");
        other.persist("/job/trigger/1", "");
        server.resumeNotifications(configService);
        assertThat(events, is(Arrays.asList("DELETED /job/trigger/1=", "ADDED /job/trigger/1=")));
    }
    
    private DataChangedEventListener createRecordingListener(final List<String> events) {
        return event -> events.add(event.getType() + " " + event.getKey() + "=" + event.getValue());
    }
    
    @Test
    void assertCacheData() {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        other.persist("/job/config", "a");
        registryCenter.addCacheData("/job");
        other.persist("/job/config", "b");
        assertThat(registryCenter.get("/job/config"), is("b"));
        other.persist("/job/flag", "");
        assertThat(registryCenter.get("/job/flag"), is(""));
        int listeners = server.countListeners();
        registryCenter.evictCacheData("/job");
        assertThat(server.countListeners(), is(listeners - 1));
    }
    
    @Test
    void assertReadNothingAfterClose() {
        registryCenter.persist("/job/config", "yaml");
        registryCenter.close();
        assertNull(registryCenter.get("/job/config"));
        assertNull(registryCenter.getDirectly("/job/config"));
        assertFalse(registryCenter.isExisted("/job/config"));
        assertThat(registryCenter.getChildrenKeys("/job"), is(Collections.<String>emptyList()));
    }
    
    @Test
    void assertPersistNonAsciiKeys() {
        NacosRegistryCenter other = createRegistryCenter(server.createClient());
        registryCenter.persist("/job/中文", "a");
        registryCenter.persist("/中文 job/config", "yaml");
        assertThat(other.get("/job/中文"), is("a"));
        assertThat(other.getChildrenKeys("/job"), is(Collections.singletonList("中文")));
        assertThat(other.get("/中文 job/config"), is("yaml"));
        assertThat(other.getNumChildren("/"), is(2));
    }
    
    @Test
    void assertShutDownConfigServiceWhenClosed() throws NacosException {
        ConfigService client = Mockito.mock(ConfigService.class, AdditionalAnswers.delegatesTo(server.createClient()));
        NacosRegistryCenter writer = createRegistryCenter(client);
        writer.persist("/job/config", "yaml");
        writer.close();
        Mockito.verify(client).shutDown();
    }
    
    @Test
    void assertExecuteInLeader() {
        AtomicBoolean executed = new AtomicBoolean();
        registryCenter.executeInLeader("/job/leader/latch", () -> executed.set(true));
        assertTrue(executed.get());
    }
    
    @Test
    void assertGetRegistryCenterTime() {
        assertTrue(registryCenter.getRegistryCenterTime("/job") <= System.currentTimeMillis());
    }
}
