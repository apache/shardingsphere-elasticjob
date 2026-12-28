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

package org.apache.shardingsphere.elasticjob.reg.base;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CoordinatorRegistryCenterTest {
    
    @Test
    void assertConnectionStatesAreReportedOnThreadOfRegistryCenterByDefault() {
        assertTrue(mock(CoordinatorRegistryCenter.class, CALLS_REAL_METHODS).isReportingConnectionStatesOnCurrentThread());
    }
    
    @Test
    void assertCompareAndSetWithoutEphemeralSetsKeyWhichIsNotEphemeral() {
        CoordinatorRegistryCenter registryCenter = mock(CoordinatorRegistryCenter.class, CALLS_REAL_METHODS);
        when(registryCenter.compareAndSet("/job/token", "1", "2", false)).thenReturn(true);
        assertTrue(registryCenter.compareAndSet("/job/token", "1", "2"));
        verify(registryCenter).compareAndSet("/job/token", "1", "2", false);
        verify(registryCenter, never()).compareAndSet("/job/token", "1", "2", true);
    }
    
    @Test
    void assertCompareAndSetWithoutEphemeralReturnsFailureOfRegistryCenter() {
        CoordinatorRegistryCenter registryCenter = mock(CoordinatorRegistryCenter.class, CALLS_REAL_METHODS);
        when(registryCenter.compareAndSet("/job/token", null, "1", false)).thenReturn(false);
        assertFalse(registryCenter.compareAndSet("/job/token", null, "1"));
        verify(registryCenter).compareAndSet("/job/token", null, "1", false);
    }
}
