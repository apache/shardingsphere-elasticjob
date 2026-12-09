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

package org.apache.shardingsphere.elasticjob.kernel.executor.error.handler;

import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.fixture.BarJobErrorHandlerFixture;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.fixture.DefaultJobErrorHandlerFixture;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.fixture.FooJobErrorHandlerFixture;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;
import org.apache.shardingsphere.infra.spi.exception.ServiceProviderNotFoundException;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;

class JobErrorHandlerFactoryTest {
    
    @ParameterizedTest(name = "[{index}] {0}")
    @NullAndEmptySource
    @ValueSource(strings = {" ", ",", " , ,, "})
    void assertParseTypesWithoutType(final String jobErrorHandlerType) {
        assertThat(JobErrorHandlerFactory.parseTypes(jobErrorHandlerType), is(Collections.emptyList()));
    }
    
    @Test
    void assertParseTypesWithSingleType() {
        assertThat(JobErrorHandlerFactory.parseTypes("EMAIL"), is(Collections.singletonList("EMAIL")));
    }
    
    @Test
    void assertParseTypesWithMultipleTypes() {
        assertThat(JobErrorHandlerFactory.parseTypes("EMAIL,DINGTALK,THROW"), is(Arrays.asList("EMAIL", "DINGTALK", "THROW")));
    }
    
    @Test
    void assertParseTypesIgnoresSpacesAndEmptyTypes() {
        assertThat(JobErrorHandlerFactory.parseTypes(" EMAIL , ,DINGTALK,, THROW,"), is(Arrays.asList("EMAIL", "DINGTALK", "THROW")));
    }
    
    @Test
    void assertParseTypesKeepsDeclaredCase() {
        assertThat(JobErrorHandlerFactory.parseTypes("email,Throw"), is(Arrays.asList("email", "Throw")));
    }
    
    @Test
    void assertParseTypesWithDuplicatedTypes() {
        JobConfigurationException actual = assertThrows(JobConfigurationException.class, () -> JobErrorHandlerFactory.parseTypes("EMAIL,THROW, email"));
        assertThat(actual.getMessage(), is("Job error handler type `email` is configured more than once in `EMAIL,THROW, email`."));
    }
    
    @Test
    void assertNewInstanceWithoutType() {
        assertThat(JobErrorHandlerFactory.newInstance(Collections.emptyList(), new Properties()), instanceOf(DefaultJobErrorHandlerFixture.class));
    }
    
    @Test
    void assertNewInstanceWithSingleType() {
        JobErrorHandler actual = JobErrorHandlerFactory.newInstance(Collections.singletonList("foo"), new Properties());
        assertThat(actual, instanceOf(FooJobErrorHandlerFixture.class));
    }
    
    @Test
    void assertNewInstanceWithMultipleTypes() {
        JobErrorHandler actual = JobErrorHandlerFactory.newInstance(Arrays.asList("BAR", "FOO"), new Properties());
        assertThat(actual, instanceOf(CompositeJobErrorHandler.class));
        List<JobErrorHandler> actualHandlers = ((CompositeJobErrorHandler) actual).getHandlers();
        assertThat(actualHandlers.size(), is(2));
        assertThat(actualHandlers.get(0), instanceOf(BarJobErrorHandlerFixture.class));
        assertThat(actualHandlers.get(1), instanceOf(FooJobErrorHandlerFixture.class));
    }
    
    @Test
    void assertNewInstanceWithUnknownType() {
        assertThrows(ServiceProviderNotFoundException.class, () -> JobErrorHandlerFactory.newInstance(Arrays.asList("FOO", "NOT_EXISTED"), new Properties()));
    }
    
    @Test
    void assertNewInstanceClosesCreatedJobErrorHandlersIfCreateFailed() {
        Properties props = new Properties();
        JobErrorHandler first = mock(JobErrorHandler.class);
        JobErrorHandler second = mock(JobErrorHandler.class);
        try (MockedStatic<TypedSPILoader> mockedStatic = mockStatic(TypedSPILoader.class)) {
            mockedStatic.when(() -> TypedSPILoader.getService(JobErrorHandler.class, "FIRST", props)).thenReturn(first);
            mockedStatic.when(() -> TypedSPILoader.getService(JobErrorHandler.class, "SECOND", props)).thenReturn(second);
            ServiceProviderNotFoundException expected = new ServiceProviderNotFoundException(JobErrorHandler.class, "THIRD");
            mockedStatic.when(() -> TypedSPILoader.getService(JobErrorHandler.class, "THIRD", props)).thenThrow(expected);
            ServiceProviderNotFoundException actual = assertThrows(ServiceProviderNotFoundException.class, () -> JobErrorHandlerFactory.newInstance(Arrays.asList("FIRST", "SECOND", "THIRD"), props));
            assertThat(actual, is(expected));
            verify(first).close();
            verify(second).close();
        }
    }
    
    @Test
    void assertValidatePropertiesWithMultipleTypes() {
        Properties props = new Properties();
        props.setProperty("foo.required", "foo");
        props.setProperty("bar.required", "bar");
        assertDoesNotThrow(() -> JobErrorHandlerFactory.validateProperties("FOO, DEFAULT,BAR", props));
    }
    
    @Test
    void assertValidatePropertiesWithInvalidPropertiesOfFirstType() {
        Properties props = new Properties();
        props.setProperty("bar.required", "bar");
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> JobErrorHandlerFactory.validateProperties("FOO,BAR", props));
        assertThat(actual.getMessage(), is("The property `foo.required` is required."));
    }
    
    @Test
    void assertValidatePropertiesWithInvalidPropertiesOfLaterType() {
        Properties props = new Properties();
        props.setProperty("foo.required", "foo");
        IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> JobErrorHandlerFactory.validateProperties("FOO,DEFAULT,bar", props));
        assertThat(actual.getMessage(), is("The property `bar.required` is required."));
    }
    
    @Test
    void assertValidatePropertiesWithTypeWithoutValidator() {
        assertDoesNotThrow(() -> JobErrorHandlerFactory.validateProperties("DEFAULT", new Properties()));
    }
    
    @Test
    void assertValidatePropertiesWithDuplicatedTypes() {
        assertThrows(JobConfigurationException.class, () -> JobErrorHandlerFactory.validateProperties("FOO,foo", new Properties()));
    }
    
    @ParameterizedTest(name = "[{index}] {0}")
    @NullAndEmptySource
    @ValueSource(strings = " , ")
    void assertValidatePropertiesWithoutType(final String jobErrorHandlerType) {
        assertDoesNotThrow(() -> JobErrorHandlerFactory.validateProperties(jobErrorHandlerType, new Properties()));
    }
}
