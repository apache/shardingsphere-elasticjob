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

package org.apache.shardingsphere.elasticjob.spi.executor.item.param;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.ToString;

/**
 * Sharding context.
 */
@RequiredArgsConstructor
@Getter
@ToString
public final class ShardingContext {
    
    private final String jobName;
    
    private final String taskId;
    
    private final int shardingTotalCount;
    
    private final String jobParameter;
    
    private final int shardingItem;
    
    private final String shardingParameter;
    
    /**
     * Fencing token of the sharding item.
     *
     * <p>
     * It increases whenever the sharding items of the job are assigned again, by resharding, by failover or by the rotation of a job with a single sharding
     * item and the {@code SINGLE_SHARDING_BALANCE} sharding strategy. An execution reads the token when its run gets its sharding items, and a misfired execution
     * reads it again when it starts. A token read after such an assignment is larger than one read before that assignment, and executions under the same
     * assignment carry the same token. A downstream system which has received a larger token for the sharding item must reject a write carrying a smaller one,
     * because that write comes from an execution which the job has taken away from its instance. It must not reject a write because its token is equal.
     * </p>
     */
    private final long fencingToken;
}
