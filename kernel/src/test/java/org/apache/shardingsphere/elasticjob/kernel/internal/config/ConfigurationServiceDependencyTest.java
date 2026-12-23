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

package org.apache.shardingsphere.elasticjob.kernel.internal.config;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.api.JobDependencyMode;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConfigurationServiceDependencyTest {
    
    private static final String JOB_CLASS_NAME = "org.apache.shardingsphere.elasticjob.kernel.api.script.api.ScriptJob";
    
    private final Map<String, String> registry = new ConcurrentHashMap<>();
    
    private CoordinatorRegistryCenter regCenter;
    
    @BeforeEach
    void setUp() {
        regCenter = mock(CoordinatorRegistryCenter.class);
        when(regCenter.get(anyString())).thenAnswer(invocation -> registry.get(invocation.getArgument(0)));
        when(regCenter.getDirectly(anyString())).thenAnswer(invocation -> registry.get(invocation.getArgument(0)));
        when(regCenter.isExisted(anyString())).thenAnswer(invocation -> isExisted(invocation.getArgument(0)));
        when(regCenter.getChildrenKeys(anyString())).thenAnswer(invocation -> getChildrenKeys(invocation.getArgument(0)));
        doAnswer(invocation -> {
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(regCenter).persist(anyString(), anyString());
        doAnswer(invocation -> {
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(regCenter).update(anyString(), anyString());
        doAnswer(invocation -> {
            String path = invocation.getArgument(0);
            registry.keySet().removeIf(each -> each.equals(path) || each.startsWith(path + "/"));
            return null;
        }).when(regCenter).remove(anyString());
    }
    
    private boolean isExisted(final String path) {
        return registry.keySet().stream().anyMatch(each -> each.equals(path) || each.startsWith(path + "/"));
    }
    
    private List<String> getChildrenKeys(final String path) {
        String prefix = "/".equals(path) ? "/" : path + "/";
        return registry.keySet().stream().filter(each -> each.startsWith(prefix)).map(each -> each.substring(prefix.length()).split("/")[0])
                .distinct().collect(Collectors.toList());
    }
    
    private void persistConfig(final JobConfiguration jobConfig) {
        registry.put(new JobNodePath(jobConfig.getJobName()).getConfigNodePath(), YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(jobConfig)));
    }
    
    @Test
    void assertJobDependingOnJobSetUpAtSameTimeIsRefusedAndRemoved() {
        // job_a is set up while job_b is being stored, so it depends on job_b, which is found when job_b is validated again.
        doAnswer(invocation -> {
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            persistConfig(JobConfiguration.newBuilder("job_a", 1).dependsOn("job_b").build());
            return null;
        }).when(regCenter).persist(eq("/job_b/config"), anyString());
        JobConfiguration jobB = JobConfiguration.newBuilder("job_b", 1).dependsOn("job_a").build();
        assertThrows(JobConfigurationException.class, () -> new ConfigurationService(regCenter, "job_b").setUpJobConfiguration(JOB_CLASS_NAME, jobB));
        // The configuration which was written is removed, with the root node of job_b which was created for it.
        assertFalse(isExisted("/job_b"));
        assertTrue(registry.containsKey("/job_a/config"));
    }
    
    @Test
    void assertJobInItemModeWithDifferentShardingTotalCountOfStoredDownstreamJobIsRefusedBeforeStored() {
        persistConfig(JobConfiguration.newBuilder("job_b", 2).dependsOn("job_a").dependencyMode(JobDependencyMode.ITEM).build());
        JobConfiguration jobA = JobConfiguration.newBuilder("job_a", 3).build();
        assertThrows(JobConfigurationException.class, () -> new ConfigurationService(regCenter, "job_a").setUpJobConfiguration(JOB_CLASS_NAME, jobA));
        assertFalse(isExisted("/job_a"));
    }
    
    @Test
    void assertStoredConfigurationIsRestoredWhenOverwriteFormsMismatchWithJobSetUpAtSameTime() {
        String previous = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("job_a", 2).build()));
        registry.put("/job_a/config", previous);
        registry.put("/job_a", JOB_CLASS_NAME);
        // job_b, in item mode with two sharding items, is set up while the overwrite of job_a with three sharding items is stored.
        doAnswer(invocation -> {
            registry.put(invocation.getArgument(0), invocation.getArgument(1));
            persistConfig(JobConfiguration.newBuilder("job_b", 2).dependsOn("job_a").dependencyMode(JobDependencyMode.ITEM).build());
            return null;
        }).when(regCenter).persist(eq("/job_a/config"), anyString());
        JobConfiguration candidate = JobConfiguration.newBuilder("job_a", 3).overwrite(true).build();
        assertThrows(JobConfigurationException.class, () -> new ConfigurationService(regCenter, "job_a").setUpJobConfiguration(JOB_CLASS_NAME, candidate));
        // The root node of job_a, which was there before, is kept, as the overwrite is refused.
        assertThat(registry.get("/job_a/config"), is(previous));
        assertThat(registry.get("/job_a"), is(JOB_CLASS_NAME));
    }
}
