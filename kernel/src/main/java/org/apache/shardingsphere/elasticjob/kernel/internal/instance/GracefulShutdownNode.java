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

package org.apache.shardingsphere.elasticjob.kernel.internal.instance;

/**
 * Graceful shutdown node.
 *
 * <p>
 * The node of a job instance which shuts down gracefully. It is written before the instance node is removed,
 * so that the other instances know that the instance is still executing the sharding items it lists.
 * </p>
 */
public final class GracefulShutdownNode {
    
    public static final String ROOT = "graceful-shutdown";
    
    private static final String NODE = ROOT + "/%s";
    
    /**
     * Get graceful shutdown node path of a job instance.
     *
     * @param instanceId job instance ID
     * @return graceful shutdown node path
     */
    public String getNodePath(final String instanceId) {
        return String.format(NODE, instanceId);
    }
}
