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
import io.etcd.jetcd.KeyValue;
import io.etcd.jetcd.options.LeaseOption;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThanOrEqualTo;

/**
 * Integration test of {@link EtcdRegistryCenter} against a real etcd.
 *
 * <p>
 * It is skipped if there is no Docker, or Docker does not run Linux containers, for example on the Windows and macOS runners of GitHub Actions.
 * </p>
 */
@EnabledIf("isLinuxContainerAvailable")
class EtcdRegistryCenterIntegrationTest {
    
    private static final int CLIENT_PORT = 2379;
    
    private static final long SESSION_TIMEOUT_MILLISECONDS = 4000L;
    
    private static GenericContainer<?> etcdContainer;
    
    private final List<EtcdRegistryCenter> registryCenters = new ArrayList<>();
    
    static boolean isLinuxContainerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable() && "linux".equalsIgnoreCase(DockerClientFactory.instance().getInfo().getOsType());
    }
    
    @BeforeAll
    static void startEtcd() {
        etcdContainer = new GenericContainer<>(DockerImageName.parse("quay.io/coreos/etcd:v3.5.18"))
                .withExposedPorts(CLIENT_PORT)
                .withCommand("etcd", "--advertise-client-urls", "http://0.0.0.0:2379", "--listen-client-urls", "http://0.0.0.0:2379")
                .waitingFor(Wait.forLogMessage(".*ready to serve client requests.*", 1));
        etcdContainer.start();
    }
    
    @AfterAll
    static void stopEtcd() {
        if (null != etcdContainer) {
            etcdContainer.stop();
        }
    }
    
    @AfterEach
    void tearDown() {
        registryCenters.forEach(EtcdRegistryCenter::close);
        registryCenters.clear();
    }
    
    private static String getServerLists() {
        return "http://127.0.0.1:" + etcdContainer.getMappedPort(CLIENT_PORT);
    }
    
    private EtcdRegistryCenter newRegistryCenter(final long sessionTimeoutMilliseconds) {
        return newRegistryCenter(getServerLists(), sessionTimeoutMilliseconds);
    }
    
    private EtcdRegistryCenter newRegistryCenter(final String serverLists, final long sessionTimeoutMilliseconds) {
        EtcdConfiguration config = new EtcdConfiguration(serverLists, "elasticjob-etcd-integration-test");
        config.setSessionTimeoutMilliseconds(sessionTimeoutMilliseconds);
        config.setConnectionTimeoutMilliseconds(2000L);
        EtcdRegistryCenter result = new EtcdRegistryCenter(config);
        result.init();
        registryCenters.add(result);
        return result;
    }
    
    @Test
    void assertGetRegistryCenterTimeInMilliseconds() {
        EtcdRegistryCenter registryCenter = newRegistryCenter(SESSION_TIMEOUT_MILLISECONDS);
        long before = System.currentTimeMillis();
        long actual = registryCenter.getRegistryCenterTime("/timeJob/systemTime/current");
        assertThat(actual, greaterThanOrEqualTo(before));
        assertThat(actual, lessThanOrEqualTo(System.currentTimeMillis()));
    }
    
    @Test
    void assertEphemeralNodesOutliveSessionTimeout() {
        EtcdRegistryCenter registryCenter = newRegistryCenter(SESSION_TIMEOUT_MILLISECONDS);
        registryCenter.persistEphemeral("/outlive/ephemeral", "value");
        registryCenter.persistEphemeralSequential("/outlive/sequential-");
        Awaitility.await().during(3L * SESSION_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS).atMost(5L * SESSION_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS)
                .pollInterval(500L, TimeUnit.MILLISECONDS)
                .until(() -> "value".equals(registryCenter.getDirectly("/outlive/ephemeral")) && 2 == registryCenter.getNumChildren("/outlive"));
    }
    
    @Test
    void assertSessionSurvivesSilentMember() throws Exception {
        int port = etcdContainer.getMappedPort(CLIENT_PORT);
        try (EtcdTcpProxy first = new EtcdTcpProxy(port); EtcdTcpProxy second = new EtcdTcpProxy(port)) {
            // Force the lease stream through the first endpoint. Both paths reach the same key space.
            second.dropConnections();
            EtcdRegistryCenter registryCenter = newRegistryCenter(first.getServerLists() + "," + second.getServerLists(), 10000L);
            EtcdRegistryCenter observer = newRegistryCenter(30000L);
            RecordingListener listener = new RecordingListener();
            registryCenter.addConnectionStateChangedEventListener("/silent", listener);
            String key = "/silent/instance";
            registryCenter.persistEphemeral(key, "value");
            final long leaseId = leaseIdOf(observer, key);
            // Observe a renewal on the first connection before making the second one available.
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> remainingSeconds(observer.getClient(), leaseId) <= 8L);
            Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> remainingSeconds(observer.getClient(), leaseId) > 8L);
            second.allowConnections();
            first.stallConnections();
            // The original key must outlive its TTL without a new session or a re-registration.
            Awaitility.await().during(12L, TimeUnit.SECONDS).atMost(20L, TimeUnit.SECONDS).pollInterval(500L, TimeUnit.MILLISECONDS)
                    .until(() -> "value".equals(observer.getDirectly(key)));
            assertThat(leaseIdOf(observer, key), is(leaseId));
            assertThat(listener.getStates().isEmpty(), is(true));
            registryCenter.persist("/silent/config", "updated");
            assertThat(registryCenter.getDirectly("/silent/config"), is("updated"));
        }
    }
    
    @Test
    void assertEphemeralNodesDisappearAfterSessionTimeoutIfRegistryCenterIsNotClosed() {
        EtcdRegistryCenter registryCenter = newRegistryCenter(SESSION_TIMEOUT_MILLISECONDS);
        EtcdRegistryCenter observer = newRegistryCenter(60000L);
        registryCenter.persistEphemeral("/crash/ephemeral", "value");
        crash(registryCenter);
        assertThat(observer.getDirectly("/crash/ephemeral"), is("value"));
        Awaitility.await().atMost(3L * SESSION_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS).pollInterval(200L, TimeUnit.MILLISECONDS)
                .until(() -> null == observer.getDirectly("/crash/ephemeral"));
    }
    
    private void crash(final EtcdRegistryCenter registryCenter) {
        // A crashed process neither renews nor revokes its leases. Stop the session first, because it revokes a lease whose keep alive fails,
        // and closing the client fails the keep alive while a request can still be sent.
        Object session = ReflectionUtils.getFieldValue(registryCenter, "session");
        ((ExecutorService) ReflectionUtils.getFieldValue(session, "executor")).shutdownNow();
        registryCenter.getClient().close();
    }
    
    @Test
    void assertWatchTellsUpdatedNodesFromAddedOnes() {
        EtcdRegistryCenter registryCenter = newRegistryCenter(60000L);
        List<DataChangedEvent> events = new CopyOnWriteArrayList<>();
        registryCenter.watch("/watch", events::add, null);
        // The watch is created asynchronously, so write until it reports something.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).pollInterval(100L, TimeUnit.MILLISECONDS).until(() -> {
            registryCenter.persist("/watch/probe", "value");
            return !events.isEmpty();
        });
        registryCenter.persist("/watch/node", "");
        registryCenter.persist("/watch/node", "value");
        registryCenter.update("/watch/node", "changed");
        registryCenter.remove("/watch/node");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertThat(
                events.stream().filter(each -> each.getKey().endsWith("/watch/node")).map(DataChangedEvent::getType).collect(Collectors.toList()),
                is(Arrays.asList(Type.ADDED, Type.UPDATED, Type.UPDATED, Type.DELETED))));
        // The deletion carries the value which the key had, as with the other registry centers.
        assertThat(events.stream().filter(each -> Type.DELETED == each.getType()).map(DataChangedEvent::getValue).collect(Collectors.toList()), is(Collections.singletonList("changed")));
    }
    
    @Test
    void assertWatchTellsRecreatedNodesAsAdded() {
        EtcdRegistryCenter registryCenter = newRegistryCenter(60000L);
        final List<DataChangedEvent> events = watchAfterItIsEstablished(registryCenter, "/recreate");
        registryCenter.persist("/recreate/node", "first");
        registryCenter.persist("/recreate/node", "second");
        registryCenter.remove("/recreate/node");
        registryCenter.persist("/recreate/node", "third");
        registryCenter.update("/recreate/node", "fourth");
        assertTypesOf(events, "/recreate/node", Arrays.asList(Type.ADDED, Type.UPDATED, Type.DELETED, Type.ADDED, Type.UPDATED));
    }
    
    @Test
    void assertWatchTellsEphemeralNodesWrittenAgainAfterSessionRecoveryAsAdded() throws Exception {
        EtcdRegistryCenter registryCenter = newRegistryCenter(SESSION_TIMEOUT_MILLISECONDS);
        EtcdRegistryCenter observer = newRegistryCenter(60000L);
        final List<DataChangedEvent> events = watchAfterItIsEstablished(observer, "/restore");
        RecordingListener listener = new RecordingListener();
        registryCenter.addConnectionStateChangedEventListener("/restore", listener);
        registryCenter.persistEphemeral("/restore/node", "before");
        revokeLeaseOf(registryCenter, "/restore/node");
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> Arrays.asList(State.LOST, State.RECONNECTED).equals(listener.getStates()));
        registryCenter.persistEphemeral("/restore/node", "after");
        registryCenter.persistEphemeral("/restore/node", "again");
        assertTypesOf(events, "/restore/node", Arrays.asList(Type.ADDED, Type.DELETED, Type.ADDED, Type.UPDATED));
    }
    
    private List<DataChangedEvent> watchAfterItIsEstablished(final EtcdRegistryCenter registryCenter, final String prefix) {
        List<DataChangedEvent> result = new CopyOnWriteArrayList<>();
        registryCenter.watch(prefix, result::add, null);
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).pollInterval(100L, TimeUnit.MILLISECONDS).until(() -> {
            registryCenter.persist(prefix + "/probe", "value");
            return !result.isEmpty();
        });
        return result;
    }
    
    private void assertTypesOf(final List<DataChangedEvent> events, final String key, final List<Type> expected) {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).untilAsserted(() -> assertThat(
                events.stream().filter(each -> each.getKey().equals(key)).map(DataChangedEvent::getType).collect(Collectors.toList()), is(expected)));
    }
    
    @Test
    void assertCloseRemovesEphemeralNodesImmediately() {
        EtcdRegistryCenter registryCenter = newRegistryCenter(60000L);
        registryCenter.persist("/close/persistent", "value");
        registryCenter.persistEphemeral("/close/ephemeral", "value");
        registryCenter.persistEphemeralSequential("/close/sequential-");
        EtcdRegistryCenter observer = newRegistryCenter(60000L);
        assertThat(observer.getNumChildren("/close"), is(3));
        registryCenter.close();
        assertThat(observer.getDirectly("/close/ephemeral"), is(nullValue()));
        assertThat(observer.getChildrenKeys("/close"), is(Arrays.asList("persistent")));
        assertThat(observer.getDirectly("/close/persistent"), is("value"));
    }
    
    @Test
    void assertSessionIsRecoveredAfterLeaseIsRevoked() throws Exception {
        EtcdRegistryCenter registryCenter = newRegistryCenter(SESSION_TIMEOUT_MILLISECONDS);
        RecordingListener listener = new RecordingListener();
        registryCenter.addConnectionStateChangedEventListener("/recover", listener);
        registryCenter.persistEphemeral("/recover/ephemeral", "before");
        revokeLeaseOf(registryCenter, "/recover/ephemeral");
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> Arrays.asList(State.LOST, State.RECONNECTED).equals(listener.getStates()));
        assertThat(registryCenter.getDirectly("/recover/ephemeral"), is(nullValue()));
        registryCenter.persistEphemeral("/recover/ephemeral", "after");
        Awaitility.await().during(SESSION_TIMEOUT_MILLISECONDS + 1500L, TimeUnit.MILLISECONDS).atMost(3L * SESSION_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS)
                .pollInterval(500L, TimeUnit.MILLISECONDS).until(() -> "after".equals(registryCenter.getDirectly("/recover/ephemeral")));
        assertThat(listener.getStates(), is(Arrays.asList(State.LOST, State.RECONNECTED)));
    }
    
    @Test
    void assertRevokedLeaseIsDetectedBeforeNextKeepAlive() throws Exception {
        // The lease is renewed only every 10 seconds with this session timeout
        EtcdRegistryCenter registryCenter = newRegistryCenter(30000L);
        RecordingListener listener = new RecordingListener();
        registryCenter.addConnectionStateChangedEventListener("/revoke", listener);
        registryCenter.persistEphemeral("/revoke/ephemeral", "before");
        // Let the first renewal of the lease pass
        Awaitility.await().pollDelay(2L, TimeUnit.SECONDS).until(() -> true);
        revokeLeaseOf(registryCenter, "/revoke/ephemeral");
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> Arrays.asList(State.LOST, State.RECONNECTED).equals(listener.getStates()));
    }
    
    @Test
    void assertSessionIsRecoveredAfterEtcdIsUnreachableLongerThanSessionTimeout() {
        EtcdRegistryCenter registryCenter = newRegistryCenter(SESSION_TIMEOUT_MILLISECONDS);
        RecordingListener listener = new RecordingListener();
        registryCenter.addConnectionStateChangedEventListener("/partition", listener);
        registryCenter.persistEphemeral("/partition/ephemeral", "before");
        String containerId = etcdContainer.getContainerId();
        etcdContainer.getDockerClient().pauseContainerCmd(containerId).exec();
        try {
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> listener.getStates().contains(State.LOST));
            // LOST is reported before the lease can expire, so wait until it has expired
            sleep(SESSION_TIMEOUT_MILLISECONDS);
            assertThat(listener.getStates(), is(Arrays.asList(State.LOST)));
        } finally {
            etcdContainer.getDockerClient().unpauseContainerCmd(containerId).exec();
        }
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> Arrays.asList(State.LOST, State.RECONNECTED).equals(listener.getStates()));
        assertThat(registryCenter.getDirectly("/partition/ephemeral"), is(nullValue()));
        registryCenter.persistEphemeral("/partition/ephemeral", "after");
        assertThat(registryCenter.getDirectly("/partition/ephemeral"), is("after"));
    }
    
    @Test
    void assertSessionIsReportedLostBeforeItsLeaseExpires() throws Exception {
        // The lease is renewed every 4 seconds, and is reported lost 9 seconds after the last renewal, which leaves 3 seconds until it expires
        long sessionTimeoutMilliseconds = 12000L;
        try (
                EtcdTcpProxy proxy = new EtcdTcpProxy(etcdContainer.getMappedPort(CLIENT_PORT));
                Client otherClient = Client.builder().endpoints(getServerLists()).build()) {
            EtcdRegistryCenter registryCenter = newRegistryCenter(proxy.getServerLists(), sessionTimeoutMilliseconds);
            EtcdRegistryCenter other = newRegistryCenter(sessionTimeoutMilliseconds);
            registryCenter.persistEphemeral("/early/ephemeral", "before");
            long leaseId = leaseIdOf(registryCenter, "/early/ephemeral");
            List<String> valuesWhenLost = new CopyOnWriteArrayList<>();
            List<Long> remainingSecondsWhenLost = new CopyOnWriteArrayList<>();
            RecordingListener listener = new RecordingListener();
            registryCenter.addConnectionStateChangedEventListener("/early", (ConnectionStateChangedEventListener) (center, state) -> {
                if (State.LOST == state) {
                    remainingSecondsWhenLost.add(remainingSeconds(otherClient, leaseId));
                    valuesWhenLost.add(String.valueOf(other.getDirectly("/early/ephemeral")));
                }
                listener.onStateChanged(center, state);
            });
            // jetcd gives up on a lease whose first renewal is not answered within 10 seconds, which would report the loss by itself, so a renewal is awaited first.
            sleep(5000L);
            proxy.dropConnections();
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> listener.getStates().contains(State.LOST));
            assertThat(remainingSecondsWhenLost.get(0), greaterThan(0L));
            assertThat(valuesWhenLost, is(Collections.singletonList("before")));
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> null == other.getDirectly("/early/ephemeral"));
            proxy.allowConnections();
            Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> Arrays.asList(State.LOST, State.RECONNECTED).equals(listener.getStates()));
        }
    }
    
    @Test
    void assertLeaderLockIsHeldWhileCallbackOutlivesLeaseTtl() throws Exception {
        EtcdRegistryCenter first = newRegistryCenter(SESSION_TIMEOUT_MILLISECONDS);
        EtcdRegistryCenter second = newRegistryCenter(SESSION_TIMEOUT_MILLISECONDS);
        AtomicBoolean firstRunning = new AtomicBoolean();
        AtomicBoolean overlapped = new AtomicBoolean();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CompletableFuture<Void> firstTask = CompletableFuture.runAsync(() -> first.executeInLeader("/leader/latch", () -> {
            firstRunning.set(true);
            firstStarted.countDown();
            sleep(2L * SESSION_TIMEOUT_MILLISECONDS);
            firstRunning.set(false);
        }));
        assertThat(firstStarted.await(10L, TimeUnit.SECONDS), is(true));
        CompletableFuture<Void> secondTask = CompletableFuture.runAsync(() -> second.executeInLeader("/leader/latch", () -> overlapped.set(firstRunning.get())));
        firstTask.get(30L, TimeUnit.SECONDS);
        secondTask.get(30L, TimeUnit.SECONDS);
        assertThat(overlapped.get(), is(false));
    }
    
    @Test
    void assertThreadsOfOneRegistryCenterExcludeEachOtherInLeader() throws Exception {
        EtcdRegistryCenter registryCenter = newRegistryCenter(SESSION_TIMEOUT_MILLISECONDS);
        AtomicBoolean running = new AtomicBoolean();
        AtomicBoolean overlapped = new AtomicBoolean();
        CountDownLatch started = new CountDownLatch(1);
        CompletableFuture<Void> firstTask = CompletableFuture.runAsync(() -> registryCenter.executeInLeader("/leader/threads", () -> {
            running.set(true);
            started.countDown();
            sleep(1000L);
            running.set(false);
        }));
        assertThat(started.await(10L, TimeUnit.SECONDS), is(true));
        CompletableFuture<Void> secondTask = CompletableFuture.runAsync(() -> registryCenter.executeInLeader("/leader/threads", () -> overlapped.set(running.get())));
        firstTask.get(30L, TimeUnit.SECONDS);
        secondTask.get(30L, TimeUnit.SECONDS);
        assertThat(overlapped.get(), is(false));
    }
    
    private void revokeLeaseOf(final EtcdRegistryCenter registryCenter, final String key) throws Exception {
        long leaseId = leaseIdOf(registryCenter, key);
        try (Client otherClient = Client.builder().endpoints(getServerLists()).build()) {
            otherClient.getLeaseClient().revoke(leaseId).get(10L, TimeUnit.SECONDS);
        }
    }
    
    private long leaseIdOf(final EtcdRegistryCenter registryCenter, final String key) throws Exception {
        List<KeyValue> keyValues = registryCenter.getClient().getKVClient().get(ByteSequence.from(key, StandardCharsets.UTF_8)).get().getKvs();
        assertThat(keyValues.size(), is(1));
        long result = keyValues.get(0).getLease();
        assertThat(result != 0L, is(true));
        return result;
    }
    
    private static long remainingSeconds(final Client client, final long leaseId) {
        try {
            return client.getLeaseClient().timeToLive(leaseId, LeaseOption.DEFAULT).get(5L, TimeUnit.SECONDS).getTTL();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            throw new IllegalStateException(ex);
        }
    }
    
    private static void sleep(final long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
    
    private static final class RecordingListener implements ConnectionStateChangedEventListener {
        
        private final List<State> states = new CopyOnWriteArrayList<>();
        
        @Override
        public void onStateChanged(final CoordinatorRegistryCenter registryCenter, final State newState) {
            states.add(newState);
        }
        
        List<State> getStates() {
            return new ArrayList<>(states);
        }
    }
}
