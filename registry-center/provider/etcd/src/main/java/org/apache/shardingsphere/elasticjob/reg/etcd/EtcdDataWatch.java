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
import io.etcd.jetcd.KV;
import io.etcd.jetcd.KeyValue;
import io.etcd.jetcd.Watch;
import io.etcd.jetcd.Watch.Watcher;
import io.etcd.jetcd.kv.GetResponse;
import io.etcd.jetcd.options.GetOption;
import io.etcd.jetcd.options.WatchOption;
import io.etcd.jetcd.watch.WatchEvent;
import io.etcd.jetcd.watch.WatchResponse;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Watch of a data listener, which is created again when etcd or the client ends it.
 *
 * <p>
 * The jetcd client resumes a broken watch only for some errors. It closes the watch for the others, for example if etcd has compacted the history since
 * the last event of the watch. The events of the gap cannot be replayed then, so the keys of the watch are read again, the listener is told how they differ
 * from the keys it knows, and a new watch starts after the revision of that read.
 * </p>
 */
@Slf4j
final class EtcdDataWatch {
    
    private static final long RETRY_MILLISECONDS = 1000L;
    
    private final String key;
    
    private final ByteSequence prefix;
    
    private final KV kvClient;
    
    private final Watch watchClient;
    
    private final long timeoutMilliseconds;
    
    private final ScheduledExecutorService recoveryExecutor;
    
    private final DataChangedEventListener listener;
    
    private final Executor executor;
    
    // The keys as the listener knows them.
    private final Map<ByteSequence, KeyValue> knownKeys = new LinkedHashMap<>();
    
    private Watcher watcher;
    
    // Listener of the current watcher. The callbacks of the listener of an earlier watcher are ignored.
    private Watch.Listener current;
    
    private boolean closed;
    
    EtcdDataWatch(final String key, final KV kvClient, final Watch watchClient, final long timeoutMilliseconds, final ScheduledExecutorService recoveryExecutor,
                  final DataChangedEventListener listener, final Executor executor) {
        this.key = key;
        prefix = ByteSequence.from(key.endsWith("/") ? key : key + "/", StandardCharsets.UTF_8);
        this.kvClient = kvClient;
        this.watchClient = watchClient;
        this.timeoutMilliseconds = timeoutMilliseconds;
        this.recoveryExecutor = recoveryExecutor;
        this.listener = listener;
        this.executor = executor;
    }
    
    /**
     * Start to watch.
     */
    void start() {
        long revision = 0L;
        try {
            GetResponse response = read();
            response.getKvs().forEach(each -> knownKeys.put(each.getKey(), each));
            revision = response.getHeader().getRevision() + 1L;
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            restoreInterruptStatus(ex);
            log.warn("Elastic job: cannot read the keys of the watch for key: {}", key, ex);
        }
        watchFrom(revision);
    }
    
    /**
     * Close the watch.
     */
    void close() {
        Watcher watcherToClose;
        synchronized (this) {
            closed = true;
            current = null;
            watcherToClose = watcher;
        }
        if (null != watcherToClose) {
            watcherToClose.close();
        }
    }
    
    // The read is bounded, as watch() must not block for as long as etcd cannot be reached.
    private GetResponse read() throws InterruptedException, ExecutionException, TimeoutException {
        return kvClient.get(prefix, GetOption.newBuilder().withPrefix(prefix).build()).get(timeoutMilliseconds, TimeUnit.MILLISECONDS);
    }
    
    // A watcher is created and closed outside the monitor of this object, as the jetcd client calls the listener while it holds its own lock.
    private void watchFrom(final long revision) {
        // A listener gets the value of a key which is deleted, which the event of the deletion does not carry.
        WatchOption option = WatchOption.newBuilder()
                .withPrefix(prefix)
                .withPrevKV(true)
                .withRevision(revision)
                .build();
        Watch.Listener watchListener = new Listener();
        synchronized (this) {
            if (closed) {
                return;
            }
            current = watchListener;
        }
        Watcher newWatcher = watchClient.watch(prefix, option, watchListener);
        boolean stale;
        synchronized (this) {
            // The new watch may have ended already, and another one may have replaced it.
            stale = closed || current != watchListener;
            if (!stale) {
                watcher = newWatcher;
            }
        }
        if (stale) {
            newWatcher.close();
        }
    }
    
    private void scheduleRecovery() {
        try {
            recoveryExecutor.schedule(this::recover, RETRY_MILLISECONDS, TimeUnit.MILLISECONDS);
        } catch (final RejectedExecutionException ex) {
            log.debug("Elastic job: etcd registry center is closed, stop watching key: {}", key, ex);
        }
    }
    
    private void recover() {
        Watcher endedWatcher;
        synchronized (this) {
            if (closed) {
                return;
            }
            endedWatcher = watcher;
            watcher = null;
        }
        try {
            if (null != endedWatcher) {
                endedWatcher.close();
            }
            GetResponse response = read();
            reportDifferences(response.getKvs());
            watchFrom(response.getHeader().getRevision() + 1L);
            log.info("Elastic job: watch again for key: {}", key);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            restoreInterruptStatus(ex);
            if (isClosed()) {
                return;
            }
            log.warn("Elastic job: cannot watch again for key: {}, retry after {} milliseconds.", key, RETRY_MILLISECONDS, ex);
            scheduleRecovery();
        }
    }
    
    private void reportDifferences(final List<KeyValue> keyValues) {
        List<DataChangedEvent> events = new ArrayList<>();
        synchronized (this) {
            Map<ByteSequence, KeyValue> previousKeys = new LinkedHashMap<>(knownKeys);
            knownKeys.clear();
            keyValues.forEach(each -> knownKeys.put(each.getKey(), each));
            for (Entry<ByteSequence, KeyValue> entry : previousKeys.entrySet()) {
                if (!knownKeys.containsKey(entry.getKey())) {
                    events.add(toEvent(Type.DELETED, entry.getValue()));
                }
            }
            List<KeyValue> written = new ArrayList<>(keyValues);
            written.sort(Comparator.comparingLong(KeyValue::getModRevision));
            for (KeyValue each : written) {
                KeyValue previous = previousKeys.get(each.getKey());
                if (null == previous) {
                    events.add(toEvent(Type.ADDED, each));
                } else if (previous.getModRevision() != each.getModRevision()) {
                    events.add(toEvent(Type.UPDATED, each));
                }
            }
        }
        for (DataChangedEvent each : events) {
            if (isClosed()) {
                return;
            }
            try {
                report(each);
                // CHECKSTYLE:OFF
            } catch (final Exception ex) {
                // CHECKSTYLE:ON
                log.error("Elastic job: data listener failed to handle the event of key: {}", each.getKey(), ex);
            }
        }
    }
    
    private synchronized boolean isClosed() {
        return closed;
    }
    
    private void report(final DataChangedEvent event) {
        if (null != executor) {
            executor.execute(() -> listener.onChange(event));
        } else {
            listener.onChange(event);
        }
    }
    
    private DataChangedEvent toEvent(final Type type, final KeyValue keyValue) {
        return new DataChangedEvent(type, keyValue.getKey().toString(StandardCharsets.UTF_8), keyValue.getValue().toString(StandardCharsets.UTF_8));
    }
    
    private Type getType(final WatchEvent event) {
        switch (event.getEventType()) {
            case PUT:
                // The version counts the writes of a key since it was created. The previous value is only sent to watches which ask for it.
                return 1L == event.getKeyValue().getVersion() ? Type.ADDED : Type.UPDATED;
            case DELETE:
                return Type.DELETED;
            default:
                return Type.IGNORED;
        }
    }
    
    private static void restoreInterruptStatus(final Exception ex) {
        if (ex instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
    }
    
    private final class Listener implements Watch.Listener {
        
        @Override
        public void onNext(final WatchResponse response) {
            for (WatchEvent event : response.getEvents()) {
                Type type = getType(event);
                KeyValue keyValue = event.getKeyValue();
                synchronized (EtcdDataWatch.this) {
                    // A closed or replaced watch reports nothing any more.
                    if (this != current) {
                        return;
                    }
                    if (Type.DELETED == type) {
                        knownKeys.remove(keyValue.getKey());
                    } else {
                        knownKeys.put(keyValue.getKey(), keyValue);
                    }
                }
                KeyValue valued = Type.DELETED == type ? event.getPrevKV() : keyValue;
                report(new DataChangedEvent(type, keyValue.getKey().toString(StandardCharsets.UTF_8), valued.getValue().toString(StandardCharsets.UTF_8)));
            }
        }
        
        @Override
        public void onError(final Throwable throwable) {
            log.error("Watch error for key: {}", key, throwable);
        }
        
        // Called when the watch has ended, whether the registry center has closed it or not.
        @Override
        public void onCompleted() {
            synchronized (EtcdDataWatch.this) {
                if (this != current) {
                    return;
                }
                current = null;
            }
            log.warn("Elastic job: watch ended for key: {}, watch again.", key);
            scheduleRecovery();
        }
    }
}
