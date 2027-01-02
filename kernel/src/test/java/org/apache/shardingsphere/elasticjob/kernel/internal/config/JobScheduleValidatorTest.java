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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.TimeZone;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JobScheduleValidatorTest {
    
    @ParameterizedTest
    @NullAndEmptySource
    void assertDefaultTimeZone(final String timeZone) {
        assertThat(JobScheduleValidator.parseTimeZone(timeZone), is(TimeZone.getDefault()));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"Not/AZone", "PST", "Asia/Shanghai ", "+08:00"})
    void assertRejectUnknownTimeZone(final String timeZone) {
        assertThrows(IllegalArgumentException.class, () -> JobScheduleValidator.parseTimeZone(timeZone));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"GMT+08:00 ", "GMT ", "GMT+8:0", "GMT+24:00", "GMT+08.00", "GMTfoo"})
    void assertParseTimeZoneWithMalformedGmtOffset(final String timeZone) {
        assertThrows(IllegalArgumentException.class, () -> JobScheduleValidator.parseTimeZone(timeZone));
    }
    
    @ParameterizedTest
    @CsvSource({"GMT,0", "GMT0,0", "GMT+0,0", "GMT-00:00,0", "GMT+8,480", "GMT+08:00,480", "GMT+0830,510", "GMT-3:30,-210", "GMT-5,-300"})
    void assertParseTimeZone(final String timeZone, final int offsetMinutes) {
        assertThat(JobScheduleValidator.parseTimeZone(timeZone).getRawOffset(), is(offsetMinutes * 60 * 1000));
    }
    
    @Test
    void assertCheckCronSupportedWithQuartzLoadedWithGregorianCalendar() {
        assertDoesNotThrow(() -> JobScheduleValidator.checkCronSupported(new GregorianCalendar().get(Calendar.YEAR) + 100));
    }
    
    @Test
    void assertCheckCronSupportedWithQuartzLoadedWithImperialCalendar() {
        // The maximum year of Quartz is the year of the era plus 100 then.
        IllegalStateException actual = assertThrows(IllegalStateException.class, () -> JobScheduleValidator.checkCronSupported(108));
        assertThat(actual.getMessage(), containsString("default format locale"));
    }
}
