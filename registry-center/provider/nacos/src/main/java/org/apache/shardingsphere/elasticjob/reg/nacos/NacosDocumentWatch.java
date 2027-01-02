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

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEvent.Type;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Listener of a key of a {@link NacosDocument} and of the nodes under it.
 */
@RequiredArgsConstructor
@Slf4j
final class NacosDocumentWatch {
    
    @Getter
    private final String key;
    
    private final DataChangedEventListener listener;
    
    private final Executor executor;
    
    // Report what differs between two versions. Versions may be skipped, so a node removed and created again in between is reported as removed and added.
    void changed(final NacosDocumentContent previous, final NacosDocumentContent current) {
        boolean sameConfig = Objects.equals(previous.getEpoch(), current.getEpoch());
        for (Entry<String, NacosNode> entry : findWatchedNodes(previous).entrySet()) {
            NacosNode node = current.getNodes().get(entry.getKey());
            if (null == node || isCreatedAgain(entry.getValue(), node, sameConfig)) {
                dispatch(new DataChangedEvent(Type.DELETED, entry.getKey(), entry.getValue().getValue()));
            }
        }
        for (Entry<String, NacosNode> entry : findWatchedNodes(current).entrySet()) {
            NacosNode node = previous.getNodes().get(entry.getKey());
            if (null == node || isCreatedAgain(node, entry.getValue(), sameConfig)) {
                dispatch(new DataChangedEvent(Type.ADDED, entry.getKey(), entry.getValue().getValue()));
            } else if (node.getModified() != entry.getValue().getModified()) {
                dispatch(new DataChangedEvent(Type.UPDATED, entry.getKey(), entry.getValue().getValue()));
            }
        }
    }
    
    private boolean isCreatedAgain(final NacosNode previous, final NacosNode current, final boolean sameConfig) {
        return !sameConfig || previous.getCreated() != current.getCreated();
    }
    
    private Map<String, NacosNode> findWatchedNodes(final NacosDocumentContent content) {
        if ("/".equals(key)) {
            return content.getNodes();
        }
        Map<String, NacosNode> result = new LinkedHashMap<>();
        NacosNode node = content.getNodes().get(key);
        if (null != node) {
            result.put(key, node);
        }
        result.putAll(NacosDocumentContent.descendantsOf(content.getNodes(), key + "/"));
        return result;
    }
    
    private void dispatch(final DataChangedEvent event) {
        try {
            executor.execute(() -> listener.onChange(event));
        } catch (final RejectedExecutionException ex) {
            log.debug("Elastic job: the listener of {} is shut down.", key, ex);
        }
    }
}
