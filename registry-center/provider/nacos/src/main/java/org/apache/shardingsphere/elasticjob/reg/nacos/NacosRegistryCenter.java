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
import com.alibaba.nacos.api.PropertyKeyConst;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.NamingService;
import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener.State;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Nacos registry center for ElasticJob.
 *
 * <p>The ElasticJob {@code namespace} is mapped to the Nacos config group. The nodes of each job are stored together in one config,
 * which is changed with compare-and-set, and one more config holds the job names. Ephemeral nodes belong to the session of the
 * registry center which wrote them, and are removed once it is closed or its session expires.</p>
 */
@Slf4j
public final class NacosRegistryCenter implements CoordinatorRegistryCenter {
    
    private static final String JOB_DATA_ID_PREFIX = "elasticjob.job.";
    
    private static final String JOBS_DATA_ID = "elasticjob.jobs";
    
    private static final long SESSION_CHECK_INTERVAL_MILLISECONDS = 1000L;
    
    private static final long CONNECTION_CHECK_INTERVAL_MILLISECONDS = 100L;
    
    private static final Map<String, ReentrantLock> LEADER_LOCKS = new ConcurrentHashMap<>();
    
    @Getter(AccessLevel.PROTECTED)
    private final NacosConfiguration nacosConfig;
    
    private final Map<String, NacosDocument> documents = new ConcurrentHashMap<>();
    
    private final Map<String, List<ConnectionStateChangedEventListener>> connStateListeners = new ConcurrentHashMap<>();
    
    private final Set<String> ephemeralKeys = ConcurrentHashMap.newKeySet();
    
    private final ExecutorService defaultWatchExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread result = new Thread(runnable, "elasticjob-nacos-watch");
        result.setDaemon(true);
        return result;
    });
    
    // The status of the server is asked on this thread, see isServerUp.
    private final ExecutorService statusExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread result = new Thread(runnable, "elasticjob-nacos-status");
        result.setDaemon(true);
        return result;
    });
    
    @Getter
    private ConfigService configService;
    
    private NamingService namingService;
    
    private NacosSessions sessions;
    
    private ScheduledExecutorService sessionChecker;
    
    private volatile Thread sessionCheckerThread;
    
    // Whether the server answered at the last check, or when init() connected to it.
    private Boolean connected;
    
    // Since when the connection has been unavailable, until the loss of the session is reported.
    private Long unavailableSince;
    
    // The status query which has not been read yet.
    private Future<Boolean> serverStatus;
    
    private volatile boolean closed;
    
    public NacosRegistryCenter(final NacosConfiguration nacosConfig) {
        this.nacosConfig = nacosConfig;
    }
    
    NacosRegistryCenter(final NacosConfiguration nacosConfig, final ConfigService configService, final NamingService namingService) {
        this.nacosConfig = nacosConfig;
        this.configService = configService;
        this.namingService = namingService;
        sessions = new NacosSessions(namingService, getGroup());
    }
    
    @Override
    public void init() {
        log.debug("Elastic job: nacos registry center init, server lists is: {}.", nacosConfig.getServerLists());
        Preconditions.checkArgument(nacosConfig.getSessionTimeoutMilliseconds() > 0L, "Nacos session timeout milliseconds must be greater than 0.");
        if (null != configService) {
            return;
        }
        closed = false;
        try {
            Properties props = new Properties();
            props.setProperty(PropertyKeyConst.SERVER_ADDR, resolveServerAddr(nacosConfig.getServerLists()));
            if (!Strings.isNullOrEmpty(nacosConfig.getTenant())) {
                props.setProperty(PropertyKeyConst.NAMESPACE, nacosConfig.getTenant());
            }
            if (!Strings.isNullOrEmpty(nacosConfig.getUsername())) {
                props.setProperty(PropertyKeyConst.USERNAME, nacosConfig.getUsername());
            }
            if (!Strings.isNullOrEmpty(nacosConfig.getPassword())) {
                props.setProperty(PropertyKeyConst.PASSWORD, nacosConfig.getPassword());
            }
            configService = NacosFactory.createConfigService(props);
            namingService = NacosFactory.createNamingService(props);
        } catch (final NacosException ex) {
            // Leave the registry center as before init, so that init can be tried again.
            closed = true;
            shutDownClients();
            configService = null;
            namingService = null;
            throw new RegException(ex);
        }
        awaitConnection();
        // So that a loss before the first check is reported.
        connected = true;
        sessions = new NacosSessions(namingService, getGroup());
        sessionChecker = Executors.newSingleThreadScheduledExecutor(this::createSessionCheckerThread);
        sessionChecker.scheduleWithFixedDelay(this::checkSession, SESSION_CHECK_INTERVAL_MILLISECONDS, SESSION_CHECK_INTERVAL_MILLISECONDS, TimeUnit.MILLISECONDS);
    }
    
    Thread createSessionCheckerThread(final Runnable runnable) {
        Thread result = new Thread(runnable, "elasticjob-nacos-session");
        result.setDaemon(true);
        sessionCheckerThread = result;
        return result;
    }
    
    // As with ZooKeeper, init only returns once the server is connected, as changes made before that would be lost.
    void awaitConnection() {
        long deadline = System.currentTimeMillis() + nacosConfig.getTimeoutMs() * 3L;
        NacosException failure = null;
        while (true) {
            try {
                if ("UP".equals(configService.getServerStatus())) {
                    // The naming client reports UP while it is still connecting, so ask the server.
                    namingService.getAllInstances(NacosSessions.SERVICE_NAME, getGroup(), false);
                    checkConfigGroup();
                    return;
                }
            } catch (final NacosException ex) {
                if (isInvalidParameter(ex)) {
                    // An invalid parameter is rejected however often it is tried.
                    discardClients();
                    throw new RegException(new IllegalArgumentException(
                            String.format("Nacos rejects a parameter (the namespace `%s` is used as the config group): %s", nacosConfig.getNamespace(), ex.getErrMsg()), ex));
                }
                failure = ex;
            }
            if (System.currentTimeMillis() >= deadline || Thread.currentThread().isInterrupted()) {
                discardClients();
                throw new RegException(new IllegalStateException("Cannot connect to the nacos server " + nacosConfig.getServerLists(), failure));
            }
            try {
                Thread.sleep(CONNECTION_CHECK_INTERVAL_MILLISECONDS);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
    
    // The config client checks the group itself, and may reject one which the naming service of the server accepts.
    private void checkConfigGroup() throws NacosException {
        try {
            configService.getConfig(JOBS_DATA_ID, getGroup(), nacosConfig.getTimeoutMs());
        } catch (final NacosException ex) {
            if (isInvalidParameter(ex)) {
                throw ex;
            }
            log.debug("Elastic job: cannot read the nacos config of the job names.", ex);
        }
    }
    
    private boolean isInvalidParameter(final NacosException ex) {
        return NacosException.INVALID_PARAM == ex.getErrCode() || NacosException.CLIENT_INVALID_PARAM == ex.getErrCode();
    }
    
    // Leaves the registry center as before init, so that init can be tried again.
    private void discardClients() {
        closed = true;
        shutDownClients();
        configService = null;
        namingService = null;
    }
    
    @Override
    public void close() {
        // There is nothing to release when init() has failed or has not been called, and init() can still be tried afterwards.
        if (null == configService) {
            closed = true;
            return;
        }
        stopSessionChecker();
        statusExecutor.shutdownNow();
        removeOwnEphemeralNodes();
        closed = true;
        documents.values().forEach(NacosDocument::abort);
        documents.values().forEach(NacosDocument::close);
        documents.clear();
        defaultWatchExecutor.shutdown();
        if (null != sessions) {
            sessions.deregister();
        }
        shutDownClients();
    }
    
    private void shutDownClients() {
        if (null != namingService) {
            try {
                namingService.shutDown();
                // CHECKSTYLE:OFF
            } catch (final Exception ex) {
                // CHECKSTYLE:ON
                log.warn("Failed to shutdown nacos naming service.", ex);
            }
        }
        if (null != configService) {
            try {
                configService.shutDown();
                // CHECKSTYLE:OFF
            } catch (final Exception ex) {
                // CHECKSTYLE:ON
                log.warn("Failed to shutdown nacos config service.", ex);
            }
        }
    }
    
    private void stopSessionChecker() {
        if (null == sessionChecker) {
            return;
        }
        sessionChecker.shutdown();
        try {
            if (!sessionChecker.awaitTermination(nacosConfig.getTimeoutMs(), TimeUnit.MILLISECONDS)) {
                sessionChecker.shutdownNow();
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
    
    private void removeOwnEphemeralNodes() {
        ephemeralKeys.stream().collect(Collectors.toMap(NacosRegistryCenter::toDataId, each -> each, (first, second) -> first)).values().forEach(each -> {
            try {
                findDocument(each).change(draft -> draft.removeOwnedBy(sessions.getId()));
                // CHECKSTYLE:OFF
            } catch (final Exception ex) {
                // CHECKSTYLE:ON
                log.warn("Failed to remove the ephemeral nodes of the job of key: {}", each, ex);
            }
        });
        ephemeralKeys.clear();
    }
    
    @Override
    public String get(final String key) {
        String normalized = normalizeKey(key);
        return closed || "/".equals(normalized) ? null : read(findDocument(normalized).getContent(), normalized).findValue(normalized);
    }
    
    @Override
    public String getDirectly(final String key) {
        String normalized = normalizeKey(key);
        return closed || "/".equals(normalized) ? null : read(findDocument(normalized).getLatestContent(), normalized).findValue(normalized);
    }
    
    @Override
    public List<String> getChildrenKeys(final String key) {
        String normalized = normalizeKey(key);
        return closed ? Collections.emptyList() : read(findDocument(normalized).getLatestContent(), normalized).getChildrenKeys(normalized);
    }
    
    @Override
    public int getNumChildren(final String key) {
        return getChildrenKeys(key).size();
    }
    
    @Override
    public boolean isExisted(final String key) {
        if (closed) {
            return false;
        }
        String normalized = normalizeKey(key);
        return "/".equals(normalized) || read(findDocument(normalized).getLatestContent(), normalized).getNodes().containsKey(normalized);
    }
    
    // The thread which finds that others removed the ephemeral nodes of this session, and renews it, only returns what it reads once the jobs have registered again.
    private NacosDocumentContent read(final NacosDocumentContent content, final String key) {
        return content.getReaped().contains(sessions.getId()) && renewExpiredSession(sessions.getId()) ? findDocument(key).getContent() : content;
    }
    
    @Override
    public void persist(final String key, final String value) {
        String normalized = normalizeKey(key);
        if (closed || "/".equals(normalized)) {
            return;
        }
        if (!changeNodes(getJobPath(normalized), draft -> draft.put(normalized, null == value ? "" : value))) {
            throw cannotReach(normalized);
        }
    }
    
    private RegException cannotReach(final String key) {
        return new RegException(new IllegalStateException("Cannot reach nacos to change key " + key));
    }
    
    @Override
    public void update(final String key, final String value) {
        persist(key, value);
    }
    
    @Override
    public void persistEphemeral(final String key, final String value) {
        String normalized = normalizeKey(key);
        if (closed || "/".equals(normalized)) {
            return;
        }
        sessions.register();
        if (!changeNodes(getJobPath(normalized), draft -> draft.put(normalized, null == value ? "" : value, sessions.getId()), () -> ephemeralKeys.add(normalized))) {
            // The job registers its instance again when the connection is back.
            log.warn("Elastic job: cannot reach nacos to change key {}.", normalized);
        }
    }
    
    @Override
    public String persistSequential(final String key, final String value) {
        String normalized = normalizeKey(key);
        if (closed || "/".equals(normalized)) {
            return null;
        }
        AtomicReference<String> result = new AtomicReference<>();
        if (!changeNodes(getJobPath(normalized), draft -> result.set(draft.putSequential(normalized, null == value ? "" : value, null))) || null == result.get()) {
            throw cannotReach(normalized);
        }
        return result.get();
    }
    
    @Override
    public void persistEphemeralSequential(final String key) {
        String normalized = normalizeKey(key);
        if (closed || "/".equals(normalized)) {
            return;
        }
        sessions.register();
        AtomicReference<String> result = new AtomicReference<>();
        if (!changeNodes(getJobPath(normalized), draft -> result.set(draft.putSequential(normalized, "", sessions.getId())), () -> ephemeralKeys.add(result.get()))
                || null == result.get()) {
            // The job registers its instance again when the connection is back.
            log.warn("Elastic job: cannot reach nacos to change key {}.", normalized);
        }
    }
    
    @Override
    public boolean compareAndSet(final String key, final String expectedValue, final String value, final boolean ephemeral) {
        String normalized = normalizeKey(key);
        if (closed || "/".equals(normalized)) {
            return false;
        }
        if (ephemeral) {
            sessions.register();
        }
        AtomicBoolean matched = new AtomicBoolean();
        // The check runs again on newer content if the change is retried, so the result is that of the content which is published.
        String owner = ephemeral ? sessions.getId() : null;
        if (!changeNodes(getJobPath(normalized), draft -> matched.set(draft.compareAndSet(normalized, expectedValue, null == value ? "" : value, owner)), null != expectedValue, () -> {
            if (ephemeral && matched.get()) {
                ephemeralKeys.add(normalized);
            }
        })) {
            throw cannotReach(normalized);
        }
        return matched.get();
    }
    
    @Override
    public void remove(final String key) {
        if (closed) {
            return;
        }
        String normalized = normalizeKey(key);
        if ("/".equals(normalized)) {
            findDocument(normalized).getLatestContent().getChildrenKeys(normalized).forEach(each -> removeNode("/" + each));
        } else {
            removeNode(normalized);
        }
    }
    
    private void removeNode(final String key) {
        // The reverse of the order of writing, so that no job is left registered without nodes.
        NacosDocument document = findDocument(key);
        boolean removed = document.change(draft -> draft.remove(key));
        if (!removed) {
            log.warn("Elastic job: cannot reach nacos to remove key {}.", key);
        }
        if (removed && key.equals(getJobPath(key)) && !syncJob(key, document)) {
            log.warn("Elastic job: cannot reach nacos to remove job {}.", key);
        }
        ephemeralKeys.removeIf(each -> each.equals(key) || each.startsWith(key + "/"));
    }
    
    @Override
    public boolean removeIfEquals(final String key, final String expectedValue) {
        if (closed) {
            return false;
        }
        String normalized = normalizeKey(key);
        AtomicBoolean matched = new AtomicBoolean();
        // The change is applied to the newest content, and only published if that content is still the base of it, so the check and the removal are atomic.
        if (!findDocument(normalized).change(draft -> {
            matched.set(expectedValue.equals(draft.findValue(normalized)));
            if (matched.get()) {
                draft.remove(normalized);
            }
        })) {
            log.warn("Elastic job: cannot reach nacos to remove key {}.", normalized);
            return false;
        }
        if (matched.get()) {
            ephemeralKeys.remove(normalized);
        }
        return matched.get();
    }
    
    @Override
    public long getRegistryCenterTime(final String key) {
        return NacosServerTime.get(resolveServerAddr(nacosConfig.getServerLists()), (int) Math.min(nacosConfig.getTimeoutMs(), Integer.MAX_VALUE));
    }
    
    @Override
    public void executeInLeader(final String key, final LeaderExecutionCallback callback) {
        ReentrantLock lock = LEADER_LOCKS.computeIfAbsent(getGroup() + key, ignored -> new ReentrantLock());
        lock.lock();
        try {
            callback.execute();
        } finally {
            lock.unlock();
        }
    }
    
    @Override
    public void executeInTransaction(final List<TransactionOperation> transactionOperations) throws Exception {
        if (closed) {
            return;
        }
        // The operations on one job take effect together. The root always exists.
        Map<String, List<TransactionOperation>> operationsOfJobs = transactionOperations.stream()
                .filter(each -> TransactionOperation.Type.CHECK_EXISTS != each.getType() || !"/".equals(normalizeKey(each.getKey())))
                .collect(Collectors.groupingBy(each -> getJobPath(normalizeKey(each.getKey())), LinkedHashMap::new, Collectors.toList()));
        for (Entry<String, List<TransactionOperation>> entry : operationsOfJobs.entrySet()) {
            Consumer<NacosDocumentDraft> change = draft -> entry.getValue().forEach(each -> apply(draft, each));
            boolean writing = entry.getValue().stream().anyMatch(each -> TransactionOperation.Type.ADD == each.getType() || TransactionOperation.Type.UPDATE == each.getType());
            boolean checking = entry.getValue().stream().anyMatch(each -> TransactionOperation.Type.CHECK_EXISTS == each.getType());
            if (!(writing ? changeNodes(entry.getKey(), change, checking, () -> {
            }) : findDocument(entry.getKey()).change(change))) {
                // Ignored like the other errors of Nacos, which makes a strict transaction report the failure.
                throw new NacosException(NacosException.SERVER_ERROR, "Cannot reach nacos to execute the transaction.");
            }
        }
    }
    
    private void apply(final NacosDocumentDraft draft, final TransactionOperation operation) {
        String key = normalizeKey(operation.getKey());
        switch (operation.getType()) {
            case CHECK_EXISTS:
                if (!draft.contains(key)) {
                    throw new RegException(new IllegalStateException("Key does not exist: " + operation.getKey()));
                }
                break;
            case ADD:
            case UPDATE:
                draft.put(key, null == operation.getValue() ? "" : operation.getValue());
                break;
            case DELETE:
                draft.remove(key);
                break;
            default:
                throw new UnsupportedOperationException(operation.toString());
        }
    }
    
    @Override
    public void addCacheData(final String cachePath) {
        if (!closed) {
            findDocument(normalizeKey(cachePath)).getContent();
        }
    }
    
    @Override
    public void evictCacheData(final String cachePath) {
        String dataId = toDataId(normalizeKey(cachePath));
        NacosDocument document = documents.get(dataId);
        if (null != document && !document.isWatched()) {
            documents.remove(dataId);
            document.close();
        }
    }
    
    @Override
    public void watch(final String key, final DataChangedEventListener listener, final Executor executor) {
        String normalized = normalizeKey(key);
        if (!closed) {
            findDocument(normalized).addWatch(new NacosDocumentWatch(normalized, listener, null == executor ? defaultWatchExecutor : executor));
        }
    }
    
    @Override
    public void removeDataListeners(final String key) {
        String normalized = normalizeKey(key);
        documents.values().forEach(each -> each.removeWatches(normalized));
    }
    
    @Override
    public void addConnectionStateChangedEventListener(final String key, final ConnectionStateChangedEventListener listener) {
        connStateListeners.computeIfAbsent(key, ignored -> new CopyOnWriteArrayList<>()).add(listener);
    }
    
    @Override
    public void removeConnStateListener(final String key) {
        connStateListeners.remove(key);
    }
    
    // The session checker reports the states. A read which finds the session expired reports them too, and only returns once the listeners are done.
    @Override
    public boolean isReportingConnectionStatesOnCurrentThread() {
        return Thread.currentThread() == sessionCheckerThread;
    }
    
    // Reports changes of the connection, and removes the ephemeral nodes of expired sessions.
    void checkSession() {
        if (closed) {
            return;
        }
        try {
            if (!isServerUp()) {
                if (Boolean.TRUE.equals(connected)) {
                    fireConnectionStateChanged(State.UNAVAILABLE);
                    unavailableSince = System.currentTimeMillis();
                } else if (null != unavailableSince && System.currentTimeMillis() - unavailableSince >= nacosConfig.getSessionTimeoutMilliseconds() * 3L / 4L) {
                    // The others remove the ephemeral nodes of a session which they have seen missing for the session timeout, so the session counts as lost before.
                    unavailableSince = null;
                    fireConnectionStateChanged(State.LOST);
                }
                connected = false;
                // The others may need as long as this client to connect again.
                sessions.forgetMissingSessions();
                return;
            }
            unavailableSince = null;
            if (Boolean.FALSE.equals(connected)) {
                connected = true;
                fireConnectionStateChanged(State.RECONNECTED);
                return;
            }
            connected = true;
            String sessionId = sessions.getId();
            if (documents.values().stream().anyMatch(each -> each.getKnownContent().getReaped().contains(sessionId))) {
                renewExpiredSession(sessionId);
                return;
            }
            removeNodesOfExpiredSessions();
        } catch (final InterruptedException ex) {
            // The registry center is closing.
            Thread.currentThread().interrupt();
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            log.warn("Elastic job: failed to check the nacos session.", ex);
        }
    }
    
    // While its connection is lost, the naming client asks the server for its status over HTTP, which blocks for as long as the server does not answer, for example behind
    // a proxy which keeps the connections open. So the status is asked on another thread, and the connection counts as unavailable until the answer comes.
    private boolean isServerUp() throws InterruptedException, ExecutionException {
        if (null == serverStatus) {
            // The config client, which only reads a flag, is asked again after the naming client, which may answer late, as its connection may be lost meanwhile.
            serverStatus = statusExecutor.submit(
                    () -> "UP".equals(configService.getServerStatus()) && "UP".equals(namingService.getServerStatus()) && "UP".equals(configService.getServerStatus()));
        } else if (!serverStatus.isDone()) {
            return false;
        }
        try {
            return serverStatus.get(SESSION_CHECK_INTERVAL_MILLISECONDS, TimeUnit.MILLISECONDS);
        } catch (final TimeoutException ignored) {
            return false;
        } finally {
            if (serverStatus.isDone()) {
                serverStatus = null;
            }
        }
    }
    
    // Another client removed the ephemeral nodes of this one, for example after a long pause of the process.
    // The listeners are called without the lock of the registry center. They take the locks of the jobs, and a thread which holds one of them,
    // such as the one which resumes a job, may read the registry center and have to renew the session.
    private boolean renewExpiredSession(final String expiredSessionId) {
        if (!replaceExpiredSession(expiredSessionId)) {
            return false;
        }
        // The jobs register their instances again, as after a ZooKeeper session expired.
        fireConnectionStateChanged(State.LOST);
        fireConnectionStateChanged(State.RECONNECTED);
        return true;
    }
    
    private synchronized boolean replaceExpiredSession(final String expiredSessionId) {
        if (!expiredSessionId.equals(sessions.getId())) {
            return false;
        }
        log.warn("Elastic job: the nacos session expired, others removed its ephemeral nodes.");
        sessions.renew();
        return true;
    }
    
    private void removeNodesOfExpiredSessions() {
        Set<String> owners = documents.values().stream().flatMap(each -> each.getKnownContent().findOwners().stream()).collect(Collectors.toSet());
        owners.remove(sessions.getId());
        if (owners.isEmpty()) {
            sessions.forgetMissingSessions();
            return;
        }
        Set<String> expired = sessions.findExpiredSessions(owners, nacosConfig.getSessionTimeoutMilliseconds());
        if (!expired.isEmpty()) {
            log.info("Elastic job: removing the ephemeral nodes of the expired nacos sessions {}.", expired);
            documents.values().stream().filter(each -> !Collections.disjoint(each.getKnownContent().findOwners(), expired))
                    .forEach(each -> each.change(draft -> draft.expire(sessions.retainMissing(expired))));
        }
    }
    
    private void fireConnectionStateChanged(final State state) {
        connStateListeners.values().forEach(listeners -> listeners.forEach(each -> {
            try {
                each.onStateChanged(this, state);
                // CHECKSTYLE:OFF
            } catch (final Exception ex) {
                // CHECKSTYLE:ON
                log.error("Elastic job: connection state listener failed for state {}.", state, ex);
            }
        }));
    }
    
    private boolean changeNodes(final String jobPath, final Consumer<NacosDocumentDraft> change) {
        return changeNodes(jobPath, change, () -> {
        });
    }
    
    private boolean changeNodes(final String jobPath, final Consumer<NacosDocumentDraft> change, final Runnable written) {
        return changeNodes(jobPath, change, false, written);
    }
    
    // The job is added before its nodes are written, so that its nodes are never without it. A conditional change, which needs a node of the job to exist, does not
    // add it, as a change which writes nothing would leave the job listed. The job may be removed meanwhile, so it is checked again once the nodes are written.
    // What has to be known about written nodes is recorded before that check, which may fail.
    private boolean changeNodes(final String jobPath, final Consumer<NacosDocumentDraft> change, final boolean conditional, final Runnable written) {
        NacosDocument jobs = findDocument("/");
        boolean added = !conditional && !jobs.getLatestContent().getNodes().containsKey(jobPath);
        if (added) {
            jobs.change(draft -> draft.put(jobPath, ""));
        }
        // Kept for syncJob, as the document may be evicted meanwhile, and a new one may not read the written nodes yet.
        NacosDocument job = findDocument(jobPath);
        AtomicBoolean hadNoNodes = new AtomicBoolean();
        AtomicBoolean hasNoNodes = new AtomicBoolean();
        boolean result;
        try {
            result = job.change(draft -> {
                hadNoNodes.set(draft.isEmpty());
                change.accept(draft);
                hasNoNodes.set(draft.isEmpty());
            });
        } catch (final RegException ex) {
            // The change fails without writing anything, so the job added above may have no nodes. The nodes it was tried on may have been outdated.
            if (added || !conditional && hadNoNodes.get()) {
                // An interrupt, which may have failed the change, would stop the removal of the job as well.
                boolean interrupted = Thread.interrupted();
                try {
                    syncJob(jobPath, job);
                } finally {
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            throw ex;
        }
        if (!result) {
            return false;
        }
        written.run();
        // The list of jobs may not tell yet that the job has been removed, so it is not trusted if the job had no nodes.
        if (!(conditional && hasNoNodes.get()) && (hadNoNodes.get() || !jobs.getLatestContent().getNodes().containsKey(jobPath))) {
            syncJob(jobPath, job);
        }
        return true;
    }
    
    // Lists the job if it has nodes, and removes it otherwise. It is only called once the config of the job has been written by this client.
    // A read may return nodes older than the list of jobs, as the server answers reads from a cache which it refreshes later, while it compares a change with what it has stored.
    // So the nodes are confirmed by a change which does nothing, each time the list is changed: it is only published if it is based on the latest nodes.
    // The server creates a missing config whatever the change is based on, so nothing is published for a config which has been deleted by someone else.
    private boolean syncJob(final String jobPath, final NacosDocument job) {
        AtomicBoolean confirmed = new AtomicBoolean(true);
        boolean result = findDocument("/").change(draft -> {
            AtomicBoolean empty = new AtomicBoolean(true);
            if (null != job.getContent().getRaw()) {
                confirmed.set(job.change(each -> empty.set(each.isEmpty())));
            }
            if (!confirmed.get()) {
                return;
            }
            if (empty.get()) {
                draft.remove(jobPath);
            } else {
                draft.put(jobPath, "");
            }
        });
        return result && confirmed.get();
    }
    
    private NacosDocument findDocument(final String key) {
        return documents.computeIfAbsent(toDataId(key), each -> new NacosDocument(configService, each, getGroup(), nacosConfig.getTimeoutMs()));
    }
    
    private String getGroup() {
        return Strings.isNullOrEmpty(nacosConfig.getNamespace()) ? "DEFAULT_GROUP" : nacosConfig.getNamespace();
    }
    
    static String resolveServerAddr(final String serverLists) {
        if (null == serverLists) {
            return "";
        }
        String result = serverLists.trim();
        if (result.startsWith("nacos://")) {
            result = result.substring("nacos://".length());
        }
        return result;
    }
    
    static String normalizeKey(final String key) {
        if (null == key || key.isEmpty() || "/".equals(key)) {
            return "/";
        }
        String result = key.trim();
        if (!result.startsWith("/")) {
            result = "/" + result;
        }
        while (result.endsWith("/") && result.length() > 1) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
    
    private static String getJobPath(final String key) {
        int index = key.indexOf('/', 1);
        return -1 == index ? key : key.substring(0, index);
    }
    
    // The data ID of the config holding the key. Job names are encoded as Nacos allows few characters in data IDs.
    static String toDataId(final String key) {
        if ("/".equals(key)) {
            return JOBS_DATA_ID;
        }
        return JOB_DATA_ID_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(getJobPath(key).substring(1).getBytes(StandardCharsets.UTF_8));
    }
}
