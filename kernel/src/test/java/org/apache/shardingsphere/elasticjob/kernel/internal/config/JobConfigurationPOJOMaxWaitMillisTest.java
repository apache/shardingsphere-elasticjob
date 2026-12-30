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
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class JobConfigurationPOJOMaxWaitMillisTest {
    
    @Test
    void assertMaxWaitMillisSurvivesRoundTrip() {
        JobConfiguration original = JobConfiguration.newBuilder("test_job", 1).maxWaitMillis(12345L).build();
        
        JobConfigurationPOJO pojo = JobConfigurationPOJO.fromJobConfiguration(original);
        assertEquals(12345L, pojo.getMaxWaitMillis(), "POJO should preserve maxWaitMillis when converting from JobConfiguration");
        
        JobConfiguration roundTripped = pojo.toJobConfiguration();
        assertEquals(12345L, roundTripped.getMaxWaitMillis(), "maxWaitMillis should survive a full round trip through JobConfigurationPOJO");
    }
    
    @Test
    void assertDefaultMaxWaitMillisIsLeftOutOfYaml() {
        JobConfigurationPOJO pojo = JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 1).build());
        String yaml = YamlEngine.marshal(pojo);
        assertFalse(yaml.contains("maxWaitMillis"), yaml);
        assertEquals(60_000L, YamlEngine.unmarshal(yaml, JobConfigurationPOJO.class).toJobConfiguration().getMaxWaitMillis());
    }
    
    @Test
    void assertNonDefaultMaxWaitMillisIsStoredInYaml() {
        String yaml = YamlEngine.marshal(JobConfigurationPOJO.fromJobConfiguration(JobConfiguration.newBuilder("test_job", 1).maxWaitMillis(12345L).build()));
        assertEquals(12345L, YamlEngine.unmarshal(yaml, JobConfigurationPOJO.class).toJobConfiguration().getMaxWaitMillis());
    }
}
