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
import com.google.common.base.Strings;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.exception.RegExceptionHandler;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * Nacos registry center for ElasticJob.
 *
 * <p>The ElasticJob {@code namespace} is mapped to the Nacos config group. The nodes of each job are stored together in one config,
 * which is changed with compare-and-set, and one more config holds the job names.</p>
 */
@Slf4j
public final class NacosRegistryCenter implements CoordinatorRegistryCenter {
    
    private static final String JOB_DATA_ID_PREFIX = "elasticjob.job.";
    
    private static final String JOBS_DATA_ID = "elasticjob.jobs";
    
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
    
    @Getter
    private ConfigService configService;
    
    private volatile boolean closed;
    
    public NacosRegistryCenter(final NacosConfiguration nacosConfig) {
        this.nacosConfig = nacosConfig;
    }
    
    NacosRegistryCenter(final NacosConfiguration nacosConfig, final ConfigService configService) {
        this.nacosConfig = nacosConfig;
        this.configService = configService;
    }
    
    @Override
    public void init() {
        log.debug("Elastic job: nacos registry center init, server lists is: {}.", nacosConfig.getServerLists());
        if (null != configService) {
            return;
        }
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
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
        }
    }
    
    @Override
    public void close() {
        for (String each : new ArrayList<>(ephemeralKeys)) {
            try {
                remove(each);
                // CHECKSTYLE:OFF
            } catch (final Exception ex) {
                // CHECKSTYLE:ON
                log.warn("Failed to remove ephemeral key: {}", each, ex);
            }
        }
        ephemeralKeys.clear();
        closed = true;
        documents.values().forEach(NacosDocument::abort);
        documents.values().forEach(NacosDocument::close);
        documents.clear();
        defaultWatchExecutor.shutdown();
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
    
    @Override
    public String get(final String key) {
        String normalized = normalizeKey(key);
        return closed || "/".equals(normalized) ? null : findDocument(normalized).getContent().findValue(normalized);
    }
    
    @Override
    public String getDirectly(final String key) {
        String normalized = normalizeKey(key);
        return closed || "/".equals(normalized) ? null : findDocument(normalized).getLatestContent().findValue(normalized);
    }
    
    @Override
    public List<String> getChildrenKeys(final String key) {
        String normalized = normalizeKey(key);
        return closed ? Collections.emptyList() : findDocument(normalized).getLatestContent().getChildrenKeys(normalized);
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
        return "/".equals(normalized) || findDocument(normalized).getLatestContent().getNodes().containsKey(normalized);
    }
    
    @Override
    public void persist(final String key, final String value) {
        String normalized = normalizeKey(key);
        if (closed || "/".equals(normalized)) {
            return;
        }
        String jobPath = getJobPath(normalized);
        addJob(jobPath, false);
        if (!findDocument(normalized).change(draft -> draft.put(normalized, null == value ? "" : value))) {
            throw cannotReach(normalized);
        }
        // A job removed meanwhile is registered again, but only while its nodes exist.
        addJob(jobPath, true);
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
        persist(key, value);
        ephemeralKeys.add(normalizeKey(key));
    }
    
    @Override
    public String persistSequential(final String key, final String value) {
        String normalized = normalizeKey(key);
        if (closed || "/".equals(normalized)) {
            return null;
        }
        String jobPath = getJobPath(normalized);
        addJob(jobPath, false);
        AtomicReference<String> result = new AtomicReference<>();
        if (!findDocument(normalized).change(draft -> result.set(draft.putSequential(normalized, null == value ? "" : value))) || null == result.get()) {
            throw cannotReach(normalized);
        }
        addJob(jobPath, true);
        return result.get();
    }
    
    @Override
    public void persistEphemeralSequential(final String key) {
        String sequentialKey = persistSequential(key, "");
        if (null != sequentialKey) {
            ephemeralKeys.add(sequentialKey);
        }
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
        boolean removed = findDocument(key).change(draft -> draft.remove(key));
        if (!removed) {
            log.warn("Elastic job: cannot reach nacos to remove key {}.", key);
        }
        if (removed && key.equals(getJobPath(key)) && !findDocument("/").change(draft -> draft.remove(key))) {
            log.warn("Elastic job: cannot reach nacos to remove job {}.", key);
        }
        ephemeralKeys.removeIf(each -> each.equals(key) || each.startsWith(key + "/"));
    }
    
    @Override
    public long getRegistryCenterTime(final String key) {
        return System.currentTimeMillis();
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
            if (entry.getValue().stream().anyMatch(each -> TransactionOperation.Type.ADD == each.getType() || TransactionOperation.Type.UPDATE == each.getType())) {
                addJob(entry.getKey(), false);
            }
            if (!findDocument(entry.getKey()).change(draft -> entry.getValue().forEach(each -> apply(draft, each)))) {
                // Ignored like the other errors of Nacos, which makes a strict transaction report the failure.
                throw new NacosException(NacosException.SERVER_ERROR, "Cannot reach nacos to execute the transaction.");
            }
            if (entry.getValue().stream().anyMatch(each -> TransactionOperation.Type.ADD == each.getType() || TransactionOperation.Type.UPDATE == each.getType())) {
                addJob(entry.getKey(), true);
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
        connStateListeners.computeIfAbsent(key, ignored -> new ArrayList<>()).add(listener);
    }
    
    @Override
    public void removeConnStateListener(final String key) {
        connStateListeners.remove(key);
    }
    
    private void addJob(final String jobPath, final boolean requireNodes) {
        NacosDocument jobs = findDocument("/");
        if (jobs.getLatestContent().getNodes().containsKey(jobPath)) {
            return;
        }
        // Nodes are removed before their job, so a job is only registered again if its nodes were not removed meanwhile.
        if (requireNodes && findDocument(jobPath).getLatestContent().getNodes().isEmpty()) {
            return;
        }
        jobs.change(draft -> draft.put(jobPath, ""));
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
