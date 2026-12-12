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

import lombok.SneakyThrows;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.sameInstance;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CompositeJobErrorHandlerTest {
    
    private final Throwable cause = new IllegalStateException("job failed");
    
    @Mock
    private JobErrorHandler first;
    
    @Mock
    private JobErrorHandler second;
    
    @Mock
    private JobErrorHandler third;
    
    @Test
    void assertHandleExceptionInDeclaredOrder() {
        new CompositeJobErrorHandler(Arrays.asList(first, second, third)).handleException("job", cause);
        InOrder inOrder = inOrder(first, second, third);
        inOrder.verify(first).handleException("job", cause);
        inOrder.verify(second).handleException("job", cause);
        inOrder.verify(third).handleException("job", cause);
    }
    
    @Test
    void assertHandleExceptionContinuesAfterFailure() {
        JobSystemException expected = new JobSystemException(cause);
        doThrow(expected).when(first).handleException("job", cause);
        CompositeJobErrorHandler composite = new CompositeJobErrorHandler(Arrays.asList(first, second, third));
        JobSystemException actual = assertThrows(JobSystemException.class, () -> composite.handleException("job", cause));
        assertThat(actual, sameInstance(expected));
        assertThat(actual.getSuppressed().length, is(0));
        InOrder inOrder = inOrder(first, second, third);
        inOrder.verify(first).handleException("job", cause);
        inOrder.verify(second).handleException("job", cause);
        inOrder.verify(third).handleException("job", cause);
    }
    
    @Test
    void assertHandleExceptionThrowsFirstFailureAndSuppressesOthers() {
        RuntimeException firstFailure = new IllegalArgumentException("first failure");
        RuntimeException thirdFailure = new IllegalStateException("third failure");
        doThrow(firstFailure).when(first).handleException("job", cause);
        doThrow(thirdFailure).when(third).handleException("job", cause);
        CompositeJobErrorHandler composite = new CompositeJobErrorHandler(Arrays.asList(first, second, third));
        RuntimeException actual = assertThrows(RuntimeException.class, () -> composite.handleException("job", cause));
        assertThat(actual, sameInstance(firstFailure));
        assertThat(actual.getSuppressed().length, is(1));
        assertThat(actual.getSuppressed()[0], sameInstance(thirdFailure));
        assertThat(thirdFailure.getSuppressed().length, is(0));
        verify(second).handleException("job", cause);
    }
    
    @Test
    void assertHandleExceptionWithSameFailure() {
        RuntimeException failure = new IllegalStateException("shared failure");
        doThrow(failure).when(first).handleException("job", cause);
        doThrow(failure).when(second).handleException("job", cause);
        CompositeJobErrorHandler composite = new CompositeJobErrorHandler(Arrays.asList(first, second));
        RuntimeException actual = assertThrows(RuntimeException.class, () -> composite.handleException("job", cause));
        assertThat(actual, sameInstance(failure));
        assertThat(actual.getSuppressed().length, is(0));
    }
    
    @Test
    void assertHandleExceptionWithError() {
        Error expected = new NoClassDefFoundError("javax/mail/Session");
        doThrow(expected).when(first).handleException("job", cause);
        CompositeJobErrorHandler composite = new CompositeJobErrorHandler(Arrays.asList(first, second));
        Error actual = assertThrows(Error.class, () -> composite.handleException("job", cause));
        assertThat(actual, sameInstance(expected));
        verify(second).handleException("job", cause);
    }
    
    @Test
    void assertHandleExceptionWithCheckedFailure() {
        IOException failure = new IOException("checked failure");
        CompositeJobErrorHandler composite = new CompositeJobErrorHandler(Arrays.asList(new CheckedFailureJobErrorHandler(failure), second));
        JobSystemException actual = assertThrows(JobSystemException.class, () -> composite.handleException("job", cause));
        assertThat(actual.getCause(), sameInstance(failure));
        verify(second).handleException("job", cause);
    }
    
    @Test
    void assertGetType() {
        when(first.getType()).thenReturn("EMAIL");
        when(second.getType()).thenReturn("DINGTALK");
        when(third.getType()).thenReturn("THROW");
        assertThat(new CompositeJobErrorHandler(Arrays.asList(first, second, third)).getType(), is("EMAIL,DINGTALK,THROW"));
    }
    
    @Test
    void assertGetHandlersIsUnmodifiable() {
        List<JobErrorHandler> handlers = new ArrayList<>(Arrays.asList(first, second));
        CompositeJobErrorHandler composite = new CompositeJobErrorHandler(handlers);
        handlers.add(third);
        assertThat(composite.getHandlers(), is(Arrays.asList(first, second)));
        assertThrows(UnsupportedOperationException.class, () -> composite.getHandlers().add(third));
    }
    
    @Test
    void assertClose() {
        new CompositeJobErrorHandler(Arrays.asList(first, second, third)).close();
        InOrder inOrder = inOrder(first, second, third);
        inOrder.verify(first).close();
        inOrder.verify(second).close();
        inOrder.verify(third).close();
    }
    
    @Test
    void assertCloseAllEvenIfSomeFail() {
        doThrow(new IllegalStateException("failed to close first")).when(first).close();
        doThrow(new NoClassDefFoundError("failed to close second")).when(second).close();
        CompositeJobErrorHandler composite = new CompositeJobErrorHandler(Arrays.asList(first, second, third));
        assertDoesNotThrow(composite::close);
        verify(first).close();
        verify(second).close();
        verify(third).close();
    }
    
    private static final class CheckedFailureJobErrorHandler implements JobErrorHandler {
        
        private final IOException failure;
        
        private CheckedFailureJobErrorHandler(final IOException failure) {
            this.failure = failure;
        }
        
        @SneakyThrows(IOException.class)
        @Override
        public void handleException(final String jobName, final Throwable cause) {
            throw failure;
        }
        
        @Override
        public String getType() {
            return "CHECKED_FAILURE";
        }
    }
}
