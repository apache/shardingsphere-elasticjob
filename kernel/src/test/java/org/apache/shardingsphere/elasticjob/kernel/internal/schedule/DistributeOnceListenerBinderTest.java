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

package org.apache.shardingsphere.elasticjob.kernel.internal.schedule;

import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.internal.guarantee.GuaranteeService;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.TestDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.TestElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

@ExtendWith(MockitoExtension.class)
class DistributeOnceListenerBinderTest {
    
    @Mock
    private GuaranteeService guaranteeService;
    
    @Mock
    private GuaranteeService otherGuaranteeService;
    
    @Test
    void assertBindSetsGuaranteeService() throws ReflectiveOperationException {
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        DistributeOnceListenerBinder.bind("bind_job", Collections.singletonList(listener), guaranteeService);
        assertThat(getGuaranteeService(listener), sameInstance(guaranteeService));
        DistributeOnceListenerBinder.release("bind_job", Collections.singletonList(listener));
    }
    
    @Test
    void assertBindWithPlainListenersOnly() {
        TestElasticJobListener listener = new TestElasticJobListener();
        assertDoesNotThrow(() -> {
            DistributeOnceListenerBinder.bind("plain_job_a", Collections.singletonList(listener), guaranteeService);
            DistributeOnceListenerBinder.bind("plain_job_b", Collections.singletonList(listener), otherGuaranteeService);
        });
    }
    
    @Test
    void assertBindSameListenerToAnotherJob() throws ReflectiveOperationException {
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        DistributeOnceListenerBinder.bind("shared_job_a", Collections.singletonList(listener), guaranteeService);
        JobConfigurationException actual = assertThrows(JobConfigurationException.class,
                () -> DistributeOnceListenerBinder.bind("shared_job_b", Collections.singletonList(listener), otherGuaranteeService));
        assertThat(actual.getMessage(), containsString("`shared_job_a`"));
        assertThat(actual.getMessage(), containsString("`shared_job_b`"));
        assertThat(actual.getMessage(), containsString(TestDistributeOnceElasticJobListener.class.getName()));
        assertThat(actual.getMessage(), containsString("`prototype`"));
        assertThat(getGuaranteeService(listener), sameInstance(guaranteeService));
        DistributeOnceListenerBinder.release("shared_job_a", Collections.singletonList(listener));
    }
    
    @Test
    void assertBindSameListenerToSameJobAgain() throws ReflectiveOperationException {
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        DistributeOnceListenerBinder.bind("again_job", Collections.singletonList(listener), guaranteeService);
        DistributeOnceListenerBinder.bind("again_job", Collections.singletonList(listener), otherGuaranteeService);
        assertThat(getGuaranteeService(listener), sameInstance(otherGuaranteeService));
        DistributeOnceListenerBinder.release("again_job", Collections.singletonList(listener));
    }
    
    @Test
    void assertBindSameListenerTwiceToSameJob() {
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        assertDoesNotThrow(() -> DistributeOnceListenerBinder.bind("twice_job", Arrays.asList(listener, listener), guaranteeService));
        DistributeOnceListenerBinder.release("twice_job", Collections.singletonList(listener));
    }
    
    @Test
    void assertBindDifferentListenersToDifferentJobs() throws ReflectiveOperationException {
        TestDistributeOnceElasticJobListener first = new TestDistributeOnceElasticJobListener();
        TestDistributeOnceElasticJobListener second = new TestDistributeOnceElasticJobListener();
        DistributeOnceListenerBinder.bind("different_job_a", Collections.singletonList(first), guaranteeService);
        DistributeOnceListenerBinder.bind("different_job_b", Collections.singletonList(second), otherGuaranteeService);
        assertThat(getGuaranteeService(first), sameInstance(guaranteeService));
        assertThat(getGuaranteeService(second), sameInstance(otherGuaranteeService));
        DistributeOnceListenerBinder.release("different_job_a", Collections.singletonList(first));
        DistributeOnceListenerBinder.release("different_job_b", Collections.singletonList(second));
    }
    
    @Test
    void assertBindReturnsTheListenersWhichWereNotBoundToTheJobBefore() {
        TestDistributeOnceElasticJobListener first = new TestDistributeOnceElasticJobListener();
        TestDistributeOnceElasticJobListener second = new TestDistributeOnceElasticJobListener();
        assertThat(DistributeOnceListenerBinder.bind("returned_job", Collections.singletonList(first), guaranteeService), contains(sameInstance(first)));
        assertThat(DistributeOnceListenerBinder.bind("returned_job", Arrays.asList(first, second, second), guaranteeService), contains(sameInstance(second)));
        DistributeOnceListenerBinder.release("returned_job", Arrays.asList(first, second));
    }
    
    @Test
    void assertReleaseAllowsToBindToAnotherJob() throws ReflectiveOperationException {
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        DistributeOnceListenerBinder.bind("release_job_a", Collections.singletonList(listener), guaranteeService);
        DistributeOnceListenerBinder.release("release_job_a", Collections.singletonList(listener));
        DistributeOnceListenerBinder.bind("release_job_b", Collections.singletonList(listener), otherGuaranteeService);
        assertThat(getGuaranteeService(listener), sameInstance(otherGuaranteeService));
        DistributeOnceListenerBinder.release("release_job_b", Collections.singletonList(listener));
    }
    
    @Test
    void assertReleaseByAnotherJobKeepsBinding() {
        TestDistributeOnceElasticJobListener listener = new TestDistributeOnceElasticJobListener();
        DistributeOnceListenerBinder.bind("keep_job_a", Collections.singletonList(listener), guaranteeService);
        DistributeOnceListenerBinder.release("keep_job_b", Collections.singletonList(listener));
        assertThrows(JobConfigurationException.class, () -> DistributeOnceListenerBinder.bind("keep_job_c", Collections.singletonList(listener), otherGuaranteeService));
        DistributeOnceListenerBinder.release("keep_job_a", Collections.singletonList(listener));
    }
    
    @Test
    void assertFailedBindDoesNotKeepBindingsOfTheSameBind() throws ReflectiveOperationException {
        TestDistributeOnceElasticJobListener bound = new TestDistributeOnceElasticJobListener();
        TestDistributeOnceElasticJobListener unbound = new TestDistributeOnceElasticJobListener();
        DistributeOnceListenerBinder.bind("failed_job_a", Collections.singletonList(bound), guaranteeService);
        Collection<ElasticJobListener> listeners = Arrays.asList(unbound, bound);
        assertThrows(JobConfigurationException.class, () -> DistributeOnceListenerBinder.bind("failed_job_b", listeners, otherGuaranteeService));
        assertThat(getGuaranteeService(unbound), nullValue());
        assertThat(getGuaranteeService(bound), sameInstance(guaranteeService));
        assertDoesNotThrow(() -> DistributeOnceListenerBinder.bind("failed_job_c", Collections.singletonList(unbound), otherGuaranteeService));
        assertThat(getGuaranteeService(unbound), is(otherGuaranteeService));
        DistributeOnceListenerBinder.release("failed_job_a", Collections.singletonList(bound));
        DistributeOnceListenerBinder.release("failed_job_c", Collections.singletonList(unbound));
    }
    
    private Object getGuaranteeService(final AbstractDistributeOnceElasticJobListener listener) throws ReflectiveOperationException {
        Field field = AbstractDistributeOnceElasticJobListener.class.getDeclaredField("guaranteeService");
        field.setAccessible(true);
        return field.get(listener);
    }
}
