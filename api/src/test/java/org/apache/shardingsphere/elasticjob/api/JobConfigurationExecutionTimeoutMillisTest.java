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

package org.apache.shardingsphere.elasticjob.api;

import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JobConfigurationExecutionTimeoutMillisTest {
    
    @Test
    void assertBuildWithExecutionTimeoutMillis() {
        assertThat(JobConfiguration.newBuilder("test_job", 3).executionTimeoutMillis(5000L).build().getExecutionTimeoutMillis(), is(5000L));
    }
    
    @Test
    void assertBuildWithDefaultExecutionTimeoutMillis() {
        assertThat(JobConfiguration.newBuilder("test_job", 3).build().getExecutionTimeoutMillis(), is(0L));
    }
    
    @Test
    void assertBuildWithZeroExecutionTimeoutMillis() {
        assertThat(JobConfiguration.newBuilder("test_job", 3).executionTimeoutMillis(0L).build().getExecutionTimeoutMillis(), is(0L));
    }
    
    @Test
    void assertBuildWithNegativeExecutionTimeoutMillis() {
        assertThrows(IllegalArgumentException.class, () -> JobConfiguration.newBuilder("test_job", 3).executionTimeoutMillis(-1L).build());
    }
}
