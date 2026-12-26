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

package org.apache.shardingsphere.elasticjob.kernel.internal.sharding;

import com.google.common.base.Strings;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;

/**
 * Fence of a sharding item: the fencing token of the latest assignment of the sharding item, and the job instance which the assignment is to.
 *
 * <p>
 * The token and the job instance are one registry center node, so that a reader never sees the token of one assignment with the job instance of another one.
 * A sharding item which a sharding has assigned to no job instance keeps a fence without a job instance, so that the executions of the previous one are fenced.
 * </p>
 */
@RequiredArgsConstructor
@Getter
public final class ItemFence {
    
    private final long fencingToken;
    
    private final String jobInstanceId;
    
    /**
     * Format the value of the fence node.
     *
     * @param fencingToken fencing token of the assignment
     * @param jobInstanceId job instance which the sharding item is assigned to
     * @return value of the fence node
     */
    public static String format(final long fencingToken, final String jobInstanceId) {
        return fencingToken + ":" + jobInstanceId;
    }
    
    /**
     * Read the fence of a sharding item.
     *
     * <p>
     * A job which was sharded before fences existed has no fence node, so the sharding assignment decides the job instance, with the token zero.
     * A sharding writes the fence before the instance node, so the fence is read again after the instance node, in case the sharding has assigned
     * the sharding item since the fence was read.
     * </p>
     *
     * @param jobNodeStorage job node storage
     * @param item sharding item
     * @return fence of the sharding item
     */
    static ItemFence read(final JobNodeStorage jobNodeStorage, final int item) {
        String value = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(item));
        if (!Strings.isNullOrEmpty(value)) {
            return parse(value);
        }
        String jobInstanceId = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(item));
        value = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(item));
        return Strings.isNullOrEmpty(value) ? new ItemFence(0L, jobInstanceId) : parse(value);
    }
    
    /**
     * Parse the value of a fence node.
     *
     * @param value value of the fence node, which is not empty
     * @return fence
     */
    public static ItemFence parse(final String value) {
        int separator = value.indexOf(':');
        return new ItemFence(Long.parseLong(value.substring(0, separator)), value.substring(separator + 1));
    }
}
