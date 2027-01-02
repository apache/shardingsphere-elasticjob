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

package org.apache.shardingsphere.elasticjob.spring.core.shutdown;

import org.apache.shardingsphere.elasticjob.bootstrap.JobBootstrap;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class JobBootstrapShutdownTest {
    
    @Test
    void assertInterruptionEndsWaitingForAllJobBootstraps() {
        JobBootstrap first = mock(JobBootstrap.class);
        JobBootstrap second = mock(JobBootstrap.class);
        doAnswer(invocation -> {
            Thread.currentThread().interrupt();
            return null;
        }).when(first).awaitTracingEvents(anyLong());
        JobBootstrapShutdown.awaitTracingEvents(Arrays.asList(first, second));
        assertTrue(Thread.interrupted());
        verify(second, never()).awaitTracingEvents(anyLong());
    }
    
    @Test
    void assertAwaitAllJobBootstrapsWithInterruptedThread() {
        JobBootstrap first = mock(JobBootstrap.class);
        JobBootstrap second = mock(JobBootstrap.class);
        Thread.currentThread().interrupt();
        JobBootstrapShutdown.awaitTracingEvents(Arrays.asList(first, second));
        assertTrue(Thread.interrupted());
        InOrder inOrder = inOrder(first, second);
        inOrder.verify(first).awaitTracingEvents(anyLong());
        inOrder.verify(second).awaitTracingEvents(anyLong());
    }
}
