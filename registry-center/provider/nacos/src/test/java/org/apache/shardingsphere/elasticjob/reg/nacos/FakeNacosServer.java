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
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.pojo.Instance;
import com.alibaba.nacos.common.utils.MD5Utils;
import lombok.Setter;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-memory stand-in for a Nacos server with its config and naming services, shared by the clients of a test.
 */
final class FakeNacosServer {
    
    private final Map<String, String> configs = new HashMap<>();
    
    private final Map<Listener, String> listeners = new LinkedHashMap<>();
    
    private final Map<Listener, ConfigService> listenerOwners = new HashMap<>();
    
    private final List<ConfigService> pausedClients = new CopyOnWriteArrayList<>();
    
    // As over gRPC, one client has at most one instance of a service.
    private final Map<NamingService, Instance> instances = new LinkedHashMap<>();
    
    @Setter
    private boolean available = true;
    
    @Setter
    private boolean rejectingChanges;
    
    @Setter
    private boolean rejectingRegistrations;
    
    ConfigService createClient() {
        return Mockito.mock(ConfigService.class, this::answer);
    }
    
    NamingService createNamingClient() {
        return Mockito.mock(NamingService.class, this::answerNaming);
    }
    
    // Drop what the server holds for a client, as when its process is gone.
    synchronized void disconnect(final NamingService client) {
        instances.remove(client);
    }
    
    synchronized int countInstances() {
        return instances.size();
    }
    
    private synchronized Object answerNaming(final InvocationOnMock invocation) throws NacosException {
        NamingService client = (NamingService) invocation.getMock();
        switch (invocation.getMethod().getName()) {
            case "registerInstance":
                if (rejectingRegistrations) {
                    throw new NacosException(NacosException.NO_RIGHT, "Rejected");
                }
                if (!available) {
                    throw new NacosException(NacosException.CLIENT_DISCONNECT, "Client not connected");
                }
                instances.put(client, invocation.getArgument(2));
                return null;
            case "deregisterInstance":
                instances.remove(client);
                return null;
            case "getAllInstances":
                if (!available) {
                    throw new NacosException(NacosException.CLIENT_DISCONNECT, "Client not connected");
                }
                return new ArrayList<>(instances.values());
            case "getServerStatus":
                return available ? "UP" : "DOWN";
            default:
                return null;
        }
    }
    
    // Stop notifying the listeners of a client, as when the notification is on its way.
    void pauseNotifications(final ConfigService client) {
        pausedClients.add(client);
    }
    
    // Deliver the latest content to the listeners of a client, which merges the changes made in between.
    void resumeNotifications(final ConfigService client) {
        pausedClients.remove(client);
        for (Entry<Listener, String> entry : snapshotListeners().entrySet()) {
            if (client == listenerOwners.get(entry.getKey())) {
                entry.getKey().receiveConfigInfo(read(entry.getValue()));
            }
        }
    }
    
    synchronized String read(final String name) {
        return configs.get(name);
    }
    
    synchronized String read(final String dataId, final String group) {
        return configs.get(group + "/" + dataId);
    }
    
    // Write without compare-and-set and without telling anybody.
    synchronized void overwrite(final String dataId, final String group, final String content) {
        configs.put(group + "/" + dataId, content);
    }
    
    // Write without compare-and-set, then tell the listeners as the server does.
    void overwriteAndNotify(final String dataId, final String group, final String content) {
        overwrite(dataId, group, content);
        notifyListeners(group + "/" + dataId);
    }
    
    private Object answer(final InvocationOnMock invocation) {
        ConfigService client = (ConfigService) invocation.getMock();
        switch (invocation.getMethod().getName()) {
            case "getConfig":
                return available ? read(invocation.getArgument(0), invocation.getArgument(1)) : null;
            case "publishConfigCas":
                return publish(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
            case "removeConfig":
                remove(invocation.getArgument(1) + "/" + invocation.<String>getArgument(0));
                return true;
            case "addListener":
                addListener(client, invocation.getArgument(1) + "/" + invocation.<String>getArgument(0), invocation.getArgument(2));
                return null;
            case "removeListener":
                removeListener(invocation.getArgument(2));
                return null;
            case "getServerStatus":
                return available ? "UP" : "DOWN";
            default:
                return null;
        }
    }
    
    private boolean publish(final String dataId, final String group, final String content, final String casMd5) {
        String name = group + "/" + dataId;
        synchronized (this) {
            String previous = configs.get(name);
            // As Nacos, which creates a missing config whatever the expected digest is.
            if (!available || rejectingChanges || null != previous && !MD5Utils.md5Hex(previous, "UTF-8").equals(casMd5)) {
                return false;
            }
            configs.put(name, content);
        }
        notifyListeners(name);
        return true;
    }
    
    private void remove(final String name) {
        synchronized (this) {
            configs.remove(name);
        }
        notifyListeners(name);
    }
    
    private synchronized void addListener(final ConfigService client, final String name, final Listener listener) {
        listeners.put(listener, name);
        listenerOwners.put(listener, client);
    }
    
    private synchronized void removeListener(final Listener listener) {
        listeners.remove(listener);
        listenerOwners.remove(listener);
    }
    
    synchronized int countListeners() {
        return listeners.size();
    }
    
    private synchronized Map<Listener, String> snapshotListeners() {
        return new LinkedHashMap<>(listeners);
    }
    
    private void notifyListeners(final String name) {
        List<Listener> notified = new ArrayList<>();
        for (Entry<Listener, String> entry : snapshotListeners().entrySet()) {
            if (name.equals(entry.getValue()) && !pausedClients.contains(listenerOwners.get(entry.getKey()))) {
                notified.add(entry.getKey());
            }
        }
        notified.forEach(each -> each.receiveConfigInfo(read(name)));
    }
}
