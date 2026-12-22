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

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * A change of a {@link NacosDocumentContent} in the making.
 */
final class NacosDocumentDraft {
    
    private static final int MAX_REAPED_SESSIONS = 100;
    
    private final NacosDocumentContent base;
    
    private final long revision;
    
    private final NavigableMap<String, NacosNode> nodes;
    
    private final Set<String> reaped;
    
    private long sequence;
    
    NacosDocumentDraft(final NacosDocumentContent base) {
        this.base = base;
        revision = base.getRevision() + 1L;
        nodes = new TreeMap<>(base.getNodes());
        reaped = new LinkedHashSet<>(base.getReaped());
        sequence = base.getSequence();
    }
    
    boolean contains(final String key) {
        return nodes.containsKey(key);
    }
    
    // A node keeps its owner when it is written again, as a ZooKeeper node stays ephemeral.
    void put(final String key, final String value) {
        NacosNode previous = nodes.get(key);
        put(key, value, null == previous ? null : previous.getOwner());
    }
    
    void put(final String key, final String value, final String owner) {
        NacosNode previous = nodes.get(key);
        nodes.put(key, new NacosNode(value, null == previous ? revision : previous.getCreated(), revision, owner));
    }
    
    // The value of the node, or null if the node does not exist.
    String getValue(final String key) {
        NacosNode node = nodes.get(key);
        return null == node ? null : node.getValue();
    }
    
    // Sets the value only if the current value is the expected one, which is checked against the base content of this draft.
    boolean compareAndSet(final String key, final String expectedValue, final String value, final String owner) {
        if (!Objects.equals(expectedValue, getValue(key))) {
            return false;
        }
        NacosNode previous = nodes.get(key);
        put(key, value, null == previous ? owner : previous.getOwner());
        return true;
    }
    
    // Removes the node only if its current value is the expected one.
    boolean compareAndRemove(final String key, final String expectedValue) {
        if (null == expectedValue || !expectedValue.equals(getValue(key))) {
            return false;
        }
        remove(key);
        return true;
    }
    
    String putSequential(final String keyPrefix, final String value, final String owner) {
        String result = keyPrefix + String.format("%010d", ++sequence);
        put(result, value, owner);
        return result;
    }
    
    void removeOwnedBy(final String session) {
        nodes.values().removeIf(each -> session.equals(each.getOwner()));
    }
    
    // Removes the ephemeral nodes of expired sessions and records the sessions, so that a client which is still alive learns about it.
    void expire(final Set<String> sessions) {
        sessions.forEach(this::removeOwnedBy);
        reaped.addAll(sessions);
        Iterator<String> oldest = reaped.iterator();
        while (reaped.size() > MAX_REAPED_SESSIONS) {
            oldest.next();
            oldest.remove();
        }
    }
    
    // Removes the node and all nodes under it.
    void remove(final String key) {
        nodes.remove(key);
        NacosDocumentContent.descendantsOf(nodes, key + "/").clear();
    }
    
    NacosDocumentContent build() {
        return NacosDocumentContent.create(null == base.getEpoch() ? UUID.randomUUID().toString() : base.getEpoch(), revision, sequence, nodes, reaped);
    }
}
