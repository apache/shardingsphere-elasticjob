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

package org.apache.shardingsphere.elasticjob.tracing.micrometer.listener;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/**
 * Gauges which one listener has registered.
 *
 * <p>
 * A meter registry keeps the first gauge which is registered with an ID, while a job which is created again has a new listener with new values.
 * So a listener replaces the gauge of an earlier one the first time it writes it, and removes only the gauges which are still its own.
 * </p>
 */
final class ListenerGauges {
    
    // The registration of each gauge of all listeners, guarded by itself. A registration does not refer to the meter registry, so that it is not kept alive.
    private static final Map<MeterRegistry, Map<String, Registration>> REGISTRATIONS = new WeakHashMap<>();
    
    private final MeterRegistry meterRegistry;
    
    // The gauges which this listener has registered, including those which a later listener has replaced, guarded by REGISTRATIONS.
    private final Set<String> keys = new HashSet<>();
    
    private boolean closed;
    
    ListenerGauges(final MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }
    
    /**
     * Register a gauge, unless this listener has registered it already, or a later listener has replaced it, or this listener is closed.
     *
     * @param key key of the gauge
     * @param registrar registers the gauge and returns its ID
     */
    void register(final String key, final Supplier<Meter.Id> registrar) {
        synchronized (REGISTRATIONS) {
            if (closed) {
                return;
            }
            Map<String, Registration> registrations = REGISTRATIONS.computeIfAbsent(meterRegistry, unused -> new HashMap<>());
            Registration current = registrations.get(key);
            // A gauge which was removed, also by a later listener which has been closed, is registered again.
            if (null != current && (this == current.owner || keys.contains(key))) {
                return;
            }
            if (null != current) {
                meterRegistry.remove(current.id);
            }
            registrations.put(key, new Registration(this, registrar.get()));
            keys.add(key);
        }
    }
    
    void remove(final Collection<String> removedKeys) {
        synchronized (REGISTRATIONS) {
            Map<String, Registration> registrations = REGISTRATIONS.get(meterRegistry);
            for (String each : new ArrayList<>(removedKeys)) {
                // The registration is gone if a later listener has replaced the gauge and removed it since.
                if (keys.remove(each) && registrations.containsKey(each) && this == registrations.get(each).owner) {
                    meterRegistry.remove(registrations.remove(each).id);
                }
            }
        }
    }
    
    void close() {
        synchronized (REGISTRATIONS) {
            closed = true;
            remove(keys);
        }
    }
    
    private static final class Registration {
        
        private final ListenerGauges owner;
        
        private final Meter.Id id;
        
        private Registration(final ListenerGauges owner, final Meter.Id id) {
            this.owner = owner;
            this.id = id;
        }
    }
}
