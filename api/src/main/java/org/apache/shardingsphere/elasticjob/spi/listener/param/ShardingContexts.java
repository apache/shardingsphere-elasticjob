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

package org.apache.shardingsphere.elasticjob.spi.listener.param;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;

import java.io.Serializable;
import java.util.Collections;
import java.util.Map;

/**
 * Sharding contexts.
 */
@RequiredArgsConstructor
@Getter
@ToString
public final class ShardingContexts implements Serializable {
    
    private static final long serialVersionUID = -4585977349142082152L;
    
    private final String taskId;
    
    private final String jobName;
    
    private final int shardingTotalCount;
    
    private final String jobParameter;
    
    private final Map<Integer, String> shardingItemParameters;
    
    private int jobEventSamplingCount;
    
    @Setter
    private int currentJobEventSamplingCount;
    
    @Setter
    private boolean allowSendJobEvent = true;
    
    // The fencing token of each sharding item, which is the token of the latest assignment of the sharding item at the time it was read.
    @Setter
    private Map<Integer, Long> fencingTokens = Collections.emptyMap();
    
    public ShardingContexts(final String taskId, final String jobName, final int shardingTotalCount, final String jobParameter,
                            final Map<Integer, String> shardingItemParameters, final int jobEventSamplingCount) {
        this.taskId = taskId;
        this.jobName = jobName;
        this.shardingTotalCount = shardingTotalCount;
        this.jobParameter = jobParameter;
        this.shardingItemParameters = shardingItemParameters;
        this.jobEventSamplingCount = jobEventSamplingCount;
    }
    
    /**
     * Get the fencing token of a sharding item.
     *
     * <p>
     * It is the token of the latest assignment of the sharding item which was read when the run got its sharding items. A misfired execution reads the tokens
     * again when it starts. For a job which does not depend on other jobs they replace the ones of the run, so the listeners of the run get the ones which
     * were read last. For a job which depends on other jobs they belong to the misfired execution only, and the listeners keep the ones which were read when the
     * run got its sharding items.
     * </p>
     *
     * @param shardingItem sharding item
     * @return fencing token of the sharding item, zero if it has none
     */
    public long getFencingToken(final int shardingItem) {
        return fencingTokens.getOrDefault(shardingItem, 0L);
    }
    
    /**
     * Create sharding context.
     * 
     * @param shardingItem sharding item
     * @return sharding context, which carries the fencing token of the sharding item
     */
    public ShardingContext createShardingContext(final int shardingItem) {
        return new ShardingContext(jobName, taskId, shardingTotalCount, jobParameter, shardingItem, shardingItemParameters.get(shardingItem), getFencingToken(shardingItem));
    }
}
