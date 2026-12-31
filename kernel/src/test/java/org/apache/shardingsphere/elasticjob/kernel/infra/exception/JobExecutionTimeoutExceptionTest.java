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

package org.apache.shardingsphere.elasticjob.kernel.infra.exception;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Locale;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

class JobExecutionTimeoutExceptionTest {
    
    @Test
    void assertGetMessage() {
        assertThat(new JobExecutionTimeoutException("test_job", 1, 5000L).getMessage(), is("Execution of sharding item 1 of job 'test_job' timed out after 5000 milliseconds."));
    }
    
    @ParameterizedTest
    @CsvSource({"ar, EG", "fa, IR", "bn, BD"})
    void assertGetMessageUsesAsciiDigits(final String language, final String country) {
        Locale previousLocale = Locale.getDefault(Locale.Category.FORMAT);
        Locale.setDefault(Locale.Category.FORMAT, new Locale(language, country));
        try {
            assertThat(new JobExecutionTimeoutException("test_job", 1, 5000L).getMessage(),
                    is("Execution of sharding item 1 of job 'test_job' timed out after 5000 milliseconds."));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previousLocale);
        }
    }
    
    @Test
    void assertGetShardingItemAndTimeoutMillis() {
        JobExecutionTimeoutException actual = new JobExecutionTimeoutException("test_job", 1, 5000L);
        assertThat(actual.getShardingItem(), is(1));
        assertThat(actual.getTimeoutMillis(), is(5000L));
    }
}
