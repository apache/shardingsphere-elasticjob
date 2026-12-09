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
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobAnnotationBuilderFixedRateMillisTest {
    
    @Test
    void assertGenerateJobConfigurationWithDefaultFixedRateMillis() {
        JobConfiguration actual = JobAnnotationBuilder.generateJobConfiguration(DefaultJob.class);
        assertEquals(0L, actual.getFixedRateMillis());
        assertFalse(actual.isSchedule());
    }
    
    @Test
    void assertGenerateJobConfigurationWithFixedRateMillis() {
        JobConfiguration actual = JobAnnotationBuilder.generateJobConfiguration(FixedRateJob.class);
        assertEquals(500L, actual.getFixedRateMillis());
        assertNull(actual.getCron());
        assertTrue(actual.isSchedule());
    }
    
    @Test
    void assertGenerateJobConfigurationWithCronAndWithoutFixedRateMillis() {
        JobConfiguration actual = JobAnnotationBuilder.generateJobConfiguration(CronJob.class);
        assertEquals("0/5 * * * * ?", actual.getCron());
        assertEquals(0L, actual.getFixedRateMillis());
    }
    
    @Test
    void assertGenerateJobConfigurationWithCronAndFixedRateMillis() {
        assertThrows(IllegalArgumentException.class, () -> JobAnnotationBuilder.generateJobConfiguration(CronAndFixedRateJob.class));
    }
    
    @Test
    void assertGenerateJobConfigurationWithNegativeFixedRateMillis() {
        assertThrows(IllegalArgumentException.class, () -> JobAnnotationBuilder.generateJobConfiguration(NegativeFixedRateJob.class));
    }
    
    @ElasticJobConfiguration(jobName = "default_fixed_rate_job", shardingTotalCount = 1)
    private static final class DefaultJob {
    }
    
    @ElasticJobConfiguration(jobName = "fixed_rate_job", shardingTotalCount = 1, fixedRateMillis = 500L)
    private static final class FixedRateJob {
    }
    
    @ElasticJobConfiguration(jobName = "cron_job", shardingTotalCount = 1, cron = "0/5 * * * * ?")
    private static final class CronJob {
    }
    
    @ElasticJobConfiguration(jobName = "cron_and_fixed_rate_job", shardingTotalCount = 1, cron = "0/5 * * * * ?", fixedRateMillis = 500L)
    private static final class CronAndFixedRateJob {
    }
    
    @ElasticJobConfiguration(jobName = "negative_fixed_rate_job", shardingTotalCount = 1, fixedRateMillis = -1L)
    private static final class NegativeFixedRateJob {
    }
}
