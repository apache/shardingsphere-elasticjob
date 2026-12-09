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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.strategy;

import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.strategy.JobShardingStrategy;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.strategy.type.AverageAllocationJobShardingStrategy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public final class E2EFixtureJobShardingStrategy implements JobShardingStrategy {
    
    public static final String LABEL = "e2e-label";
    
    private static final Map<String, List<JobInstance>> SHARDING_JOB_INSTANCES = new ConcurrentHashMap<>();
    
    @Override
    public Map<JobInstance, List<Integer>> sharding(final List<JobInstance> jobInstances, final String jobName, final int shardingTotalCount) {
        SHARDING_JOB_INSTANCES.put(jobName, new ArrayList<>(jobInstances));
        List<JobInstance> labeledJobInstances = jobInstances.stream()
                .filter(each -> null != each.getLabels() && Arrays.asList(each.getLabels().split(",")).contains(LABEL)).collect(Collectors.toList());
        return new AverageAllocationJobShardingStrategy().sharding(labeledJobInstances, jobName, shardingTotalCount);
    }
    
    /**
     * Get job instances which participated in the latest sharding.
     *
     * @param jobName job name
     * @return job instances which participated in the latest sharding
     */
    public static List<JobInstance> getShardingJobInstances(final String jobName) {
        return SHARDING_JOB_INSTANCES.getOrDefault(jobName, Collections.emptyList());
    }
    
    @Override
    public String getType() {
        return "E2E-LABEL";
    }
}
