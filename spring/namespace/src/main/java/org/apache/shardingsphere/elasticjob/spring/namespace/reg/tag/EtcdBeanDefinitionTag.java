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

package org.apache.shardingsphere.elasticjob.spring.namespace.reg.tag;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Etcd bean definition tag.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class EtcdBeanDefinitionTag {
    
    public static final String SERVER_LISTS_ATTRIBUTE = "server-lists";
    
    public static final String NAMESPACE_ATTRIBUTE = "namespace";
    
    public static final String CONNECTION_TIMEOUT_MILLISECONDS_ATTRIBUTE = "connection-timeout-milliseconds";
    
    public static final String SESSION_TIMEOUT_MILLISECONDS_ATTRIBUTE = "session-timeout-milliseconds";
    
    public static final String USERNAME_ATTRIBUTE = "username";
    
    public static final String PASSWORD_ATTRIBUTE = "password";
    
    public static final String SSL_ATTRIBUTE = "ssl";
    
    public static final String AUTHORITY_ATTRIBUTE = "authority";
}
