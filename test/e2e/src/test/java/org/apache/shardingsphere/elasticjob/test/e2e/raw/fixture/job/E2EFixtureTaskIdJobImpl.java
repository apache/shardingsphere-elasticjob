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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job;

import lombok.Getter;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;

public final class E2EFixtureTaskIdJobImpl implements E2EFixtureJob {
    
    private final Collection<Integer> completedJobItems = new CopyOnWriteArraySet<>();
    
    @Getter
    private final List<String> taskIds = new CopyOnWriteArrayList<>();
    
    @Getter
    private volatile boolean completed;
    
    @Override
    public void foo(final ShardingContext shardingContext) {
        taskIds.add(shardingContext.getTaskId());
        completedJobItems.add(shardingContext.getShardingItem());
        completed = completedJobItems.size() == shardingContext.getShardingTotalCount();
    }
}
