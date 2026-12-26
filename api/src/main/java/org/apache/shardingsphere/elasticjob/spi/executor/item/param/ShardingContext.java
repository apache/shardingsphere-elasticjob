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
     * It is the token of the latest assignment of the sharding item to a job instance when the execution reads it, and it is larger than the token of every earlier
     * assignment of the sharding item. The sharding item is assigned again by resharding, which assigns all the sharding items of the job again, by failover, which
     * assigns the sharding item which fails over, by the rotation of a job with a single sharding item and the {@code SINGLE_SHARDING_BALANCE} sharding strategy,
     * and by a job instance which takes back a sharding item which the sharding has assigned to it and another job instance holds.
     * An execution reads the token when its run gets its sharding items, and a misfired execution reads it again when it starts. Executions under the same
     * assignment carry the same token. A downstream system which has received a larger token for the sharding item must reject a write carrying a smaller one,
     * because that write comes from an execution of an assignment which the job has replaced. It must not reject a write because its token is equal.
     * </p>
     *
     * <p>
     * The tokens of different sharding items are not comparable, as an assignment may concern some of the sharding items only, as a failover does. A downstream system
     * keeps the largest token of each sharding item, not of the job. The token is zero for a sharding item whose latest assignment was made by a version of
     * ElasticJob which has no fencing tokens.
     * </p>
     */
    private final long fencingToken;
}
