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

import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.pojo.Instance;
import com.alibaba.nacos.api.utils.NetUtils;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.exception.RegExceptionHandler;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Session of a Nacos registry center, which owns its ephemeral nodes.
 *
 * <p>Nacos has no ephemeral configs, so each session is an ephemeral instance of a Nacos service, which the server removes
 * once the process is gone or its connection is lost. Another client removes the ephemeral nodes of a session which has been
 * missing for the session timeout, as ZooKeeper does when a session expires.</p>
 */
@Slf4j
final class NacosSessions {
    
    static final String SERVICE_NAME = "elasticjob-session";
    
    private static final String SESSION_METADATA_KEY = "session";
    
    private final NamingService namingService;
    
    private final String group;
    
    private final Map<String, Long> missingSince = new HashMap<>();
    
    @Getter
    private volatile String id = UUID.randomUUID().toString();
    
    private boolean registered;
    
    private int port;
    
    NacosSessions(final NamingService namingService, final String group) {
        this.namingService = namingService;
        this.group = group;
    }
    
    synchronized void register() {
        if (!registered) {
            registered = registerInstance();
        }
    }
    
    // Gives up an expired session for a new one.
    synchronized void renew() {
        if (registered) {
            deregisterInstance();
        }
        id = UUID.randomUUID().toString();
        port = 0;
        if (registered) {
            try {
                registered = registerInstance();
            } catch (final RegException ex) {
                // The jobs must register again nevertheless, and the check of the session registers it once it is missed.
                registered = false;
                log.warn("Elastic job: cannot register the new nacos session yet.", ex);
            }
        }
    }
    
    synchronized void deregister() {
        if (registered) {
            deregisterInstance();
            registered = false;
        }
    }
    
    synchronized void forgetMissingSessions() {
        missingSince.clear();
    }
    
    /**
     * Find the sessions among the owners of ephemeral nodes which have been missing for the timeout.
     * Nothing is judged while the list of sessions cannot be trusted, which is the case when this registered session is not in it.
     *
     * @param owners owners of ephemeral nodes
     * @param timeoutMilliseconds how long a session may be missing
     * @return expired sessions
     */
    synchronized Set<String> findExpiredSessions(final Set<String> owners, final long timeoutMilliseconds) {
        Set<String> alive;
        try {
            alive = namingService.getAllInstances(SERVICE_NAME, group, false).stream().map(each -> each.getMetadata().get(SESSION_METADATA_KEY)).collect(Collectors.toSet());
        } catch (final NacosException ex) {
            RegExceptionHandler.handleException(ex);
            return Collections.emptySet();
        }
        if (registered && !alive.contains(id)) {
            missingSince.clear();
            registered = registerInstance();
            return Collections.emptySet();
        }
        long now = System.currentTimeMillis();
        missingSince.keySet().retainAll(owners);
        missingSince.keySet().removeAll(alive);
        owners.stream().filter(each -> !id.equals(each) && !alive.contains(each)).forEach(each -> missingSince.putIfAbsent(each, now));
        return missingSince.entrySet().stream().filter(each -> now - each.getValue() >= timeoutMilliseconds).map(Entry::getKey).collect(Collectors.toSet());
    }
    
    /**
     * Keep the sessions which are still missing, judged on the latest instances.
     *
     * @param sessions sessions judged to be expired
     * @return sessions which are still missing, none if the instances cannot be read
     */
    synchronized Set<String> retainMissing(final Set<String> sessions) {
        try {
            Set<String> alive = namingService.getAllInstances(SERVICE_NAME, group, false).stream().map(each -> each.getMetadata().get(SESSION_METADATA_KEY)).collect(Collectors.toSet());
            if (registered && !alive.contains(id)) {
                missingSince.clear();
                registered = registerInstance();
                return Collections.emptySet();
            }
            Set<String> result = new HashSet<>(sessions);
            result.removeAll(alive);
            return result;
        } catch (final NacosException ex) {
            RegExceptionHandler.handleException(ex);
            return Collections.emptySet();
        }
    }
    
    // Returns whether the session is registered with the naming client, whose cache registers it once connected.
    private boolean registerInstance() {
        try {
            if (0 == port) {
                port = choosePort();
            }
        } catch (final NacosException ex) {
            if (NacosException.CLIENT_DISCONNECT == ex.getErrCode()) {
                // The instance was never passed to the naming client, so it cannot register it once connected. Leave the session unregistered and try again later.
                log.debug("Elastic job: cannot choose a port for the nacos session while disconnected.", ex);
                return false;
            }
            throw new RegException(new IllegalStateException("Cannot register the nacos session.", ex));
        }
        try {
            namingService.registerInstance(SERVICE_NAME, group, createInstance());
            return true;
        } catch (final NacosException ex) {
            // The naming client registers the instance once connected, unless the server refuses it.
            if (NacosException.CLIENT_DISCONNECT != ex.getErrCode()) {
                throw new RegException(new IllegalStateException("Cannot register the nacos session.", ex));
            }
            RegExceptionHandler.handleException(ex);
            return true;
        }
    }
    
    private void deregisterInstance() {
        try {
            namingService.deregisterInstance(SERVICE_NAME, group, createInstance());
        } catch (final NacosException ex) {
            RegExceptionHandler.handleException(ex);
        }
    }
    
    // The port only tells the sessions on one host apart, so it must not be one of another session of this host.
    private int choosePort() throws NacosException {
        String ip = NetUtils.localIp();
        Set<Integer> occupied = namingService.getAllInstances(SERVICE_NAME, group, false).stream()
                .filter(each -> ip.equals(each.getIp()) && !id.equals(each.getMetadata().get(SESSION_METADATA_KEY))).map(Instance::getPort).collect(Collectors.toSet());
        int result = 1 + Math.floorMod(id.hashCode(), 65535);
        for (int i = 0; i < 65535 && occupied.contains(result); i++) {
            result = result % 65535 + 1;
        }
        return result;
    }
    
    private Instance createInstance() {
        Instance result = new Instance();
        result.setIp(NetUtils.localIp());
        result.setPort(0 == port ? 1 + Math.floorMod(id.hashCode(), 65535) : port);
        result.addMetadata(SESSION_METADATA_KEY, id);
        return result;
    }
}
