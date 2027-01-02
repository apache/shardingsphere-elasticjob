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
import io.grpc.Deadline;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EtcdLoadBalancerProviderTest {
    
    private final Deadline.Ticker ticker = mock(Deadline.Ticker.class);
    
    private final AtomicReference<EtcdLoadBalancerProvider.Selection> selection = new AtomicReference<>();
    
    @Test
    void assertPolicyIsRegistered() {
        assertInstanceOf(EtcdLoadBalancerProvider.class, LoadBalancerRegistry.getDefaultRegistry().getProvider(EtcdLoadBalancerProvider.POLICY));
    }
    
    @Test
    void assertSilentMemberIsSkippedEvenAfterAnotherRequestAdvancesRoundRobin() {
        PickResult first = PickResult.withSubchannel(mock(Subchannel.class));
        PickResult second = PickResult.withSubchannel(mock(Subchannel.class));
        PickSubchannelArgs lease = createLeaseArgs();
        PickSubchannelArgs request = mock(PickSubchannelArgs.class);
        when(request.getCallOptions()).thenReturn(CallOptions.DEFAULT);
        SubchannelPicker delegate = mock(SubchannelPicker.class);
        when(delegate.pickSubchannel(lease)).thenReturn(first, first, second);
        when(delegate.pickSubchannel(request)).thenReturn(second, first, second);
        SubchannelPicker picker = createPicker(delegate);
        assertSame(first, picker.pickSubchannel(lease));
        assertSame(second, picker.pickSubchannel(request));
        selection.get().getMarkSilent().run();
        assertSame(second, picker.pickSubchannel(lease));
        assertSame(second, picker.pickSubchannel(request));
    }
    
    @Test
    void assertProbeAvoidsOriginalMemberWithoutExcludingItFromOtherCalls() {
        Subchannel original = mock(Subchannel.class);
        PickResult first = PickResult.withSubchannel(original);
        PickResult second = PickResult.withSubchannel(mock(Subchannel.class));
        PickSubchannelArgs probe = mock(PickSubchannelArgs.class);
        when(probe.getCallOptions()).thenReturn(CallOptions.DEFAULT.withOption(EtcdLoadBalancerProvider.AVOID, original));
        PickSubchannelArgs lease = createLeaseArgs();
        SubchannelPicker delegate = mock(SubchannelPicker.class);
        when(delegate.pickSubchannel(probe)).thenReturn(first, second);
        when(delegate.pickSubchannel(lease)).thenReturn(first);
        SubchannelPicker picker = createPicker(delegate);
        assertSame(second, picker.pickSubchannel(probe));
        assertSame(first, picker.pickSubchannel(lease));
        assertSame(original, selection.get().getMember());
    }
    
    @Test
    void assertPendingPickDoesNotMarkAnyMember() {
        PickSubchannelArgs lease = createLeaseArgs();
        PickResult pending = PickResult.withNoResult();
        SubchannelPicker delegate = mock(SubchannelPicker.class);
        when(delegate.pickSubchannel(lease)).thenReturn(pending);
        assertSame(pending, createPicker(delegate).pickSubchannel(lease));
        assertNull(selection.get());
        verify(delegate).pickSubchannel(lease);
    }
    
    @Test
    void assertSilentMemberIsEligibleAgainWhenRetryDeadlineExpires() {
        PickResult first = PickResult.withSubchannel(mock(Subchannel.class));
        PickResult second = PickResult.withSubchannel(mock(Subchannel.class));
        PickSubchannelArgs lease = createLeaseArgs();
        SubchannelPicker delegate = mock(SubchannelPicker.class);
        when(delegate.pickSubchannel(lease)).thenReturn(first, first, second, first, second);
        SubchannelPicker picker = createPicker(delegate);
        assertSame(first, picker.pickSubchannel(lease));
        selection.get().getMarkSilent().run();
        long retryNanos = EtcdLoadBalancerProvider.KEEP_ALIVE_TIME.plus(EtcdLoadBalancerProvider.KEEP_ALIVE_TIMEOUT).toNanos();
        when(ticker.nanoTime()).thenReturn(retryNanos - 1L);
        assertSame(second, picker.pickSubchannel(lease));
        when(ticker.nanoTime()).thenReturn(retryNanos);
        assertSame(first, picker.pickSubchannel(lease));
    }
    
    @Test
    void assertOnlyReadyMemberCanStillBeTried() {
        PickResult only = PickResult.withSubchannel(mock(Subchannel.class));
        PickSubchannelArgs lease = createLeaseArgs();
        SubchannelPicker delegate = mock(SubchannelPicker.class);
        when(delegate.pickSubchannel(lease)).thenReturn(only);
        SubchannelPicker picker = createPicker(delegate);
        assertSame(only, picker.pickSubchannel(lease));
        selection.get().getMarkSilent().run();
        assertSame(only, picker.pickSubchannel(lease));
    }
    
    private PickSubchannelArgs createLeaseArgs() {
        PickSubchannelArgs result = mock(PickSubchannelArgs.class);
        when(result.getCallOptions()).thenReturn(CallOptions.DEFAULT.withOption(EtcdLoadBalancerProvider.SELECTION, selection));
        return result;
    }
    
    private SubchannelPicker createPicker(final SubchannelPicker delegate) {
        Helper helper = mock(Helper.class);
        new EtcdLoadBalancerProvider.EtcdHelper(helper, ticker).updateBalancingState(ConnectivityState.READY, delegate);
        ArgumentCaptor<SubchannelPicker> result = ArgumentCaptor.forClass(SubchannelPicker.class);
        verify(helper).updateBalancingState(eq(ConnectivityState.READY), result.capture());
        return result.getValue();
    }
}
