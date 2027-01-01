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

import com.google.common.base.CharMatcher;
import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import io.etcd.jetcd.ByteSequence;
import io.etcd.jetcd.Client;
import io.etcd.jetcd.ClientBuilder;
import io.etcd.jetcd.KV;
import io.etcd.jetcd.KeyValue;
import io.etcd.jetcd.Lease;
import io.etcd.jetcd.Lock;
import io.etcd.jetcd.Watch;
import io.etcd.jetcd.Watch.Watcher;
import io.etcd.jetcd.kv.GetResponse;
import io.etcd.jetcd.kv.TxnResponse;
import io.etcd.jetcd.lock.LockResponse;
import io.etcd.jetcd.op.Cmp;
import io.etcd.jetcd.op.CmpTarget;
import io.etcd.jetcd.op.Op;
import io.etcd.jetcd.options.DeleteOption;
import io.etcd.jetcd.options.GetOption;
import io.etcd.jetcd.options.PutOption;
import io.etcd.jetcd.options.WatchOption;
import io.etcd.jetcd.support.CloseableClient;
import io.etcd.jetcd.watch.WatchEvent;
import io.etcd.jetcd.watch.WatchResponse;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.exception.RegExceptionHandler;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Registry center of etcd.
 *
 * <p>
 * The registry center holds a session lease, which is kept alive until the registry center is closed.
 * Ephemeral keys are attached to the session lease, so they live as long as the session, like the ephemeral nodes of a ZooKeeper session:
 * they are removed immediately when the registry center is closed, and after the session timeout when the process dies or cannot reach etcd.
 * </p>
 *
 * <p>
 * If the session lease is lost, for example because etcd is unreachable for longer than the session timeout,
 * the connection state listeners are notified of {@link State#LOST}, then of {@link State#RECONNECTED} once a new session lease is granted.
 * {@link State#LOST} is notified already once the lease has not been kept alive for three quarters of its TTL, which is before it can expire unless the
 * responses of the renewals are delayed by more than a quarter of the TTL minus the interval of this check, which is at most a second,
 * followed by {@link State#RECONNECTED} if it is kept alive again.
 * The ephemeral keys of the lost session are removed, so they have to be persisted again after {@link State#RECONNECTED}.
 * An interruption which the session lease survives is not notified, and {@link State#CONNECTED} is never notified.
 * </p>
 */
@Slf4j
public final class EtcdRegistryCenter implements CoordinatorRegistryCenter {
    
    private static final long LOCK_CHECK_MILLISECONDS = 100L;
    
    private static final int CACHE_LOCK_STRIPE_COUNT = 64;
    
    @Getter(AccessLevel.PROTECTED)
    private final EtcdConfiguration etcdConfig;
    
    private final Map<String, ByteSequence> cache = new ConcurrentHashMap<>();
    
    private final Map<String, EtcdCacheWatchListener> cacheWatches = new ConcurrentHashMap<>();
    
    private final Object[] cacheLocks = new Object[CACHE_LOCK_STRIPE_COUNT];
    
    private final EtcdDataWatches dataWatches = new EtcdDataWatches();
    
    private final Map<String, List<ConnectionStateChangedEventListener>> connStateListeners = new ConcurrentHashMap<>();
    
    private final Set<Long> lockLeaseIds = ConcurrentHashMap.newKeySet();
    
    @Getter
    private Client client;
    
    private KV kvClient;
    
    private Lease leaseClient;
    
    private Lock lockClient;
    
    private EtcdSession session;
    
    // The requests of locks which are being waited for.
    private final Set<CompletableFuture<LockResponse>> pendingLocks = ConcurrentHashMap.newKeySet();
    
    private volatile boolean closed;
    
    private EtcdDeadlineInterceptor deadlineInterceptor;
    
    public EtcdRegistryCenter(final EtcdConfiguration etcdConfig) {
        this.etcdConfig = etcdConfig;
        Arrays.setAll(cacheLocks, ignored -> new Object());
    }
    
    @Override
    public void init() {
        log.debug("Elastic job: etcd registry center init, server lists is: {}.", etcdConfig.getServerLists());
        Preconditions.checkArgument(etcdConfig.getSessionTimeoutMilliseconds() > 0L, "Session timeout milliseconds of etcd registry center must be positive.");
        deadlineInterceptor = new EtcdDeadlineInterceptor(etcdConfig.getConnectionTimeoutMilliseconds());
        try {
            String[] endpoints = etcdConfig.getServerLists().split(",");
            ClientBuilder builder = Client.builder()
                    .endpoints(endpoints)
                    .connectTimeout(Duration.ofMillis(etcdConfig.getConnectionTimeoutMilliseconds()))
                    .interceptor(deadlineInterceptor)
                    // The client retries requests on this executor. Its own one is shut down when the client is closed,
                    // so a request which is waiting for a retry then would never complete. The idle threads of this one end by themselves.
                    .executorService(Executors.newCachedThreadPool(new ThreadFactoryBuilder().setNameFormat("ElasticJob-Etcd-Client-%d").setDaemon(true).build()));
            if (endpoints.length > 1) {
                // Detect silent transports, including ones used only by watches. gRPC clamps the ping interval to at least ten seconds,
                // so a short lease also needs to move to another member before the transport times out.
                builder.loadBalancerPolicy(EtcdLoadBalancerProvider.POLICY)
                        .keepaliveTime(EtcdLoadBalancerProvider.KEEP_ALIVE_TIME).keepaliveTimeout(EtcdLoadBalancerProvider.KEEP_ALIVE_TIMEOUT)
                        .interceptor(new EtcdKeepAliveInterceptor(getLeaseTtlSeconds()));
            }
            if (!Strings.isNullOrEmpty(etcdConfig.getUsername()) && !Strings.isNullOrEmpty(etcdConfig.getPassword())) {
                builder.user(ByteSequence.from(etcdConfig.getUsername(), StandardCharsets.UTF_8));
                builder.password(ByteSequence.from(etcdConfig.getPassword(), StandardCharsets.UTF_8));
            }
            if (!Strings.isNullOrEmpty(etcdConfig.getAuthority())) {
                builder.authority(etcdConfig.getAuthority());
            }
            String keyPrefix = toKeyPrefix(etcdConfig.getNamespace());
            if (!keyPrefix.isEmpty()) {
                // The client adds the prefix to the keys of all requests, including the ones of locks and watches, and removes it from the keys of the responses.
                builder.namespace(ByteSequence.from(keyPrefix, StandardCharsets.UTF_8));
            }
            if (isTlsRequired()) {
                // Without an SSL context the client connects in clear text, whatever the scheme of the server lists is.
                builder.sslContext(context -> {
                });
            }
            client = builder.build();
            kvClient = client.getKVClient();
            leaseClient = client.getLeaseClient();
            lockClient = client.getLockClient();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
        }
        startSession();
        closed = false;
    }
    
    // The keys start with a slash, so /tenant/job/config is the key /job/config of the namespace tenant.
    private static String toKeyPrefix(final String namespace) {
        String result = CharMatcher.is('/').trimFrom(Strings.nullToEmpty(namespace));
        return result.isEmpty() ? "" : "/" + result;
    }
    
    private boolean isTlsRequired() {
        return etcdConfig.isSsl() || Arrays.stream(etcdConfig.getServerLists().split(",")).anyMatch(each -> each.trim().toLowerCase(Locale.ROOT).startsWith("https://"));
    }
    
    private void startSession() {
        EtcdSession newSession = new EtcdSession(leaseClient, getLeaseTtlSeconds(), etcdConfig.getConnectionTimeoutMilliseconds(), this::fireConnectionStateChanged);
        try {
            newSession.start();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            newSession.close();
            if (null != client) {
                client.close();
            }
            throw ex;
        }
        session = newSession;
    }
    
    @Override
    public void close() {
        List<EtcdCacheWatchListener> cacheWatchListeners;
        synchronized (cacheWatches) {
            closed = true;
            cacheWatchListeners = new ArrayList<>(cacheWatches.values());
            cacheWatches.clear();
        }
        cacheWatchListeners.forEach(EtcdCacheWatchListener::close);
        cache.clear();
        dataWatches.close();
        if (null != session) {
            session.close();
        }
        // The client does not complete the request of a lock which is waiting when it is closed, so release the waiting threads.
        pendingLocks.forEach(each -> each.cancel(false));
        for (Long leaseId : lockLeaseIds) {
            revokeLease(leaseClient, leaseId, etcdConfig.getConnectionTimeoutMilliseconds());
        }
        lockLeaseIds.clear();
        if (null != deadlineInterceptor) {
            deadlineInterceptor.close();
        }
        if (client != null) {
            client.close();
        }
    }
    
    static void revokeLease(final Lease leaseClient, final long leaseId, final long timeoutMilliseconds) {
        try {
            leaseClient.revoke(leaseId).get(timeoutMilliseconds, TimeUnit.MILLISECONDS);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (isLeaseNotFound(ex)) {
                log.debug("Elastic job: etcd lease {} already expired, skip revoking.", leaseId);
            } else {
                log.warn("Failed to revoke lease: {}", leaseId, ex);
            }
        }
    }
    
    static boolean isLeaseNotFound(final Throwable ex) {
        Throwable cause = ex;
        while (null != cause) {
            if (cause instanceof StatusRuntimeException && Status.Code.NOT_FOUND == ((StatusRuntimeException) cause).getStatus().getCode()) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }
    
    @Override
    public String get(final String key) {
        ByteSequence cachedValue = cache.get(key);
        if (cachedValue != null) {
            return cachedValue.toString(StandardCharsets.UTF_8);
        }
        return getDirectly(key);
    }
    
    @Override
    public String getDirectly(final String key) {
        try {
            GetResponse response = kvClient.get(toByteSequence(key)).get();
            if (response.getKvs().isEmpty()) {
                return null;
            }
            return response.getKvs().get(0).getValue().toString(StandardCharsets.UTF_8);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
            return null;
        }
    }
    
    @Override
    public List<String> getChildrenKeys(final String key) {
        try {
            String prefix = key.endsWith("/") ? key : key + "/";
            GetOption option = GetOption.newBuilder()
                    .withPrefix(toByteSequence(prefix))
                    .withSortField(GetOption.SortTarget.KEY)
                    .withSortOrder(GetOption.SortOrder.DESCEND)
                    .build();
            GetResponse response = kvClient.get(toByteSequence(prefix), option).get();
            Set<String> result = ConcurrentHashMap.newKeySet();
            for (KeyValue kv : response.getKvs()) {
                String childKey = kv.getKey().toString(StandardCharsets.UTF_8);
                if (!childKey.startsWith(prefix)) {
                    continue;
                }
                String relativeKey = childKey.substring(prefix.length());
                if (relativeKey.isEmpty()) {
                    continue;
                }
                int slashIndex = relativeKey.indexOf('/');
                String immediateChild = -1 == slashIndex ? relativeKey : relativeKey.substring(0, slashIndex);
                if (!immediateChild.isEmpty()) {
                    result.add(immediateChild);
                }
            }
            List<String> sortedResult = new ArrayList<>(result);
            sortedResult.sort(Comparator.reverseOrder());
            return sortedResult;
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
            return Collections.emptyList();
        }
    }
    
    @Override
    public int getNumChildren(final String key) {
        return getChildrenKeys(key).size();
    }
    
    @Override
    public boolean isExisted(final String key) {
        if ("/".equals(key) || "".equals(key)) {
            return true;
        }
        try {
            GetResponse response = kvClient.get(toByteSequence(key)).get();
            return !response.getKvs().isEmpty();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
            return false;
        }
    }
    
    @Override
    public void persist(final String key, final String value) {
        try {
            kvClient.put(toByteSequence(key), toByteSequence(value)).get();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
        }
    }
    
    @Override
    public void update(final String key, final String value) {
        try {
            kvClient.put(toByteSequence(key), toByteSequence(value)).get();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
        }
    }
    
    @Override
    public void persistEphemeral(final String key, final String value) {
        try {
            kvClient.put(toByteSequence(key), toByteSequence(value), PutOption.newBuilder().withLeaseId(session.getLeaseId()).build()).get();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
        }
    }
    
    @Override
    public String persistSequential(final String key, final String value) {
        try {
            return createSequentialKey(key, value, PutOption.DEFAULT);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
            return null;
        }
    }
    
    @Override
    public void persistEphemeralSequential(final String key) {
        try {
            createSequentialKey(key, "", PutOption.newBuilder().withLeaseId(session.getLeaseId()).build());
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
        }
    }
    
    // The number of a key is greater than the revision of etcd before the key is created, and the creation increases the revision at least to that number.
    // So a key which is created after another one has a greater number, whichever instance creates it, also after a restart or the removal of the other one.
    private String createSequentialKey(final String key, final String value, final PutOption putOption) throws InterruptedException, ExecutionException {
        long number = kvClient.get(toByteSequence(key), GetOption.newBuilder().withCountOnly(true).build()).get().getHeader().getRevision() + 1L;
        while (true) {
            String result = key + String.format(Locale.ROOT, "%010d", number);
            ByteSequence byteKey = toByteSequence(result);
            TxnResponse response = kvClient.txn().If(toComparison(byteKey, null)).Then(Op.put(byteKey, toByteSequence(value), putOption)).commit().get();
            if (response.isSucceeded()) {
                return result;
            }
            // Another client has taken the number. The revision does not have to have passed it, if the key has been created otherwise.
            number = Math.max(number, response.getHeader().getRevision()) + 1L;
        }
    }
    
    @Override
    public boolean compareAndSet(final String key, final String expectedValue, final String value, final boolean ephemeral) {
        try {
            ByteSequence byteKey = toByteSequence(key);
            PutOption putOption = ephemeral ? PutOption.newBuilder().withLeaseId(session.getLeaseId()).build() : PutOption.DEFAULT;
            return kvClient.txn().If(toComparison(byteKey, expectedValue)).Then(Op.put(byteKey, toByteSequence(value), putOption)).commit().get().isSucceeded();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
            return false;
        }
    }
    
    // The key is compared with the expected value, or with version zero, which means the key does not exist, if no value is expected.
    private Cmp toComparison(final ByteSequence byteKey, final String expectedValue) {
        return null == expectedValue ? new Cmp(byteKey, Cmp.Op.EQUAL, CmpTarget.version(0L)) : new Cmp(byteKey, Cmp.Op.EQUAL, CmpTarget.value(toByteSequence(expectedValue)));
    }
    
    @Override
    public void remove(final String key) {
        try {
            String childrenPrefix = key.endsWith("/") ? key : key + "/";
            kvClient.delete(toByteSequence(childrenPrefix), DeleteOption.newBuilder().withPrefix(toByteSequence(childrenPrefix)).build()).get();
            kvClient.delete(toByteSequence(key)).get();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
        }
    }
    
    @Override
    public boolean removeIfEquals(final String key, final String expectedValue) {
        try {
            ByteSequence keyBytes = toByteSequence(key);
            // The comparison and the deletion are one transaction, which fails if the value has been changed since it was read.
            return kvClient.txn()
                    .If(new Cmp(keyBytes, Cmp.Op.EQUAL, CmpTarget.value(toByteSequence(expectedValue))))
                    .Then(Op.delete(keyBytes, DeleteOption.DEFAULT))
                    .commit().get().isSucceeded();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleRequestException(ex);
            return false;
        }
    }
    
    // etcd has no API which returns its time, and the revision of a key is not one, so the local time is used.
    @Override
    public long getRegistryCenterTime(final String key) {
        return System.currentTimeMillis();
    }
    
    @Override
    public void executeInLeader(final String key, final LeaderExecutionCallback callback) {
        executeInLeader(key, callback, () -> false);
    }
    
    @Override
    public void executeInLeader(final String key, final LeaderExecutionCallback callback, final BooleanSupplier giveUp) {
        long leaseId = 0L;
        CloseableClient keepAliveClient = null;
        try {
            leaseId = createLockLease();
            keepAliveClient = leaseClient.keepAlive(leaseId, new EtcdKeepAliveObserver(leaseId, ttl -> {
            }, this::onLockLeaseLost));
            ByteSequence lockKey = toByteSequence(key);
            Optional<LockResponse> lockResponse = lock(lockKey, leaseId, giveUp);
            // Revoking the lease below also withdraws the request of a lock which is given up.
            if (!lockResponse.isPresent()) {
                return;
            }
            try {
                callback.execute();
            } finally {
                lockClient.unlock(lockResponse.get().getKey()).get();
            }
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            handleException(ex);
        } finally {
            if (null != keepAliveClient) {
                keepAliveClient.close();
            }
            if (0L != leaseId) {
                revokeLease(leaseClient, leaseId, etcdConfig.getConnectionTimeoutMilliseconds());
                lockLeaseIds.remove(leaseId);
            }
        }
    }
    
    private Optional<LockResponse> lock(final ByteSequence lockKey, final long leaseId, final BooleanSupplier giveUp) throws InterruptedException, ExecutionException {
        CompletableFuture<LockResponse> result = lockClient.lock(lockKey, leaseId);
        pendingLocks.add(result);
        try {
            // close() may have passed the pending requests before this one was added.
            if (closed) {
                result.cancel(false);
            }
            while (true) {
                try {
                    return Optional.of(result.get(LOCK_CHECK_MILLISECONDS, TimeUnit.MILLISECONDS));
                } catch (final TimeoutException ignored) {
                    if (giveUp.getAsBoolean()) {
                        result.cancel(false);
                        return Optional.empty();
                    }
                }
            }
        } finally {
            pendingLocks.remove(result);
        }
    }
    
    private void onLockLeaseLost(final long leaseId) {
        log.warn("Elastic job: etcd lease {} of the leader lock is lost, the lock may be held by another instance.", Long.toHexString(leaseId));
    }
    
    @Override
    public void executeInTransaction(final List<TransactionOperation> transactionOperations) throws Exception {
        for (TransactionOperation operation : transactionOperations) {
            switch (operation.getType()) {
                case CHECK_EXISTS:
                    if (!isExisted(operation.getKey())) {
                        throw new RegException(new IllegalStateException("Key does not exist: " + operation.getKey()));
                    }
                    break;
                case ADD:
                    persist(operation.getKey(), operation.getValue());
                    break;
                case UPDATE:
                    update(operation.getKey(), operation.getValue());
                    break;
                case DELETE:
                    remove(operation.getKey());
                    break;
                default:
                    throw new UnsupportedOperationException(operation.toString());
            }
        }
    }
    
    @Override
    public void addCacheData(final String cachePath) {
        String prefix = cachePath.endsWith("/") ? cachePath : cachePath + "/";
        Object cacheLock = getCacheLock(prefix);
        synchronized (cacheLock) {
            if (closed) {
                return;
            }
            EtcdCacheWatchListener previousListener;
            synchronized (cacheWatches) {
                previousListener = cacheWatches.remove(prefix);
            }
            if (null != previousListener) {
                previousListener.close();
                previousListener.evictCacheEntries();
            }
            EtcdCacheWatchListener listener = new EtcdCacheWatchListener(prefix, cacheLock);
            try {
                GetOption option = GetOption.builder()
                        .isPrefix(true)
                        .build();
                GetResponse response = kvClient.get(toByteSequence(prefix), option).get();
                for (KeyValue kv : response.getKvs()) {
                    listener.putCacheValue(kv);
                }
                WatchOption watchOption = WatchOption.builder()
                        .isPrefix(true)
                        .withRevision(response.getHeader().getRevision() + 1L)
                        .build();
                listener.setWatcher(client.getWatchClient().watch(toByteSequence(prefix), watchOption, listener));
                boolean registered;
                synchronized (cacheWatches) {
                    registered = !closed && listener.isActive();
                    if (registered) {
                        cacheWatches.put(prefix, listener);
                    }
                }
                if (!registered) {
                    listener.close();
                    listener.evictCacheEntries();
                }
                // CHECKSTYLE:OFF
            } catch (final Exception ex) {
                // CHECKSTYLE:ON
                listener.close();
                listener.evictCacheEntries();
                handleRequestException(ex);
            }
        }
    }
    
    @Override
    public void evictCacheData(final String cachePath) {
        String prefix = cachePath.endsWith("/") ? cachePath : cachePath + "/";
        Object cacheLock = getCacheLock(prefix);
        synchronized (cacheLock) {
            EtcdCacheWatchListener listener;
            synchronized (cacheWatches) {
                listener = cacheWatches.remove(prefix);
            }
            if (null != listener) {
                listener.close();
                listener.evictCacheEntries();
            }
        }
    }
    
    private Object getCacheLock(final String prefix) {
        return cacheLocks[Math.floorMod(prefix.hashCode(), cacheLocks.length)];
    }
    
    @Override
    public void watch(final String key, final DataChangedEventListener listener, final Executor executor) {
        dataWatches.add(key, kvClient, client.getWatchClient(), etcdConfig.getConnectionTimeoutMilliseconds(), listener, executor);
    }
    
    @Override
    public void removeDataListeners(final String key) {
        dataWatches.remove(key);
    }
    
    @Override
    public void addConnectionStateChangedEventListener(final String key,
                                                       final ConnectionStateChangedEventListener listener) {
        connStateListeners.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(listener);
    }
    
    @Override
    public void removeConnStateListener(final String key) {
        connStateListeners.remove(key);
    }
    
    private void fireConnectionStateChanged(final State state) {
        for (List<ConnectionStateChangedEventListener> each : connStateListeners.values()) {
            for (ConnectionStateChangedEventListener listener : each) {
                try {
                    listener.onStateChanged(this, state);
                    // CHECKSTYLE:OFF
                } catch (final Exception ex) {
                    // CHECKSTYLE:ON
                    log.error("Elastic job: etcd connection state listener failed to handle state {}.", state, ex);
                }
            }
        }
    }
    
    // Like the ZooKeeper registry center with a lost connection, a request which etcd could not be asked is ignored, but one which etcd has rejected is not.
    private void handleRequestException(final Exception ex) {
        if (EtcdRequestFailures.isIgnorable(ex)) {
            log.debug("Elastic job: ignored exception for: {}", ex.getMessage());
        } else {
            RegExceptionHandler.handleException(ex);
        }
    }
    
    private long getLeaseTtlSeconds() {
        return (etcdConfig.getSessionTimeoutMilliseconds() + 999L) / 1000L;
    }
    
    /**
     * Create the lease of a leader lock.
     *
     * <p>
     * A leader lock is held by a lease of its own instead of the session lease, because etcd identifies the holder of a lock by its lease,
     * so the threads which share a lease would not exclude each other.
     * The lease has the TTL of the session, and it is kept alive while the lock is waited for and held, so a callback may take longer than the TTL.
     * If the registry center dies, the lock is released after the TTL.
     * </p>
     *
     * @return id of the lease
     */
    private long createLockLease() {
        try {
            long result = leaseClient.grant(getLeaseTtlSeconds(), etcdConfig.getConnectionTimeoutMilliseconds(), TimeUnit.MILLISECONDS).get().getID();
            lockLeaseIds.add(result);
            return result;
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            throw new RegException(ex);
        }
    }
    
    private ByteSequence toByteSequence(final String value) {
        return ByteSequence.from(value, StandardCharsets.UTF_8);
    }
    
    private void handleException(final Exception ex) {
        if (ex instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        } else {
            throw new RegException(ex);
        }
    }
    
    private class EtcdCacheWatchListener implements Watch.Listener {
        
        private final String prefix;
        
        private final Object cacheLock;
        
        private final Set<String> cachedKeys = ConcurrentHashMap.newKeySet();
        
        private Watcher watcher;
        
        private boolean active = true;
        
        EtcdCacheWatchListener(final String prefix, final Object cacheLock) {
            this.prefix = prefix;
            this.cacheLock = cacheLock;
        }
        
        void setWatcher(final Watcher watcher) {
            boolean closeWatcher;
            synchronized (this) {
                closeWatcher = !active;
                if (!closeWatcher) {
                    this.watcher = watcher;
                }
            }
            if (closeWatcher) {
                watcher.close();
            }
        }
        
        synchronized boolean isActive() {
            return active;
        }
        
        void close() {
            Watcher watcherToClose;
            synchronized (this) {
                active = false;
                watcherToClose = watcher;
            }
            if (null != watcherToClose) {
                watcherToClose.close();
            }
        }
        
        void putCacheValue(final KeyValue keyValue) {
            String key = keyValue.getKey().toString(StandardCharsets.UTF_8);
            cache.put(key, keyValue.getValue());
            cachedKeys.add(key);
        }
        
        synchronized void evictCacheEntries() {
            cachedKeys.forEach(cache::remove);
            cachedKeys.clear();
        }
        
        @Override
        public synchronized void onNext(final WatchResponse response) {
            if (!active) {
                return;
            }
            for (WatchEvent event : response.getEvents()) {
                String eventKey = event.getKeyValue().getKey().toString(StandardCharsets.UTF_8);
                switch (event.getEventType()) {
                    case PUT:
                        putCacheValue(event.getKeyValue());
                        break;
                    case DELETE:
                        cache.remove(eventKey);
                        cachedKeys.remove(eventKey);
                        break;
                    default:
                        break;
                }
            }
        }
        
        @Override
        public synchronized void onError(final Throwable throwable) {
            if (active) {
                log.debug("Cache watch error for key: {}", prefix, throwable);
            }
        }
        
        @Override
        public void onCompleted() {
            synchronized (this) {
                if (!active) {
                    return;
                }
                active = false;
            }
            synchronized (cacheLock) {
                if (cacheWatches.remove(prefix, this)) {
                    evictCacheEntries();
                }
            }
            log.warn("Cache watch completed for key: {}", prefix);
        }
    }
}
