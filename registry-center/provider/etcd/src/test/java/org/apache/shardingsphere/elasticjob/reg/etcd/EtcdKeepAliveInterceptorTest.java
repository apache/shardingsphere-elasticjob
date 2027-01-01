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
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EtcdKeepAliveInterceptorTest {
    
    @Mock
    private MethodDescriptor.Marshaller<String> marshaller;
    
    @Mock
    private ClientCall<String, String> delegate;
    
    @Mock
    private ClientCall.Listener<String> listener;
    
    @Captor
    private ArgumentCaptor<ClientCall.Listener<String>> responses;
    
    @ParameterizedTest
    @CsvSource({"10, 1200", "10, 1600", "30, 2000", "30, 3000"})
    void assertDelayedRenewalKeepsStreamOpenUntilMemberGoesSilent(final long ttlSeconds, final long delayMilliseconds) {
        Deadline.Ticker ticker = mock(Deadline.Ticker.class);
        AtomicLong now = new AtomicLong();
        when(ticker.nanoTime()).thenAnswer(invocation -> now.get());
        MethodDescriptor<String, String> method = MethodDescriptor.newBuilder(marshaller, marshaller)
                .setType(MethodDescriptor.MethodType.BIDI_STREAMING).setFullMethodName("etcdserverpb.Lease/LeaseKeepAlive").build();
        Channel channel = mock(Channel.class);
        when(channel.newCall(eq(method), any(CallOptions.class))).thenReturn(delegate);
        ClientCall<String, String> call = new EtcdKeepAliveInterceptor(ttlSeconds, ticker).interceptCall(method, CallOptions.DEFAULT, channel);
        ArgumentCaptor<CallOptions> options = ArgumentCaptor.forClass(CallOptions.class);
        verify(channel).newCall(eq(method), options.capture());
        Runnable markSilent = mock(Runnable.class);
        options.getValue().getOption(EtcdLoadBalancerProvider.MARK_SILENT).set(markSilent);
        call.start(listener, new Metadata());
        verify(delegate).start(responses.capture(), any(Metadata.class));
        call.sendMessage("renew");
        now.addAndGet(TimeUnit.MILLISECONDS.toNanos(delayMilliseconds));
        call.sendMessage("retry");
        responses.getValue().onMessage("renewed");
        verify(listener).onMessage("renewed");
        // The reply cleared the pending deadline, so the normal idle time does not count against the next renewal.
        now.addAndGet(TimeUnit.SECONDS.toNanos(ttlSeconds) / 3L);
        call.sendMessage("next renewal");
        verify(markSilent, never()).run();
        verify(delegate, never()).cancel(any(), any());
        // With no reply this time, switch members before the session reports loss at three quarters of the TTL.
        now.addAndGet(TimeUnit.SECONDS.toNanos(ttlSeconds) / 4L);
        call.sendMessage("retry");
        verify(markSilent).run();
        verify(delegate).cancel("No reply to etcd lease keep alive", null);
    }
}
