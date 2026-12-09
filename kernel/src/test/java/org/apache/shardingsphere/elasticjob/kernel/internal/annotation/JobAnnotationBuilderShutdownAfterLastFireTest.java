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

package org.apache.shardingsphere.elasticjob.kernel.internal.annotation;

import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobAnnotationBuilderShutdownAfterLastFireTest {
    
    @Test
    void assertGenerateJobConfigurationWithDefaultShutdownAfterLastFire() {
        assertFalse(JobAnnotationBuilder.generateJobConfiguration(DefaultJob.class).isShutdownAfterLastFire());
    }
    
    @Test
    void assertGenerateJobConfigurationWithShutdownAfterLastFire() {
        assertTrue(JobAnnotationBuilder.generateJobConfiguration(ShutdownAfterLastFireJob.class).isShutdownAfterLastFire());
    }
    
    @ElasticJobConfiguration(jobName = "default_shutdown_job", shardingTotalCount = 1, cron = "0 0 6-23 24 10 ? 2099")
    private static final class DefaultJob {
    }
    
    @ElasticJobConfiguration(jobName = "shutdown_after_last_fire_job", shardingTotalCount = 1, cron = "0 0 6-23 24 10 ? 2099", shutdownAfterLastFire = true)
    private static final class ShutdownAfterLastFireJob {
    }
}
