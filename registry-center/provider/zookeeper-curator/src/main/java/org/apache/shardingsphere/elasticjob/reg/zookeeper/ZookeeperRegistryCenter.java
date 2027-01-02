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

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.curator.RetryPolicy;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.CuratorFrameworkFactory;
import org.apache.curator.framework.api.ACLProvider;
import org.apache.curator.framework.api.transaction.CuratorOp;
import org.apache.curator.framework.api.transaction.TransactionOp;
import org.apache.curator.framework.imps.CuratorFrameworkState;
import org.apache.curator.framework.recipes.cache.ChildData;
import org.apache.curator.framework.recipes.cache.CuratorCache;
import org.apache.curator.framework.recipes.cache.CuratorCacheListener;
import org.apache.curator.framework.recipes.leader.LeaderLatch;
import org.apache.curator.framework.state.ConnectionState;
import org.apache.curator.framework.state.ConnectionStateListener;
import org.apache.curator.retry.ExponentialBackoffRetry;
import org.apache.curator.utils.CloseableUtils;
import org.apache.curator.utils.ZKPaths;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.exception.RegExceptionHandler;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;
import org.apache.zookeeper.CreateMode;
import org.apache.zookeeper.KeeperException;
import org.apache.zookeeper.Watcher;
import org.apache.zookeeper.ZooDefs;
import org.apache.zookeeper.data.ACL;
import org.apache.zookeeper.data.Stat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Registry center of ZooKeeper.
 */
@Slf4j
public final class ZookeeperRegistryCenter implements CoordinatorRegistryCenter {
    
    /**
     * Max attempts to write a node, a write is attempted again if another client has created or removed the node since it was checked.
     */
    private static final int MAX_WRITE_ATTEMPTS = 10;
    
    private static final int MAX_REPLACED_VERSIONS = 16;
    
    private static final long LEADER_LATCH_CHECK_MILLISECONDS = 100L;
    
    // The time for which Curator sleeps before it looks again whether it is connected, to send a request which it holds back while it is not.
    private static final long CURATOR_QUEUE_SLEEP_MILLISECONDS = 1000L;
    
    // Added to the longest sleep of Curator, before the removal of a server watch is made again.
    private static final long WATCH_REMOVAL_REPEAT_MARGIN_MILLISECONDS = 1000L;
    
    /**
     * The part of the session timeout after which the session of an interrupted connection counts as lost. The client finds its connection interrupted once it has not
     * heard from the server for two thirds of the session timeout at the latest, and the server expires the session once it has not heard from the client for the whole
     * of it, so a quarter of it after the interruption is before the server can expire the session, unless its responses arrive more than a twelfth of the timeout late.
     */
    private static final int SESSION_LOSS_REPORT_DIVISOR = 4;
    
    @Getter(AccessLevel.PROTECTED)
    private final ZookeeperConfiguration zkConfig;
    
    private final ThreadLocal<Boolean> resendRefused = new ThreadLocal<>();
    
    private final Map<String, CuratorCache> caches = new ConcurrentHashMap<>();
    
    /**
     * Caches which only serve the watches of the paths which have no cache, so that such a watch is in effect even before its path exists.
     */
    private final Map<String, CuratorCache> watchCaches = new ConcurrentHashMap<>();
    
    // Held while a cache is started or a server watch is removed, so that a removal cannot reach the server after the watch of a newer cache of the same path.
    private final Object serverWatchLock = new Object();
    
    // The paths whose server watch was removed since the last reconnection, with the last request to remove it. They are removed again after the next reconnection,
    // as Curator may send the request which adds the watch after the first removal.
    private final Map<String, Object> pendingWatchRemovals = new ConcurrentHashMap<>();
    
    /**
     * Data listener list.
     */
    private final Map<String, List<CuratorCacheListener>> dataListeners = new ConcurrentHashMap<>();
    
    /**
     * Connections state listener list.
     */
    private final Map<String, List<ConnectionStateListener>> connStateListeners = new ConcurrentHashMap<>();
    
    // The removals which have failed as the connection is lost, with the value which the node is expected to hold, or empty for any value.
    private final Map<String, Optional<String>> failedRemovals = new ConcurrentHashMap<>();
    
    private final ScheduledExecutorService sessionLossReporter = Executors.newSingleThreadScheduledExecutor(
            new ThreadFactoryBuilder().setDaemon(true).setNameFormat("elasticjob-zookeeper-session-loss-%d").build());
    
    @Getter
    private CuratorFramework client;
    
    public ZookeeperRegistryCenter(final ZookeeperConfiguration zkConfig) {
        this.zkConfig = zkConfig;
    }
    
    // The requests of a thread which refuses it are not sent again after a connection loss.
    private RetryPolicy createRetryPolicy() {
        RetryPolicy result = new ExponentialBackoffRetry(zkConfig.getBaseSleepTimeMilliseconds(), zkConfig.getMaxRetries(), zkConfig.getMaxSleepTimeMilliseconds());
        return (retryCount, elapsedTimeMilliseconds, sleeper) -> !Boolean.TRUE.equals(resendRefused.get()) && result.allowRetry(retryCount, elapsedTimeMilliseconds, sleeper);
    }
    
    @Override
    public void init() {
        log.debug("Elastic job: zookeeper registry center init, server lists is: {}.", zkConfig.getServerLists());
        CuratorFrameworkFactory.Builder builder = CuratorFrameworkFactory.builder()
                .connectString(zkConfig.getServerLists())
                .retryPolicy(createRetryPolicy())
                .ensembleTracker(zkConfig.isEnsembleTracker())
                .namespace(zkConfig.getNamespace());
        if (0 != zkConfig.getSessionTimeoutMilliseconds()) {
            builder.sessionTimeoutMs(zkConfig.getSessionTimeoutMilliseconds());
        }
        if (0 != zkConfig.getConnectionTimeoutMilliseconds()) {
            builder.connectionTimeoutMs(zkConfig.getConnectionTimeoutMilliseconds());
        }
        if (!Strings.isNullOrEmpty(zkConfig.getDigest())) {
            builder.authorization("digest", zkConfig.getDigest().getBytes(StandardCharsets.UTF_8))
                    .aclProvider(new ACLProvider() {
                        
                        @Override
                        public List<ACL> getDefaultAcl() {
                            return ZooDefs.Ids.CREATOR_ALL_ACL;
                        }
                        
                        @Override
                        public List<ACL> getAclForPath(final String path) {
                            return ZooDefs.Ids.CREATOR_ALL_ACL;
                        }
                    });
        }
        client = builder.build();
        // Added first, so that the failed removals are made before the listeners of the jobs write their nodes again.
        client.getConnectionStateListenable().addListener((curatorFramework, newState) -> {
            if (ConnectionState.RECONNECTED == newState) {
                retryFailedRemovals();
                pendingWatchRemovals.keySet().forEach(each -> removeServerWatchesAndRepeat(each, true));
            }
        });
        client.start();
        try {
            // The retries may add up to nothing, so init waits for at least the connection timeout.
            long maxWaitMilliseconds = Math.max((long) zkConfig.getMaxSleepTimeMilliseconds() * zkConfig.getMaxRetries(), client.getZookeeperClient().getConnectionTimeoutMs());
            if (!client.blockUntilConnected((int) Math.min(maxWaitMilliseconds, Integer.MAX_VALUE), TimeUnit.MILLISECONDS)) {
                client.close();
                throw new KeeperException.OperationTimeoutException();
            }
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
        }
    }
    
    @Override
    public void close() {
        dataListeners.keySet().forEach(this::removeDataListeners);
        connStateListeners.keySet().forEach(this::removeConnStateListener);
        sessionLossReporter.shutdownNow();
        for (Entry<String, CuratorCache> each : caches.entrySet()) {
            each.getValue().close();
        }
        caches.clear();
        watchCaches.values().forEach(CuratorCache::close);
        watchCaches.clear();
        waitForCacheClose();
        CloseableUtils.closeQuietly(client);
    }
    
    /*
     * Curator removes the watches of a closed cache asynchronously, so a fixed pause is kept until CURATOR-157 is resolved.
     */
    private void waitForCacheClose() {
        try {
            Thread.sleep(500L);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
    
    @Override
    public String get(final String key) {
        if (isClientClosed()) {
            return null;
        }
        CuratorCache cache = findCuratorCache(key);
        if (null == cache) {
            return getDirectly(key);
        }
        Optional<ChildData> resultInCache = cache.get(key);
        return resultInCache.map(optional -> null == optional.getData() ? null : new String(optional.getData(), StandardCharsets.UTF_8)).orElseGet(() -> getDirectly(key));
    }
    
    private CuratorCache findCuratorCache(final String key) {
        for (Entry<String, CuratorCache> entry : caches.entrySet()) {
            if (key.startsWith(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }
    
    private boolean isClientClosed() {
        return null == client || client.getState() != CuratorFrameworkState.STARTED;
    }
    
    @Override
    public String getDirectly(final String key) {
        if (isClientClosed()) {
            return null;
        }
        try {
            return new String(client.getData().forPath(key), StandardCharsets.UTF_8);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            if (isClientClosed()) {
                return null;
            }
            RegExceptionHandler.handleException(ex);
            return null;
        }
    }
    
    @Override
    public List<String> getChildrenKeys(final String key) {
        if (isClientClosed()) {
            return Collections.emptyList();
        }
        try {
            List<String> result = client.getChildren().forPath(key);
            result.sort(Comparator.reverseOrder());
            return result;
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            if (isClientClosed()) {
                return Collections.emptyList();
            }
            RegExceptionHandler.handleException(ex);
            return Collections.emptyList();
        }
    }
    
    @Override
    public int getNumChildren(final String key) {
        if (isClientClosed()) {
            return 0;
        }
        try {
            Stat stat = client.checkExists().forPath(key);
            if (null != stat) {
                return stat.getNumChildren();
            }
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            if (isClientClosed()) {
                return 0;
            }
            RegExceptionHandler.handleException(ex);
        }
        return 0;
    }
    
    @Override
    public boolean isExisted(final String key) {
        if (isClientClosed()) {
            return false;
        }
        try {
            return null != client.checkExists().forPath(key);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            if (isClientClosed()) {
                return false;
            }
            RegExceptionHandler.handleException(ex);
            return false;
        }
    }
    
    /**
     * Persist the node, which is created if it does not exist.
     *
     * <p>After this method returns, the node holds the value, unless the connection to ZooKeeper is lost or the thread is interrupted, which are ignored.
     * If another client creates or removes the node meanwhile, the node is updated or created instead.
     * If other clients keep doing so, the method fails with a {@link RegException}, rather than returning without having written the value.</p>
     *
     * <p>If a parent of the node is removed by another client while the node is being created, nothing is written and no exception is thrown.</p>
     *
     * @param key key
     * @param value value
     */
    @Override
    public void persist(final String key, final String value) {
        try {
            byte[] data = value.getBytes(StandardCharsets.UTF_8);
            boolean existed = isExisted(key);
            for (int i = 0; i < MAX_WRITE_ATTEMPTS; i++) {
                if (existed ? updateNode(key, data) : createNode(key, data, CreateMode.PERSISTENT)) {
                    return;
                }
                // The node has been created or removed by another client since it was checked, so the other operation applies.
                existed = !existed;
            }
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
            return;
        }
        throw createWriteFailedException(key);
    }
    
    @Override
    public void update(final String key, final String value) {
        try {
            updateNode(key, value.getBytes(StandardCharsets.UTF_8));
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
        }
    }
    
    /**
     * Persist the ephemeral node, which is replaced if it exists.
     *
     * <p>After this method returns, the node holds the value and belongs to the session of this registry center,
     * unless the connection to ZooKeeper is lost or the thread is interrupted, which are ignored.
     * An existing ephemeral node is deleted and created again in one transaction, whichever session it belongs to, for example that of an instance which has crashed
     * and whose session has not expired yet, so no reader finds the node absent while it is replaced. An existing persistent node is removed with its children first.
     * It does not matter if that session expires meanwhile and the node is gone by itself.
     * If another client creates or removes the node before this registry center writes it, the write is tried again.
     * If other clients keep doing so, the method fails with a {@link RegException}, rather than returning without the node.</p>
     *
     * <p>If a parent of the node is removed by another client while the node is being created, nothing is written and no exception is thrown.
     * The removal wins, because creating the parents again would bring back what has just been removed, for example a job.</p>
     *
     * @param key key
     * @param value value
     */
    @Override
    public void persistEphemeral(final String key, final String value) {
        failedRemovals.remove(key);
        try {
            byte[] data = value.getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < MAX_WRITE_ATTEMPTS; i++) {
                if (writeEphemeralNode(key, data)) {
                    return;
                }
                // The node has been created or removed by another client since it was checked.
            }
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
            return;
        }
        throw createWriteFailedException(key);
    }
    
    private boolean writeEphemeralNode(final String key, final byte[] data) throws Exception {
        Stat stat = client.checkExists().forPath(key);
        if (null != stat && 0L != stat.getEphemeralOwner()) {
            log.debug("Elastic job: ephemeral node `{}` exists, replace it.", key);
            return replaceEphemeralNode(key, data, stat.getVersion());
        }
        if (null != stat) {
            removeNode(key);
        }
        return createNode(key, data, CreateMode.EPHEMERAL);
    }
    
    // Deleted and created again rather than written over, as that would leave the node with the session which created it. An ephemeral node has no children.
    // A removal which compares the version of the replaced node is not to remove the new one, so the new one is written until its version differs.
    private boolean replaceEphemeralNode(final String key, final byte[] data, final int replacedVersion) throws Exception {
        try {
            TransactionOp transactionOp = client.transactionOp();
            List<CuratorOp> operations = new ArrayList<>();
            operations.add(transactionOp.delete().forPath(key));
            operations.add(transactionOp.create().withMode(CreateMode.EPHEMERAL).forPath(key, new byte[0]));
            // Versions start over after a few replacements, so that the number of writes stays small. Only the last one holds the value, as ZooKeeper limits the size
            // of a transaction.
            for (int i = 0; i < replacedVersion % MAX_REPLACED_VERSIONS; i++) {
                operations.add(transactionOp.setData().forPath(key, new byte[0]));
            }
            operations.add(transactionOp.setData().forPath(key, data));
            client.transaction().forOperations(operations);
            return true;
        } catch (final KeeperException.NoNodeException ignore) {
            return false;
        }
    }
    
    private boolean createNode(final String key, final byte[] data, final CreateMode createMode) throws Exception {
        try {
            client.create().creatingParentsIfNeeded().withMode(createMode).forPath(key, data);
            return true;
        } catch (final KeeperException.NodeExistsException ignore) {
            return false;
        }
    }
    
    private boolean updateNode(final String key, final byte[] data) throws Exception {
        try {
            TransactionOp transactionOp = client.transactionOp();
            client.transaction().forOperations(transactionOp.check().forPath(key), transactionOp.setData().forPath(key, data));
            return true;
        } catch (final KeeperException.NoNodeException ignore) {
            return false;
        }
    }
    
    private void removeNode(final String key) throws Exception {
        try {
            client.delete().deletingChildrenIfNeeded().forPath(key);
        } catch (final KeeperException.NoNodeException ignore) {
            // The node is gone already, for example because the session it belonged to has expired.
        }
    }
    
    private RegException createWriteFailedException(final String key) {
        return new RegException(new IllegalStateException(String.format("Cannot write node `%s`, other clients keep changing it, gave up after %d attempts.", key, MAX_WRITE_ATTEMPTS)));
    }
    
    @Override
    public String persistSequential(final String key, final String value) {
        try {
            return client.create().creatingParentsIfNeeded().withMode(CreateMode.PERSISTENT_SEQUENTIAL).forPath(key, value.getBytes(StandardCharsets.UTF_8));
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
        }
        return null;
    }
    
    @Override
    public void persistEphemeralSequential(final String key) {
        try {
            client.create().creatingParentsIfNeeded().withMode(CreateMode.EPHEMERAL_SEQUENTIAL).forPath(key);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
        }
    }
    
    @Override
    public boolean compareAndSet(final String key, final String expectedValue, final String value, final boolean ephemeral) {
        if (isClientClosed()) {
            return false;
        }
        failedRemovals.remove(key);
        try {
            Stat stat = new Stat();
            byte[] current = readData(key, stat);
            if (null == current) {
                if (null != expectedValue) {
                    return false;
                }
                client.create().creatingParentsIfNeeded().withMode(ephemeral ? CreateMode.EPHEMERAL : CreateMode.PERSISTENT).forPath(key, value.getBytes(StandardCharsets.UTF_8));
                return true;
            }
            if (!Objects.equals(expectedValue, new String(current, StandardCharsets.UTF_8))) {
                return false;
            }
            // The version makes the write fail if the node has changed since it was read.
            client.setData().withVersion(stat.getVersion()).forPath(key, value.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (final KeeperException.NodeExistsException | KeeperException.NoNodeException | KeeperException.BadVersionException ex) {
            // The node has been created, removed or changed by another client since it was read.
            return false;
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            if (isClientClosed()) {
                return false;
            }
            RegExceptionHandler.handleException(ex);
            return false;
        }
    }
    
    // The data of the key with its stat, or null if the key does not exist.
    private byte[] readData(final String key, final Stat stat) throws Exception {
        try {
            return client.getData().storingStatIn(stat).forPath(key);
        } catch (final KeeperException.NoNodeException ex) {
            return null;
        }
    }
    
    @Override
    public void remove(final String key) {
        if (isClientClosed()) {
            return;
        }
        try {
            client.delete().deletingChildrenIfNeeded().forPath(key);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            if (isClientClosed()) {
                return;
            }
            retryOnReconnection(key, null, ex);
            RegExceptionHandler.handleException(ex);
        }
    }
    
    // An ephemeral node whose removal is lost with the connection would stay as long as the session, which the application may keep using, so the removal is made again.
    private void retryOnReconnection(final String key, final String expectedValue, final Exception cause) {
        if (cause instanceof KeeperException.ConnectionLossException || cause instanceof KeeperException.OperationTimeoutException) {
            failedRemovals.put(key, Optional.ofNullable(expectedValue));
        }
    }
    
    // Only the ephemeral nodes of the current session are removed, so a node which another instance has created meanwhile is kept.
    private void retryFailedRemovals() {
        for (Entry<String, Optional<String>> each : failedRemovals.entrySet()) {
            try {
                Stat stat = new Stat();
                byte[] data = readData(each.getKey(), stat);
                if (null != data && client.getZookeeperClient().getZooKeeper().getSessionId() == stat.getEphemeralOwner()
                        && each.getValue().map(optional -> optional.equals(new String(data, StandardCharsets.UTF_8))).orElse(true)) {
                    deleteWithoutResending(each.getKey(), stat.getVersion());
                }
                failedRemovals.remove(each.getKey(), each.getValue());
                // CHECKSTYLE:OFF
            } catch (final Exception ex) {
                // CHECKSTYLE:ON
                log.debug("Elastic job: failed to remove `{}`, try again after the next reconnection.", each.getKey(), ex);
            }
        }
    }
    
    /*
     * ZooKeeper has no compare-and-delete on the data, so the value is read with the version of the node, and the node is deleted only if that version is still current. Any write to the node changes
     * its version, so a write made after the read is not removed. A node which is deleted and created again in between may reach the same version, so the caller removes the nodes of another client
     * only under a lock, see FailoverService.
     */
    @Override
    public boolean removeIfEquals(final String key, final String expectedValue) {
        if (isClientClosed()) {
            return false;
        }
        try {
            // ZooKeeper compares the version of the node only. So a removal is not sent again after a connection loss, as the node may have been created again
            // meanwhile, but the value is read again first.
            for (int i = 1;; i++) {
                Stat stat = new Stat();
                byte[] data = client.getData().storingStatIn(stat).forPath(key);
                if (null == data || !expectedValue.equals(new String(data, StandardCharsets.UTF_8))) {
                    return false;
                }
                try {
                    deleteWithoutResending(key, stat.getVersion());
                    return true;
                } catch (final KeeperException.ConnectionLossException | KeeperException.OperationTimeoutException | KeeperException.SessionExpiredException ex) {
                    if (MAX_WRITE_ATTEMPTS <= i) {
                        throw ex;
                    }
                }
            }
        } catch (final KeeperException.NoNodeException | KeeperException.BadVersionException ignored) {
            return false;
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            if (isClientClosed()) {
                return false;
            }
            retryOnReconnection(key, expectedValue, ex);
            RegExceptionHandler.handleException(ex);
            return false;
        }
    }
    
    private void deleteWithoutResending(final String key, final int version) throws Exception {
        resendRefused.set(true);
        try {
            client.delete().withVersion(version).forPath(key);
        } finally {
            resendRefused.remove();
        }
    }
    
    @Override
    public long getRegistryCenterTime(final String key) {
        long result = 0L;
        try {
            persist(key, "");
            result = client.checkExists().forPath(key).getMtime();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
        }
        Preconditions.checkState(0L != result, "Cannot get registry center time.");
        return result;
    }
    
    @Override
    public void addConnectionStateChangedEventListener(final String key,
                                                       final ConnectionStateChangedEventListener listener) {
        ConnectionStateListener connStateListener = new SessionLossReportingListener(listener);
        client.getConnectionStateListenable().addListener(connStateListener);
        connStateListeners.computeIfAbsent(key, k -> new LinkedList<>()).add(connStateListener);
    }
    
    @Override
    public void executeInTransaction(final List<TransactionOperation> transactionOperations) throws Exception {
        client.transaction().forOperations(toCuratorOps(transactionOperations));
    }
    
    private List<CuratorOp> toCuratorOps(final List<TransactionOperation> transactionOperations) {
        List<CuratorOp> result = new ArrayList<>(transactionOperations.size());
        TransactionOp transactionOp = client.transactionOp();
        for (TransactionOperation each : transactionOperations) {
            result.add(toCuratorOp(each, transactionOp));
        }
        return result;
    }
    
    private CuratorOp toCuratorOp(final TransactionOperation each, final TransactionOp transactionOp) {
        try {
            switch (each.getType()) {
                case CHECK_EXISTS:
                    return transactionOp.check().forPath(each.getKey());
                case ADD:
                    return transactionOp.create().forPath(each.getKey(), each.getValue().getBytes(StandardCharsets.UTF_8));
                case UPDATE:
                    return transactionOp.setData().forPath(each.getKey(), each.getValue().getBytes(StandardCharsets.UTF_8));
                case DELETE:
                    return transactionOp.delete().forPath(each.getKey());
                default:
                    throw new UnsupportedOperationException(each.toString());
            }
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            throw new RegException(ex);
        }
    }
    
    @Override
    public void addCacheData(final String cachePath) {
        synchronized (serverWatchLock) {
            CuratorCache cache = CuratorCache.build(client, cachePath);
            try {
                cache.start();
                // CHECKSTYLE:OFF
            } catch (final Exception ex) {
                // CHECKSTYLE:ON
                RegExceptionHandler.handleException(ex);
            }
            pendingWatchRemovals.remove(cachePath);
            CuratorCache previous = caches.put(cachePath + "/", cache);
            // A cache of the same path which is replaced is closed, otherwise its watches keep running.
            if (null != previous) {
                previous.close();
            }
        }
    }
    
    @Override
    public void evictCacheData(final String cachePath) {
        CuratorCache cache = caches.remove(cachePath + "/");
        if (null != cache) {
            cache.close();
            removeServerWatchesAndRepeat(cachePath, false);
        }
    }
    
    // Curator holds back the request which adds a watch while it is not connected, and sends it once it is connected again, even if the cache is closed by then.
    // The removal is therefore made again once Curator has had the time to send it, now for a connection which was just regained, and after the next reconnection for one which is lost.
    private void removeServerWatchesAndRepeat(final String path, final boolean afterReconnection) {
        removeServerWatches(path, false);
        long delayMillis = Math.max(zkConfig.getMaxSleepTimeMilliseconds(), CURATOR_QUEUE_SLEEP_MILLISECONDS) + WATCH_REMOVAL_REPEAT_MARGIN_MILLISECONDS;
        try {
            sessionLossReporter.schedule(() -> removeServerWatches(path, afterReconnection), delayMillis, TimeUnit.MILLISECONDS);
        } catch (final RejectedExecutionException ex) {
            log.debug("Elastic job: the registry center is closed, the watch of `{}` is not removed again.", path, ex);
        }
    }
    
    // Closing a cache only removes its watcher in the client, so the server is asked to drop its watch unless another cache still watches the path.
    private void removeServerWatches(final String path, final boolean last) {
        synchronized (serverWatchLock) {
            if (isClientClosed() || caches.containsKey(path + "/") || watchCaches.containsKey(path + "/")) {
                return;
            }
            Object removal = new Object();
            pendingWatchRemovals.put(path, removal);
            try {
                // Curator is bypassed, as it sends a request again after a connection loss, when a newer cache may watch the path.
                // The request is asynchronous, so that shutting a job down does not wait for a registry center which is unreachable.
                client.getZookeeperClient().getZooKeeper().removeAllWatches(ZKPaths.fixForNamespace(client.getNamespace(), path), Watcher.WatcherType.Any, false,
                        (resultCode, ignoredPath, ignoredContext) -> {
                            // Without a watch of its own, the client may answer NOWATCHER for a request which is lost with the connection.
                            boolean noWatch = KeeperException.Code.NOWATCHER.intValue() == resultCode && client.getZookeeperClient().isConnected();
                            if (last && (KeeperException.Code.OK.intValue() == resultCode || noWatch)) {
                                pendingWatchRemovals.remove(path, removal);
                            }
                        }, null);
                // CHECKSTYLE:OFF
            } catch (final Exception ex) {
                // CHECKSTYLE:ON
                log.debug("Elastic job: failed to remove the watch of `{}`, try again after the next reconnection.", path, ex);
            }
        }
    }
    
    @Override
    public void executeInLeader(final String key, final LeaderExecutionCallback callback) {
        executeInLeader(key, callback, () -> false);
    }
    
    @Override
    public void executeInLeader(final String key, final LeaderExecutionCallback callback, final BooleanSupplier giveUp) {
        try (LeaderLatch latch = new LeaderLatch(client, key)) {
            latch.start();
            if (awaitLeadership(latch, giveUp)) {
                callback.execute();
            }
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleException(ex);
        }
    }
    
    // Closing the client does not end the wait for a latch, so the client is checked while the latch is waited for.
    private boolean awaitLeadership(final LeaderLatch latch, final BooleanSupplier giveUp) throws InterruptedException {
        while (!latch.await(LEADER_LATCH_CHECK_MILLISECONDS, TimeUnit.MILLISECONDS)) {
            if (giveUp.getAsBoolean()) {
                return false;
            }
            Preconditions.checkState(!isClientClosed(), "The registry center is closed.");
        }
        return true;
    }
    
    @Override
    public void watch(final String key, final DataChangedEventListener listener, final Executor executor) {
        CuratorCache cache = findOrStartWatchCache(key);
        CuratorCacheListener cacheListener = (curatorType, oldData, newData) -> {
            if (null == newData && null == oldData) {
                return;
            }
            Type type = getTypeFromCuratorType(curatorType);
            String path = Type.DELETED == type ? oldData.getPath() : newData.getPath();
            if (path.isEmpty() || Type.IGNORED == type) {
                return;
            }
            byte[] data = Type.DELETED == type ? oldData.getData() : newData.getData();
            listener.onChange(new DataChangedEvent(type, path, null == data ? "" : new String(data, StandardCharsets.UTF_8)));
        };
        if (executor != null) {
            cache.listenable().addListener(cacheListener, executor);
        } else {
            cache.listenable().addListener(cacheListener);
        }
        dataListeners.computeIfAbsent(key, k -> new LinkedList<>()).add(cacheListener);
    }
    
    private CuratorCache findOrStartWatchCache(final String key) {
        CuratorCache result = caches.get(key + "/");
        if (null != result) {
            return result;
        }
        synchronized (serverWatchLock) {
            return watchCaches.computeIfAbsent(key + "/", ignored -> {
                CuratorCache watchCache = CuratorCache.build(client, key);
                watchCache.start();
                pendingWatchRemovals.remove(key);
                return watchCache;
            });
        }
    }
    
    @Override
    public void removeDataListeners(final String key) {
        final CuratorCache cache = caches.get(key + "/");
        List<CuratorCacheListener> cacheListenerList = dataListeners.remove(key);
        if (null != cache && null != cacheListenerList) {
            cacheListenerList.forEach(listener -> cache.listenable().removeListener(listener));
        }
        // The cache of a watch which has no cache of its own is closed with its listeners, as it serves nothing else.
        CuratorCache watchCache = watchCaches.remove(key + "/");
        if (null != watchCache) {
            watchCache.close();
            removeServerWatchesAndRepeat(key, false);
        }
    }
    
    @Override
    public void removeConnStateListener(final String key) {
        final List<ConnectionStateListener> listenerList = connStateListeners.remove(key);
        if (Objects.isNull(listenerList)) {
            return;
        }
        listenerList.forEach(listener -> {
            client.getConnectionStateListenable().removeListener(listener);
            if (listener instanceof SessionLossReportingListener) {
                ((SessionLossReportingListener) listener).stop();
            }
        });
    }
    
    private Type getTypeFromCuratorType(final CuratorCacheListener.Type curatorType) {
        switch (curatorType) {
            case NODE_CREATED:
                return Type.ADDED;
            case NODE_DELETED:
                return Type.DELETED;
            case NODE_CHANGED:
                return Type.UPDATED;
            default:
                return Type.IGNORED;
        }
    }
    
    private void handleException(final Exception ex) {
        if (ex instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        } else {
            throw new RegException(ex);
        }
    }
    
    // Forwards the connection states of Curator, and reports the session as lost before it can expire, which Curator only does once the whole session timeout has passed.
    // The states are forwarded one at a time, so a report cannot come after the reconnection which makes it wrong.
    @RequiredArgsConstructor
    private final class SessionLossReportingListener implements ConnectionStateListener {
        
        private final ConnectionStateChangedEventListener listener;
        
        private long stateChanges;
        
        @Override
        public synchronized void stateChanged(final CuratorFramework curatorClient, final ConnectionState newState) {
            stateChanges++;
            State state;
            switch (newState) {
                case CONNECTED:
                    state = State.CONNECTED;
                    break;
                case LOST:
                    state = State.LOST;
                    break;
                case SUSPENDED:
                    state = State.UNAVAILABLE;
                    scheduleSessionLossReport(curatorClient.getZookeeperClient().getLastNegotiatedSessionTimeoutMs() / SESSION_LOSS_REPORT_DIVISOR);
                    break;
                case RECONNECTED:
                    state = State.RECONNECTED;
                    break;
                case READ_ONLY:
                default:
                    throw new IllegalStateException("Illegal registry center connection state: " + newState);
            }
            listener.onStateChanged(ZookeeperRegistryCenter.this, state);
        }
        
        private void scheduleSessionLossReport(final long delayMillis) {
            long expectedStateChanges = stateChanges;
            sessionLossReporter.schedule(() -> reportSessionLoss(expectedStateChanges), delayMillis, TimeUnit.MILLISECONDS);
        }
        
        private synchronized void reportSessionLoss(final long expectedStateChanges) {
            if (expectedStateChanges == stateChanges) {
                listener.onStateChanged(ZookeeperRegistryCenter.this, State.LOST);
            }
        }
        
        private synchronized void stop() {
            stateChanges++;
        }
    }
}
