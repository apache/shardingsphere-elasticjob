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

package org.apache.shardingsphere.elasticjob.kernel.infra.util;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;

import java.util.Locale;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.sameInstance;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;

class WaitTimeoutNotifierTest {
    
    private static final String EXPECTED_MESSAGE = "Job 'job' waited more than 1000 ms for sharding to complete; giving up to avoid indefinite blocking.";
    
    @Test
    void assertNotifyTimeoutWithoutJobErrorHandlerType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).maxWaitMillis(1000L).build();
        try (MockedStatic<TypedSPILoader> mockedStatic = mockStatic(TypedSPILoader.class)) {
            assertDoesNotThrow(() -> WaitTimeoutNotifier.notifyTimeout("job", jobConfig, "sharding to complete"));
            mockedStatic.verifyNoInteractions();
        }
    }
    
    @Test
    void assertNotifyTimeoutWithBlankJobErrorHandlerType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).maxWaitMillis(1000L).jobErrorHandlerType(" , ").build();
        try (MockedStatic<TypedSPILoader> mockedStatic = mockStatic(TypedSPILoader.class)) {
            assertDoesNotThrow(() -> WaitTimeoutNotifier.notifyTimeout("job", jobConfig, "sharding to complete"));
            mockedStatic.verifyNoInteractions();
        }
    }
    
    @Test
    void assertNotifyTimeoutWithSingleType() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).maxWaitMillis(1000L).jobErrorHandlerType("FOO").build();
        JobSystemException actual = assertThrows(JobSystemException.class, () -> WaitTimeoutNotifier.notifyTimeout("job", jobConfig, "sharding to complete"));
        assertThat(actual.getCause(), instanceOf(IllegalStateException.class));
        assertThat(actual.getCause().getMessage(), is(EXPECTED_MESSAGE));
    }
    
    @ParameterizedTest
    @CsvSource({"ar, EG", "fa, IR", "bn, BD"})
    void assertNotifyTimeoutUsesAsciiDigits(final String language, final String country) {
        Locale previousLocale = Locale.getDefault(Locale.Category.FORMAT);
        Locale.setDefault(Locale.Category.FORMAT, new Locale(language, country));
        try {
            JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).maxWaitMillis(1000L).jobErrorHandlerType("FOO").build();
            JobSystemException actual = assertThrows(JobSystemException.class, () -> WaitTimeoutNotifier.notifyTimeout("job", jobConfig, "sharding to complete"));
            assertThat(actual.getCause(), instanceOf(IllegalStateException.class));
            assertThat(actual.getCause().getMessage(), is(EXPECTED_MESSAGE));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previousLocale);
        }
    }
    
    @Test
    void assertNotifyTimeoutWithMultipleTypes() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).maxWaitMillis(1000L).jobErrorHandlerType("BAR,FOO").build();
        JobSystemException actual = assertThrows(JobSystemException.class, () -> WaitTimeoutNotifier.notifyTimeout("job", jobConfig, "sharding to complete"));
        assertThat(actual.getCause().getMessage(), is(EXPECTED_MESSAGE));
    }
    
    @Test
    void assertNotifyTimeoutInvokesAndClosesAllJobErrorHandlers() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).maxWaitMillis(1000L).jobErrorHandlerType("FIRST, SECOND").build();
        JobErrorHandler first = mock(JobErrorHandler.class);
        JobErrorHandler second = mock(JobErrorHandler.class);
        try (MockedStatic<TypedSPILoader> mockedStatic = mockStatic(TypedSPILoader.class)) {
            mockedStatic.when(() -> TypedSPILoader.getService(JobErrorHandler.class, "FIRST", jobConfig.getProps())).thenReturn(first);
            mockedStatic.when(() -> TypedSPILoader.getService(JobErrorHandler.class, "SECOND", jobConfig.getProps())).thenReturn(second);
            WaitTimeoutNotifier.notifyTimeout("job", jobConfig, "sharding to complete");
            ArgumentCaptor<Throwable> firstCause = ArgumentCaptor.forClass(Throwable.class);
            ArgumentCaptor<Throwable> secondCause = ArgumentCaptor.forClass(Throwable.class);
            InOrder inOrder = inOrder(first, second);
            inOrder.verify(first).handleException(eq("job"), firstCause.capture());
            inOrder.verify(second).handleException(eq("job"), secondCause.capture());
            assertThat(firstCause.getValue(), instanceOf(IllegalStateException.class));
            assertThat(firstCause.getValue().getMessage(), is(EXPECTED_MESSAGE));
            assertThat(secondCause.getValue(), sameInstance(firstCause.getValue()));
            verify(first).close();
            verify(second).close();
        }
    }
    
    @Test
    void assertNotifyTimeoutInvokesAndClosesAllJobErrorHandlersEvenIfSomeFail() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).maxWaitMillis(1000L).jobErrorHandlerType("FIRST,SECOND").build();
        JobErrorHandler first = mock(JobErrorHandler.class);
        JobErrorHandler second = mock(JobErrorHandler.class);
        JobSystemException expected = new JobSystemException("first failure");
        doThrow(expected).when(first).handleException(eq("job"), any(Throwable.class));
        try (MockedStatic<TypedSPILoader> mockedStatic = mockStatic(TypedSPILoader.class)) {
            mockedStatic.when(() -> TypedSPILoader.getService(JobErrorHandler.class, "FIRST", jobConfig.getProps())).thenReturn(first);
            mockedStatic.when(() -> TypedSPILoader.getService(JobErrorHandler.class, "SECOND", jobConfig.getProps())).thenReturn(second);
            JobSystemException actual = assertThrows(JobSystemException.class, () -> WaitTimeoutNotifier.notifyTimeout("job", jobConfig, "sharding to complete"));
            assertThat(actual, sameInstance(expected));
            verify(second).handleException(eq("job"), any(Throwable.class));
            verify(first).close();
            verify(second).close();
        }
    }
    
    @Test
    void assertNotifyTimeoutWithDuplicatedTypes() {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("job", 1).maxWaitMillis(1000L).jobErrorHandlerType("FOO,foo").build();
        assertThrows(IllegalArgumentException.class, () -> WaitTimeoutNotifier.notifyTimeout("job", jobConfig, "sharding to complete"));
    }
}
