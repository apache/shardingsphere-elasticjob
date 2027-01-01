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
import io.grpc.ClientInterceptor;
import io.grpc.Deadline;
import io.grpc.ForwardingClientCall.SimpleForwardingClientCall;
import io.grpc.ForwardingClientCallListener.SimpleForwardingClientCallListener;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import lombok.RequiredArgsConstructor;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Moves the lease keep alive stream off a silent etcd member.
 *
 * <p>
 * jetcd sends a renewal every 500 ms until it gets an answer. Start the timeout at the first unanswered request,
 * not when the stream opens: a healthy stream can be idle for a third of the lease TTL.
 * Cancelling just the stream makes jetcd open another one for the same leases.
 * </p>
 */
@RequiredArgsConstructor
final class EtcdKeepAliveInterceptor implements ClientInterceptor {
    
    private static final String KEEP_ALIVE_METHOD = "etcdserverpb.Lease/LeaseKeepAlive";
    
    private final long ttlSeconds;
    
    private final Deadline.Ticker ticker;
    
    EtcdKeepAliveInterceptor(final long ttlSeconds) {
        this(ttlSeconds, Deadline.getSystemTicker());
    }
    
    @Override
    public <R, S> ClientCall<R, S> interceptCall(final MethodDescriptor<R, S> method, final CallOptions callOptions, final Channel next) {
        if (!KEEP_ALIVE_METHOD.equals(method.getFullMethodName())) {
            return next.newCall(method, callOptions);
        }
        AtomicReference<Runnable> markSilent = new AtomicReference<>();
        return new KeepAliveCall<>(next.newCall(method, callOptions.withOption(EtcdLoadBalancerProvider.MARK_SILENT, markSilent)), markSilent);
    }
    
    private final class KeepAliveCall<R, S> extends SimpleForwardingClientCall<R, S> {
        
        private final AtomicReference<Runnable> markSilent;
        
        private volatile Deadline pending;
        
        private KeepAliveCall(final ClientCall<R, S> delegate, final AtomicReference<Runnable> markSilent) {
            super(delegate);
            this.markSilent = markSilent;
        }
        
        @Override
        public void start(final Listener<S> responseListener, final Metadata headers) {
            super.start(new SimpleForwardingClientCallListener<S>(responseListener) {
                
                @Override
                public void onMessage(final S message) {
                    pending = null;
                    super.onMessage(message);
                }
            }, headers);
        }
        
        @Override
        public void sendMessage(final R message) {
            Deadline deadline = pending;
            Runnable action = markSilent.get();
            if (null == deadline) {
                // jetcd renews after 1/3 of the TTL and EtcdSession reports loss at 3/4. Use about half of that gap
                // for the first member and leave the rest for jetcd to reopen the stream and renew on another member.
                pending = Deadline.after(TimeUnit.SECONDS.toMillis(ttlSeconds) / 5L, TimeUnit.MILLISECONDS, ticker);
            } else if (null != action && deadline.isExpired()) {
                action.run();
                cancel("No reply to etcd lease keep alive", null);
                return;
            }
            super.sendMessage(message);
        }
    }
}
