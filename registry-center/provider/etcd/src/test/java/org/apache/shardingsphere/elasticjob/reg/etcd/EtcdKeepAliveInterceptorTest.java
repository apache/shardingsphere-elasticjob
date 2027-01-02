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
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.Deadline;
import io.grpc.LoadBalancer.Subchannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import org.apache.shardingsphere.elasticjob.reg.etcd.EtcdLoadBalancerProvider.Selection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EtcdKeepAliveInterceptorTest {
    
    private final AtomicLong now = new AtomicLong();
    
    @Mock
    private MethodDescriptor.Marshaller<String> marshaller;
    
    @Mock
    private ClientCall<String, String> delegate;
    
    @Mock
    private ClientCall.Listener<String> listener;
    
    @Mock
    private Channel channel;
    
    @Mock
    private ClientCall<String, String> alternate;
    
    @Mock
    private ClientCall<String, String> retry;
    
    @Mock
    private Subchannel member;
    
    @Mock
    private Runnable markSilent;
    
    @Captor
    private ArgumentCaptor<ClientCall.Listener<String>> replies;
    
    @Captor
    private ArgumentCaptor<ClientCall.Listener<String>> responses;
    
    @Captor
    private ArgumentCaptor<CallOptions> options;
    
    @Test
    void assertOtherStreamsPassThroughUnchanged() {
        MethodDescriptor<String, String> watch = MethodDescriptor.newBuilder(marshaller, marshaller)
                .setType(MethodDescriptor.MethodType.BIDI_STREAMING).setFullMethodName("etcdserverpb.Watch/Watch").build();
        when(channel.newCall(watch, CallOptions.DEFAULT)).thenReturn(delegate);
        assertSame(delegate, new EtcdKeepAliveInterceptor(10L).interceptCall(watch, CallOptions.DEFAULT, channel));
    }
    
    @Test
    void assertOnlyTimeAfterMemberSelectionCounts() {
        ClientCall<String, String> call = startKeepAlive(10L);
        call.sendMessage("queued");
        now.set(TimeUnit.MILLISECONDS.toNanos(2100L));
        selectMember();
        call.sendMessage("first retry");
        now.addAndGet(TimeUnit.MILLISECONDS.toNanos(500L));
        call.sendMessage("second retry");
        verify(delegate).sendMessage("first retry");
        verify(alternate, never()).start(any(), any());
        verify(delegate, never()).cancel(any(), any());
        verify(markSilent, never()).run();
    }
    
    @ParameterizedTest
    @CsvSource({"5, 1200", "10, 2400", "10, 3000", "10, 3600", "30, 3000"})
    void assertDelayedOriginalReplyStillRenewsLease(final long ttlSeconds, final long delayMilliseconds) {
        ClientCall<String, String> call = startKeepAlive(ttlSeconds);
        selectMember();
        call.sendMessage("renew");
        now.set(TimeUnit.MILLISECONDS.toNanos(delayMilliseconds - 100L));
        call.sendMessage("retry");
        verify(alternate).start(replies.capture(), any(Metadata.class));
        now.set(TimeUnit.MILLISECONDS.toNanos(delayMilliseconds));
        responses.getValue().onMessage("renewed");
        verify(alternate).cancel(any(), any());
        replies.getValue().onMessage("late");
        verify(listener).onMessage("renewed");
        verify(listener, never()).onMessage("late");
        now.addAndGet(TimeUnit.SECONDS.toNanos(ttlSeconds) / 3L);
        call.sendMessage("next renewal");
        verify(channel, times(2)).newCall(any(), any());
        verify(markSilent, never()).run();
        verify(delegate, never()).cancel(any(), any());
    }
    
    @Test
    void assertOnlySuccessfulAlternateRenewalMovesStream() {
        ClientCall<String, String> call = startKeepAlive(5L);
        selectMember();
        call.sendMessage("renew");
        now.set(TimeUnit.MILLISECONDS.toNanos(500L));
        call.sendMessage("retry");
        verify(channel, times(2)).newCall(any(), options.capture());
        assertSame(member, options.getValue().getOption(EtcdLoadBalancerProvider.AVOID));
        verify(alternate).start(replies.capture(), any(Metadata.class));
        verify(alternate).sendMessage("retry");
        verify(alternate).halfClose();
        verify(markSilent, never()).run();
        verify(delegate, never()).cancel(any(), any());
        replies.getValue().onMessage("renewed");
        verify(listener).onMessage("renewed");
        verify(markSilent).run();
        verify(delegate).cancel("Another etcd member answered the renewal first", null);
    }
    
    @Test
    void assertNextRetryCanReachANewLeaderWhileFirstProbeIsStillPending() {
        ClientCall<String, String> call = startKeepAlive(5L);
        selectMember();
        call.sendMessage("renew");
        now.set(TimeUnit.MILLISECONDS.toNanos(500L));
        call.sendMessage("first retry");
        call.sendMessage("another lease");
        verify(alternate, never()).sendMessage("another lease");
        now.set(TimeUnit.MILLISECONDS.toNanos(1000L));
        call.sendMessage("second retry");
        verify(retry).start(replies.capture(), any(Metadata.class));
        replies.getValue().onMessage("renewed");
        verify(alternate).cancel(any(), any());
        verify(listener).onMessage("renewed");
        verify(markSilent).run();
        verify(delegate).cancel(any(), any());
    }
    
    @Test
    void assertFailedProbeLeavesOriginalStreamOpenAndCloseStopsOutstandingProbes() {
        ClientCall<String, String> call = startKeepAlive(5L);
        selectMember();
        call.sendMessage("renew");
        now.set(TimeUnit.MILLISECONDS.toNanos(500L));
        call.sendMessage("retry");
        verify(alternate).start(replies.capture(), any(Metadata.class));
        replies.getValue().onClose(Status.UNAVAILABLE, new Metadata());
        now.set(TimeUnit.MILLISECONDS.toNanos(1000L));
        call.sendMessage("retry again");
        verify(retry).sendMessage("retry again");
        responses.getValue().onClose(Status.CANCELLED, new Metadata());
        verify(retry).cancel(any(), any());
        verify(delegate, never()).cancel(any(), any());
        verify(markSilent, never()).run();
    }
    
    private void selectMember() {
        options.getValue().getOption(EtcdLoadBalancerProvider.SELECTION).set(new Selection(member, markSilent));
    }
    
    private ClientCall<String, String> startKeepAlive(final long ttlSeconds) {
        Deadline.Ticker ticker = mock(Deadline.Ticker.class);
        when(ticker.nanoTime()).thenAnswer(invocation -> now.get());
        MethodDescriptor<String, String> method = MethodDescriptor.newBuilder(marshaller, marshaller)
                .setType(MethodDescriptor.MethodType.BIDI_STREAMING).setFullMethodName("etcdserverpb.Lease/LeaseKeepAlive").build();
        when(channel.newCall(eq(method), any(CallOptions.class))).thenReturn(delegate, alternate, retry);
        ClientCall<String, String> result = new EtcdKeepAliveInterceptor(ttlSeconds, ticker).interceptCall(method, CallOptions.DEFAULT, channel);
        verify(channel).newCall(eq(method), options.capture());
        result.start(listener, new Metadata());
        verify(delegate).start(responses.capture(), any(Metadata.class));
        return result;
    }
}
