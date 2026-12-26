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

package org.apache.shardingsphere.elasticjob.kernel.internal.sharding;

import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ItemFenceTest {
    
    @Mock
    private JobNodeStorage jobNodeStorage;
    
    @Test
    void assertFormat() {
        assertThat(ItemFence.format(3L, "127.0.0.1@-@0"), is("3:127.0.0.1@-@0"));
    }
    
    @Test
    void assertParse() {
        ItemFence actual = ItemFence.parse("3:127.0.0.1@-@0");
        assertThat(actual.getFencingToken(), is(3L));
        assertThat(actual.getJobInstanceId(), is("127.0.0.1@-@0"));
    }
    
    @Test
    void assertParseJobInstanceIdWithSeparator() {
        // The job instance ID of an IPv6 address has the separator too, so the value is split at the first one, which follows the token.
        ItemFence actual = ItemFence.parse(ItemFence.format(12L, "fe80::1%eth0@-@4242"));
        assertThat(actual.getFencingToken(), is(12L));
        assertThat(actual.getJobInstanceId(), is("fe80::1%eth0@-@4242"));
    }
    
    @Test
    void assertReadFenceNode() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/fence")).thenReturn("4:127.0.0.1@-@2");
        ItemFence actual = ItemFence.read(jobNodeStorage, 1);
        assertThat(actual.getFencingToken(), is(4L));
        assertThat(actual.getJobInstanceId(), is("127.0.0.1@-@2"));
        verify(jobNodeStorage, never()).getJobNodeDataDirectly("sharding/1/instance");
    }
    
    @Test
    void assertReadWithoutFenceNode() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/fence")).thenReturn(null);
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/instance")).thenReturn("127.0.0.1@-@3");
        ItemFence actual = ItemFence.read(jobNodeStorage, 1);
        assertThat(actual.getFencingToken(), is(0L));
        assertThat(actual.getJobInstanceId(), is("127.0.0.1@-@3"));
    }
    
    @Test
    void assertReadFenceCreatedWhileInstanceNodeIsRead() {
        // A sharding creates the fence before the instance node, so the fence exists once the instance node which the sharding has added has been read.
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/fence")).thenReturn(null, "6:127.0.0.1@-@4");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/instance")).thenReturn("127.0.0.1@-@4");
        ItemFence actual = ItemFence.read(jobNodeStorage, 1);
        assertThat(actual.getFencingToken(), is(6L));
        assertThat(actual.getJobInstanceId(), is("127.0.0.1@-@4"));
    }
    
    @Test
    void assertReadWithEmptyFenceNode() {
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/fence")).thenReturn("");
        when(jobNodeStorage.getJobNodeDataDirectly("sharding/1/instance")).thenReturn("127.0.0.1@-@3");
        ItemFence actual = ItemFence.read(jobNodeStorage, 1);
        assertThat(actual.getFencingToken(), is(0L));
        assertThat(actual.getJobInstanceId(), is("127.0.0.1@-@3"));
    }
    
    @Test
    void assertReadWithoutFenceNodeAndAssignment() {
        ItemFence actual = ItemFence.read(jobNodeStorage, 1);
        assertThat(actual.getFencingToken(), is(0L));
        assertThat(actual.getJobInstanceId(), is(nullValue()));
    }
}
