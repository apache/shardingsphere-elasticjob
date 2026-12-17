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

import com.alibaba.nacos.common.utils.JacksonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map.Entry;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Content of a {@link NacosDocument}, which is never changed once created.
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
@Getter
final class NacosDocumentContent {
    
    private static final NacosDocumentContent MISSING = new NacosDocumentContent(null, null, 0L, 0L, Collections.emptyNavigableMap(), Collections.emptySet());
    
    /**
     * Content as stored on the server, {@code null} if the config does not exist.
     */
    private final String raw;
    
    /**
     * Identifies the config, a config created again after its removal gets another one.
     */
    private final String epoch;
    
    private final long revision;
    
    /**
     * Last number given to a sequential key.
     */
    private final long sequence;
    
    private final NavigableMap<String, NacosNode> nodes;
    
    /**
     * Sessions whose ephemeral nodes were removed as they expired, the oldest first.
     */
    private final Set<String> reaped;
    
    static NacosDocumentContent missing() {
        return MISSING;
    }
    
    static NacosDocumentContent parse(final String raw) {
        JsonNode root;
        try {
            root = JacksonUtils.toObj(raw);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Elastic job: ignore nacos config which is not valid JSON.", ex);
            return MISSING;
        }
        if (null == root || !root.hasNonNull("epoch") || !root.hasNonNull("revision") || !root.hasNonNull("sequence") || !root.hasNonNull("nodes") || !root.get("nodes").isObject()) {
            log.warn("Elastic job: ignore nacos config without epoch, revision, sequence or nodes.");
            return MISSING;
        }
        NavigableMap<String, NacosNode> nodes = new TreeMap<>();
        JsonNode nodesNode = root.get("nodes");
        for (Iterator<String> iterator = nodesNode.fieldNames(); iterator.hasNext();) {
            String key = iterator.next();
            JsonNode node = nodesNode.get(key);
            if (!node.hasNonNull("value") || !node.hasNonNull("created") || !node.hasNonNull("modified")) {
                log.warn("Elastic job: ignore nacos config with malformed node {}.", key);
                return MISSING;
            }
            String owner = node.hasNonNull("owner") ? node.get("owner").asText() : null;
            nodes.put(key, new NacosNode(node.get("value").asText(), node.get("created").asLong(), node.get("modified").asLong(), owner));
        }
        Set<String> reaped = new LinkedHashSet<>();
        if (root.has("reaped") && !root.get("reaped").isNull()) {
            if (!root.get("reaped").isArray()) {
                log.warn("Elastic job: ignore nacos config with malformed reaped sessions.");
                return MISSING;
            }
            root.get("reaped").forEach(each -> reaped.add(each.asText()));
        }
        return new NacosDocumentContent(raw, root.get("epoch").asText(), root.get("revision").asLong(), root.get("sequence").asLong(),
                Collections.unmodifiableNavigableMap(nodes), Collections.unmodifiableSet(reaped));
    }
    
    static NacosDocumentContent create(final String epoch, final long revision, final long sequence, final NavigableMap<String, NacosNode> nodes, final Set<String> reaped) {
        ObjectNode root = JacksonUtils.createEmptyJsonNode();
        root.put("epoch", epoch);
        root.put("revision", revision);
        root.put("sequence", sequence);
        ObjectNode nodesNode = root.putObject("nodes");
        for (Entry<String, NacosNode> entry : nodes.entrySet()) {
            ObjectNode node = nodesNode.putObject(entry.getKey());
            node.put("value", entry.getValue().getValue());
            node.put("created", entry.getValue().getCreated());
            node.put("modified", entry.getValue().getModified());
            if (null != entry.getValue().getOwner()) {
                node.put("owner", entry.getValue().getOwner());
            }
        }
        ArrayNode reapedNode = root.putArray("reaped");
        reaped.forEach(reapedNode::add);
        return new NacosDocumentContent(root.toString(), epoch, revision, sequence, Collections.unmodifiableNavigableMap(nodes), Collections.unmodifiableSet(reaped));
    }
    
    /**
     * Judge whether this content replaces another one. The content of one config only moves forward.
     *
     * @param other content to be replaced
     * @return this content is newer or not
     */
    boolean isNewerThan(final NacosDocumentContent other) {
        return null != raw && (null == other.raw || !epoch.equals(other.epoch) || revision > other.revision);
    }
    
    Set<String> findOwners() {
        return nodes.values().stream().map(NacosNode::getOwner).filter(Objects::nonNull).collect(Collectors.toSet());
    }
    
    String findValue(final String key) {
        NacosNode node = nodes.get(key);
        return null == node ? null : node.getValue();
    }
    
    /**
     * Get the names of the nodes directly under a key, which need no node of their own.
     *
     * @param key parent key
     * @return children names in reverse order
     */
    List<String> getChildrenKeys(final String key) {
        String prefix = "/".equals(key) ? "/" : key + "/";
        SortedSet<String> result = new TreeSet<>(Comparator.reverseOrder());
        for (String each : descendantsOf(nodes, prefix).keySet()) {
            String relativeKey = each.substring(prefix.length());
            int slashIndex = relativeKey.indexOf('/');
            result.add(-1 == slashIndex ? relativeKey : relativeKey.substring(0, slashIndex));
        }
        result.remove("");
        return new ArrayList<>(result);
    }
    
    static <T> SortedMap<String, T> descendantsOf(final NavigableMap<String, T> map, final String prefix) {
        return map.subMap(prefix, prefix + Character.MAX_VALUE);
    }
}
