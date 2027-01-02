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

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

/**
 * Etcd configuration.
 */
@RequiredArgsConstructor
@Getter
@Setter
public final class EtcdConfiguration {
    
    /**
     * Server list of etcd.
     *
     * <p>
     * Include IP addresses and ports,
     * Multiple IP address split by comma.
     * For example: http://host1:2379,http://host2:2379
     * </p>
     */
    @SuppressWarnings("JavadocLinkAsPlainText")
    private final String serverLists;
    
    /**
     * Namespace, the keys of the registry center are stored below {@code /namespace}.
     */
    private final String namespace;
    
    /**
     * Connection timeout milliseconds.
     */
    private long connectionTimeoutMilliseconds = 5000;
    
    /**
     * Session timeout milliseconds.
     *
     * <p>
     * The registry center holds a lease of this TTL which is kept alive until the registry center is closed,
     * and ephemeral nodes are attached to the lease, so they are removed when the registry center is closed or cannot reach etcd for longer than this timeout.
     * The TTL of an etcd lease is in whole seconds, so the timeout is rounded up to seconds.
     * </p>
     */
    private long sessionTimeoutMilliseconds = 30000;
    
    /**
     * Username for authentication.
     */
    private String username;
    
    /**
     * Password for authentication.
     */
    private String password;
    
    /**
     * Whether to connect with TLS, which is also done if an address of the server list starts with {@code https://}.
     * The certificate of the server is verified with the trust store of the JVM.
     */
    private boolean ssl;
    
    /**
     * Authority header for HTTP/2.
     */
    private String authority;
}
