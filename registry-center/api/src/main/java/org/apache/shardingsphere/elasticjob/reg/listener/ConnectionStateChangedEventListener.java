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

package org.apache.shardingsphere.elasticjob.reg.listener;

import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

/**
 * Connection state changed event listener.
 */
public interface ConnectionStateChangedEventListener {
    
    enum State {
        
        CONNECTED,
        
        RECONNECTED,
        
        UNAVAILABLE,
        
        /**
         * The session is lost, or may be lost soon, so other clients may see the ephemeral nodes of this client disappear. {@link #UNAVAILABLE} only says that the
         * connection is interrupted.
         */
        LOST
    }
    
    /**
     * Invoke if connection state of registry center changed.
     *
     * @param registryCenter registry center
     * @param newState new state
     */
    void onStateChanged(CoordinatorRegistryCenter registryCenter, State newState);
}
