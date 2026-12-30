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

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import io.etcd.jetcd.KV;
import io.etcd.jetcd.Watch;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledThreadPoolExecutor;

/**
 * Watches of the data listeners of a registry center.
 */
final class EtcdDataWatches {
    
    private final Map<String, List<EtcdDataWatch>> watches = new ConcurrentHashMap<>();
    
    private final ScheduledThreadPoolExecutor recoveryExecutor = new ScheduledThreadPoolExecutor(1,
            new ThreadFactoryBuilder().setNameFormat("ElasticJob-Etcd-Watch-Recovery-%d").setDaemon(true).build());
    
    void add(final String key, final KV kvClient, final Watch watchClient, final long timeoutMilliseconds, final DataChangedEventListener listener, final Executor executor) {
        EtcdDataWatch watch = new EtcdDataWatch(key, kvClient, watchClient, timeoutMilliseconds, recoveryExecutor, listener, executor);
        watch.start();
        watches.computeIfAbsent(key, k -> new ArrayList<>()).add(watch);
    }
    
    void remove(final String key) {
        List<EtcdDataWatch> removed = watches.remove(key);
        if (null != removed) {
            removed.forEach(EtcdDataWatch::close);
        }
    }
    
    void close() {
        recoveryExecutor.shutdownNow();
        watches.values().forEach(each -> each.forEach(EtcdDataWatch::close));
        watches.clear();
    }
}
