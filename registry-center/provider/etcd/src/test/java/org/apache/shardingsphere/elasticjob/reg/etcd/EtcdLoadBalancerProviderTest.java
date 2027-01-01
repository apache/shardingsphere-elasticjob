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

package org.apache.shardingsphere.elasticjob.reg.etcd;

import io.grpc.CallOptions;
import io.grpc.ConnectivityState;
import io.grpc.LoadBalancer.Helper;
import io.grpc.LoadBalancer.PickResult;
import io.grpc.LoadBalancer.PickSubchannelArgs;
import io.grpc.LoadBalancer.Subchannel;
import io.grpc.LoadBalancer.SubchannelPicker;
import io.grpc.LoadBalancerRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EtcdLoadBalancerProviderTest {
    
    @Test
    void assertPolicyIsRegistered() {
        assertInstanceOf(EtcdLoadBalancerProvider.class, LoadBalancerRegistry.getDefaultRegistry().getProvider(EtcdLoadBalancerProvider.POLICY));
    }
    
    @Test
    void assertSilentMemberIsSkippedEvenAfterAnotherRequestAdvancesRoundRobin() {
        PickResult first = PickResult.withSubchannel(mock(Subchannel.class));
        PickResult second = PickResult.withSubchannel(mock(Subchannel.class));
        PickSubchannelArgs lease = mock(PickSubchannelArgs.class);
        AtomicReference<Runnable> markSilent = new AtomicReference<>();
        when(lease.getCallOptions()).thenReturn(CallOptions.DEFAULT.withOption(EtcdLoadBalancerProvider.MARK_SILENT, markSilent));
        PickSubchannelArgs request = mock(PickSubchannelArgs.class);
        when(request.getCallOptions()).thenReturn(CallOptions.DEFAULT);
        SubchannelPicker delegate = mock(SubchannelPicker.class);
        when(delegate.pickSubchannel(lease)).thenReturn(first, first, second);
        when(delegate.pickSubchannel(request)).thenReturn(second, first, second);
        SubchannelPicker picker = createPicker(delegate);
        assertSame(first, picker.pickSubchannel(lease));
        assertSame(second, picker.pickSubchannel(request));
        markSilent.get().run();
        assertSame(second, picker.pickSubchannel(lease));
        assertSame(second, picker.pickSubchannel(request));
    }
    
    @Test
    void assertOnlyReadyMemberCanStillBeTried() {
        PickResult only = PickResult.withSubchannel(mock(Subchannel.class));
        PickSubchannelArgs lease = mock(PickSubchannelArgs.class);
        AtomicReference<Runnable> markSilent = new AtomicReference<>();
        when(lease.getCallOptions()).thenReturn(CallOptions.DEFAULT.withOption(EtcdLoadBalancerProvider.MARK_SILENT, markSilent));
        SubchannelPicker delegate = mock(SubchannelPicker.class);
        when(delegate.pickSubchannel(lease)).thenReturn(only);
        SubchannelPicker picker = createPicker(delegate);
        assertSame(only, picker.pickSubchannel(lease));
        markSilent.get().run();
        assertSame(only, picker.pickSubchannel(lease));
    }
    
    private SubchannelPicker createPicker(final SubchannelPicker delegate) {
        Helper helper = mock(Helper.class);
        new EtcdLoadBalancerProvider.EtcdHelper(helper).updateBalancingState(ConnectivityState.READY, delegate);
        ArgumentCaptor<SubchannelPicker> result = ArgumentCaptor.forClass(SubchannelPicker.class);
        verify(helper).updateBalancingState(eq(ConnectivityState.READY), result.capture());
        return result.getValue();
    }
}
