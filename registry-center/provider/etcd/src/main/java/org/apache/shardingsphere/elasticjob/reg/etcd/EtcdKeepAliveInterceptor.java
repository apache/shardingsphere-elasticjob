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
import io.grpc.Status;
import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.reg.etcd.EtcdLoadBalancerProvider.Selection;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tries a second member without discarding a delayed lease renewal.
 *
 * <p>
 * jetcd resends unanswered renewals every 500 ms. A resend can probe another member on a separate stream.
 * Only a reply on that stream can retire the original stream, which jetcd then reopens for all its leases.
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
        AtomicReference<Selection> selection = new AtomicReference<>();
        return new KeepAliveCall<>(next, method, callOptions, selection);
    }
    
    private final class KeepAliveCall<R, S> extends SimpleForwardingClientCall<R, S> {
        
        private final Channel channel;
        
        private final MethodDescriptor<R, S> method;
        
        private final CallOptions options;
        
        private final AtomicReference<Selection> selection;
        
        private final Metadata headers = new Metadata();
        
        private final Set<ClientCall<R, S>> probes = new HashSet<>();
        
        private Listener<S> listener;
        
        private Deadline probeAfter;
        
        private KeepAliveCall(final Channel channel, final MethodDescriptor<R, S> method, final CallOptions options, final AtomicReference<Selection> selection) {
            super(channel.newCall(method, options.withOption(EtcdLoadBalancerProvider.SELECTION, selection)));
            this.channel = channel;
            this.method = method;
            this.options = options;
            this.selection = selection;
        }
        
        @Override
        public void start(final Listener<S> responseListener, final Metadata metadata) {
            headers.merge(metadata);
            listener = responseListener;
            super.start(new SimpleForwardingClientCallListener<S>(responseListener) {
                
                @Override
                public void onMessage(final S message) {
                    clearProbes();
                    super.onMessage(message);
                }
                
                @Override
                public void onClose(final Status status, final Metadata trailers) {
                    selection.set(null);
                    clearProbes();
                    super.onClose(status, trailers);
                }
            }, metadata);
        }
        
        @Override
        public synchronized void sendMessage(final R message) {
            super.sendMessage(message);
            Selection selected = selection.get();
            if (null == selected) {
                return;
            }
            // Start only after a pick. Leave time for the probe even for a short TTL or a leader election.
            if (null == probeAfter) {
                probeAfter = Deadline.after(TimeUnit.SECONDS.toMillis(ttlSeconds) / 12L, TimeUnit.MILLISECONDS, ticker);
            } else if (probeAfter.isExpired()) {
                // A follower may still be waiting on the previous leader. Allow a fresh pick after an election,
                // but do not start a probe per lease when jetcd resends several renewals together.
                probeAfter = Deadline.after(400L, TimeUnit.MILLISECONDS, ticker);
                probe(message, selected);
            }
        }
        
        private void probe(final R message, final Selection selected) {
            // Bound the lifetime of the additional requests only. A slow original response is still valid.
            CallOptions alternate = options.withOption(EtcdLoadBalancerProvider.AVOID, selected.getMember())
                    .withDeadlineAfter(2L, TimeUnit.SECONDS);
            ClientCall<R, S> call = channel.newCall(method, alternate);
            probes.add(call);
            Metadata metadata = new Metadata();
            metadata.merge(headers);
            call.start(new Listener<S>() {
                
                @Override
                public void onMessage(final S response) {
                    onProbeResponse(call, selected, response);
                }
                
                @Override
                public void onClose(final Status status, final Metadata trailers) {
                    synchronized (KeepAliveCall.this) {
                        probes.remove(call);
                    }
                }
            }, metadata);
            call.request(1);
            call.sendMessage(message);
            call.halfClose();
        }
        
        private synchronized void onProbeResponse(final ClientCall<R, S> call, final Selection selected, final S response) {
            if (probes.remove(call)) {
                selection.set(null);
                clearProbes();
                selected.getMarkSilent().run();
                // Pass the renewal to jetcd before it schedules a replacement stream.
                listener.onMessage(response);
                cancel("Another etcd member answered the renewal first", null);
            }
        }
        
        private synchronized void clearProbes() {
            probeAfter = null;
            // Cancellation can invoke onClose inline.
            Iterator<ClientCall<R, S>> iterator = probes.iterator();
            while (iterator.hasNext()) {
                ClientCall<R, S> each = iterator.next();
                iterator.remove();
                each.cancel("Lease renewal answered or stream closed", null);
            }
        }
    }
}
