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

package org.apache.shardingsphere.elasticjob.lifecycle.internal.operate;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import com.google.common.primitives.Ints;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.lifecycle.api.ShardingOperateAPI;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

/**
 * Sharding operate API implementation class.
 */
public final class ShardingOperateAPIImpl implements ShardingOperateAPI {
    
    private final CoordinatorRegistryCenter regCenter;
    
    public ShardingOperateAPIImpl(final CoordinatorRegistryCenter regCenter) {
        this.regCenter = regCenter;
    }
    
    @Override
    public void disable(final String jobName, final String item) {
        checkShardingItem(jobName, item);
        regCenter.persist(new JobNodePath(jobName).getShardingNodePath(item, "disabled"), "");
    }
    
    @Override
    public void enable(final String jobName, final String item) {
        // Without these checks the path would be the one of another node.
        Preconditions.checkArgument(!Strings.isNullOrEmpty(item) && !item.trim().isEmpty() && item.indexOf('/') < 0, "'%s' is not a sharding item.", item);
        JobNodePath jobNodePath = new JobNodePath(jobName);
        regCenter.remove(jobNodePath.getShardingNodePath(item, "disabled"));
        // Earlier versions accepted any item. A node which is not a number stops the job from reading its sharding items, so it is removed too.
        String itemPath = jobNodePath.getFullPath("sharding/" + item);
        if (!isNumber(item) && regCenter.isExisted(itemPath) && regCenter.getChildrenKeys(itemPath).isEmpty()) {
            regCenter.remove(itemPath);
        }
    }
    
    private void checkShardingItem(final String jobName, final String item) {
        String yamlContent = regCenter.getDirectly(new JobNodePath(jobName).getConfigNodePath());
        Preconditions.checkArgument(null != yamlContent, "Job '%s' has no configuration.", jobName);
        int shardingTotalCount = YamlEngine.unmarshal(yamlContent, JobConfigurationPOJO.class).getShardingTotalCount();
        // Other spellings of a number, such as '01', would be other nodes than the one of the item.
        Preconditions.checkArgument(isNumber(item) && Integer.parseInt(item) < shardingTotalCount,
                "'%s' is not a sharding item of job '%s', which has the items 0 to %s.", item, jobName, shardingTotalCount - 1);
    }
    
    private boolean isNumber(final String item) {
        Integer result = null == item ? null : Ints.tryParse(item);
        return null != result && result >= 0 && result.toString().equals(item);
    }
}
