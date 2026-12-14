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

import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.UUID;

/**
 * A change of a {@link NacosDocumentContent} in the making.
 */
final class NacosDocumentDraft {
    
    private final NacosDocumentContent base;
    
    private final long revision;
    
    private final NavigableMap<String, NacosNode> nodes;
    
    private long sequence;
    
    NacosDocumentDraft(final NacosDocumentContent base) {
        this.base = base;
        revision = base.getRevision() + 1L;
        nodes = new TreeMap<>(base.getNodes());
        sequence = base.getSequence();
    }
    
    boolean contains(final String key) {
        return nodes.containsKey(key);
    }
    
    void put(final String key, final String value) {
        NacosNode previous = nodes.get(key);
        nodes.put(key, new NacosNode(value, null == previous ? revision : previous.getCreated(), revision));
    }
    
    String putSequential(final String keyPrefix, final String value) {
        String result = keyPrefix + String.format("%010d", ++sequence);
        put(result, value);
        return result;
    }
    
    // Removes the node and all nodes under it.
    void remove(final String key) {
        nodes.remove(key);
        NacosDocumentContent.descendantsOf(nodes, key + "/").clear();
    }
    
    NacosDocumentContent build() {
        return NacosDocumentContent.create(null == base.getEpoch() ? UUID.randomUUID().toString() : base.getEpoch(), revision, sequence, nodes);
    }
}
