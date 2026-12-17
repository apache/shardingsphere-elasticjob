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

import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.config.listener.Listener;
import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.common.utils.MD5Utils;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.exception.RegExceptionHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * A part of the tree of keys, stored in one Nacos config which is only changed with compare-and-set.
 *
 * <p>The content is cached and kept current by a config listener, and only newer content replaces it,
 * so that neither a lagging server nor the local snapshot of the Nacos client brings back an older state.
 * The Nacos client allows no more than five identical requests per second, so the server is read at most every 250 milliseconds.</p>
 */
@Slf4j
final class NacosDocument {
    
    private static final long MIN_READ_INTERVAL_MILLISECONDS = 250L;
    
    private static final long MIN_CHANGE_TIMEOUT_MILLISECONDS = 10000L;
    
    private static final int MAX_CHANGE_TIMEOUTS = 6;
    
    // Twice the interval at which the connection is checked, so that a loss which outlasts it has been reported.
    private static final long MAX_UNREPORTED_CONNECTION_LOSS_MILLISECONDS = 2000L;
    
    private final ConfigService configService;
    
    private final String dataId;
    
    private final String group;
    
    private final long timeoutMilliseconds;
    
    private final Object changeMonitor = new Object();
    
    private final List<NacosDocumentWatch> watches = new ArrayList<>();
    
    private NacosDocumentContent content = NacosDocumentContent.missing();
    
    private Listener listener;
    
    private long lastReadMilliseconds;
    
    private boolean closed;
    
    // The registry center is closed, which ends the changes in progress, unlike an evicted document which is only no longer kept current.
    private boolean aborted;
    
    NacosDocument(final ConfigService configService, final String dataId, final String group, final long timeoutMilliseconds) {
        this.configService = configService;
        this.dataId = dataId;
        this.group = group;
        this.timeoutMilliseconds = timeoutMilliseconds;
    }
    
    synchronized NacosDocumentContent getContent() {
        subscribe();
        return content;
    }
    
    // The content known, without reading anything.
    synchronized NacosDocumentContent getKnownContent() {
        return content;
    }
    
    // The content from the server, unless it was read just before.
    synchronized NacosDocumentContent getLatestContent() {
        subscribe();
        read(MIN_READ_INTERVAL_MILLISECONDS);
        return content;
    }
    
    synchronized void addWatch(final NacosDocumentWatch watch) {
        subscribe();
        watches.add(watch);
    }
    
    synchronized void removeWatches(final String key) {
        watches.removeIf(each -> key.equals(each.getKey()));
    }
    
    synchronized boolean isWatched() {
        return !watches.isEmpty();
    }
    
    /**
     * Change the content, starting over from newer content if another client changed it first.
     *
     * @param change change to apply, which is applied again to newer content
     * @return the change is made, {@code false} if the server cannot be reached
     * @throws RegException if the server rejects the change until the timeout
     */
    boolean change(final Consumer<NacosDocumentDraft> change) {
        synchronized (changeMonitor) {
            long timeout = Math.max(MIN_CHANGE_TIMEOUT_MILLISECONDS, timeoutMilliseconds * 3L);
            long deadline = System.currentTimeMillis() + timeout;
            long lastDeadline = deadline + timeout * (MAX_CHANGE_TIMEOUTS - 1);
            NacosDocumentContent base = getContent();
            long disconnectedSince = 0L;
            while (true) {
                NacosDocumentDraft draft = new NacosDocumentDraft(base);
                try {
                    change.accept(draft);
                } catch (final RegException ex) {
                    // A check may only fail because the cached content is not the latest one.
                    NacosDocumentContent latest = readContent();
                    // Other clients may keep changing the content, so a check which fails is only tried again until the deadline.
                    if (latest == base || System.currentTimeMillis() >= deadline) {
                        throw ex;
                    }
                    base = latest;
                    continue;
                }
                // A change which does nothing is published too, which confirms that it started from the latest content.
                NacosDocumentContent next = draft.build();
                if (publish(base, next)) {
                    synchronized (this) {
                        accept(next);
                        lastReadMilliseconds = System.currentTimeMillis();
                    }
                    return true;
                }
                if (isAborted()) {
                    log.warn("Elastic job: stop changing config {} in group {} as the registry center is closed.", dataId, group);
                    return false;
                }
                if (!"UP".equals(configService.getServerStatus())) {
                    // A short loss of the connection goes unnoticed by the check of it, and giving up at once would lose the change without anybody knowing.
                    disconnectedSince = 0L == disconnectedSince ? System.currentTimeMillis() : disconnectedSince;
                    if (System.currentTimeMillis() - disconnectedSince >= MAX_UNREPORTED_CONNECTION_LOSS_MILLISECONDS || Thread.currentThread().isInterrupted()) {
                        // The connection state is reported to the job, as with the other registry centers.
                        log.warn("Elastic job: cannot reach nacos to change config {} in group {}.", dataId, group);
                        return false;
                    }
                } else {
                    disconnectedSince = 0L;
                    if (Thread.currentThread().isInterrupted()) {
                        throw new RegException(new InterruptedException(String.format("Interrupted while changing nacos config %s in group %s.", dataId, group)));
                    }
                    if (System.currentTimeMillis() >= deadline) {
                        throw new RegException(new IllegalStateException(String.format("Cannot change nacos config %s in group %s.", dataId, group)));
                    }
                }
                NacosDocumentContent newer = awaitNewerContent(base);
                if (newer != base) {
                    // Another client changed it first, which is no reason to give up.
                    deadline = Math.min(System.currentTimeMillis() + timeout, lastDeadline);
                }
                base = newer;
                if (isAborted()) {
                    log.warn("Elastic job: stop changing config {} in group {} as the registry center is closed.", dataId, group);
                    return false;
                }
            }
        }
    }
    
    private synchronized boolean isAborted() {
        return aborted;
    }
    
    private boolean publish(final NacosDocumentContent base, final NacosDocumentContent next) {
        try {
            return configService.publishConfigCas(dataId, group, next.getRaw(), MD5Utils.md5Hex(null == base.getRaw() ? "" : base.getRaw(), "UTF-8"));
        } catch (final NacosException ex) {
            RegExceptionHandler.handleException(ex);
            return false;
        }
    }
    
    // The content from the server, however recently it was read.
    private synchronized NacosDocumentContent readContent() {
        read(0L);
        return content;
    }
    
    private synchronized NacosDocumentContent awaitNewerContent(final NacosDocumentContent base) {
        // The same request is sent again only after the minimum read interval, as the Nacos client limits identical requests.
        while (base == content && !aborted) {
            long remaining = lastReadMilliseconds + MIN_READ_INTERVAL_MILLISECONDS - System.currentTimeMillis();
            if (remaining <= 0L) {
                read(MIN_READ_INTERVAL_MILLISECONDS);
                break;
            }
            try {
                wait(remaining);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return content;
    }
    
    private void subscribe() {
        if (null != listener || closed) {
            return;
        }
        Listener result = new Listener() {
            
            @Override
            public Executor getExecutor() {
                return null;
            }
            
            @Override
            public void receiveConfigInfo(final String raw) {
                notified(raw);
            }
        };
        try {
            configService.addListener(dataId, group, result);
            listener = result;
        } catch (final NacosException ex) {
            RegExceptionHandler.handleException(ex);
        }
        read(0L);
    }
    
    private synchronized void notified(final String raw) {
        if (closed) {
            return;
        }
        if (null != raw) {
            accept(NacosDocumentContent.parse(raw));
        } else if (null != content.getRaw()) {
            // The config is removed by someone else, as this registry center only empties it.
            replace(NacosDocumentContent.missing());
        }
    }
    
    private void read(final long minInterval) {
        long now = System.currentTimeMillis();
        if (now - lastReadMilliseconds < minInterval) {
            return;
        }
        lastReadMilliseconds = now;
        try {
            String raw = configService.getConfig(dataId, group, timeoutMilliseconds);
            if (null != raw) {
                accept(NacosDocumentContent.parse(raw));
            }
        } catch (final NacosException ex) {
            RegExceptionHandler.handleException(ex);
        }
    }
    
    private void accept(final NacosDocumentContent next) {
        if (next.isNewerThan(content)) {
            replace(next);
        }
    }
    
    private void replace(final NacosDocumentContent next) {
        NacosDocumentContent previous = content;
        content = next;
        // The events are submitted while holding the monitor, which keeps their order.
        watches.forEach(each -> each.changed(previous, next));
        notifyAll();
    }
    
    // Called when the registry center is closed, so that a change in progress stops at once.
    synchronized void abort() {
        aborted = true;
        notifyAll();
    }
    
    // The content is kept, as another thread may still be changing it.
    void close() {
        Listener removed;
        synchronized (this) {
            closed = true;
            watches.clear();
            removed = listener;
            listener = null;
            notifyAll();
        }
        // Outside the monitor, as the Nacos client may call the listener while holding the lock which removing it needs.
        if (null != removed) {
            configService.removeListener(dataId, group, removed);
        }
    }
}
