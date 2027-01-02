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
import io.grpc.LoadBalancer;
import io.grpc.LoadBalancer.Helper;
import io.grpc.LoadBalancer.PickResult;
import io.grpc.LoadBalancer.PickSubchannelArgs;
import io.grpc.LoadBalancer.Subchannel;
import io.grpc.LoadBalancer.SubchannelPicker;
import io.grpc.LoadBalancerProvider;
import io.grpc.LoadBalancerRegistry;
import io.grpc.util.ForwardingLoadBalancerHelper;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Round robin which avoids the member that stopped answering lease renewals.
 */
public final class EtcdLoadBalancerProvider extends LoadBalancerProvider {
    
    static final String POLICY = "elasticjob_etcd";
    
    static final Duration KEEP_ALIVE_TIME = Duration.ofSeconds(10L);
    
    static final Duration KEEP_ALIVE_TIMEOUT = Duration.ofSeconds(3L);
    
    // The interceptor creates the call before gRPC picks its member. Only the picker knows which member the stream should report.
    static final CallOptions.Key<AtomicReference<Selection>> SELECTION = CallOptions.Key.create("elasticjob-etcd-selection");
    
    static final CallOptions.Key<Subchannel> AVOID = CallOptions.Key.create("elasticjob-etcd-avoid");
    
    @Override
    public boolean isAvailable() {
        return true;
    }
    
    @Override
    public int getPriority() {
        return 5;
    }
    
    @Override
    public String getPolicyName() {
        return POLICY;
    }
    
    @Override
    public LoadBalancer newLoadBalancer(final Helper helper) {
        return LoadBalancerRegistry.getDefaultRegistry().getProvider("round_robin").newLoadBalancer(new EtcdHelper(helper, Deadline.getSystemTicker()));
    }
    
    @Getter
    @RequiredArgsConstructor
    static final class Selection {
        
        private final Subchannel member;
        
        private final Runnable markSilent;
    }
    
    @RequiredArgsConstructor
    static final class EtcdHelper extends ForwardingLoadBalancerHelper {
        
        private final Helper helper;
        
        private final Deadline.Ticker ticker;
        
        private Subchannel silent;
        
        private Deadline retry;
        
        @Override
        protected Helper delegate() {
            return helper;
        }
        
        @Override
        public void updateBalancingState(final ConnectivityState newState, final SubchannelPicker picker) {
            helper.updateBalancingState(newState, new SubchannelPicker() {
                
                @Override
                public PickResult pickSubchannel(final PickSubchannelArgs args) {
                    return pick(picker, args);
                }
            });
        }
        
        // Other calls also advance round robin. Without skipping the silent member, the new stream can pick the same member again.
        // Pick only once more: if no other member is ready, keep trying the only one.
        private synchronized PickResult pick(final SubchannelPicker picker, final PickSubchannelArgs args) {
            PickResult result = picker.pickSubchannel(args);
            Subchannel avoid = args.getCallOptions().getOption(AVOID);
            if (null != result.getSubchannel() && (result.getSubchannel() == avoid || result.getSubchannel() == silent && !retry.isExpired())) {
                result = picker.pickSubchannel(args);
            }
            AtomicReference<Selection> callback = args.getCallOptions().getOption(SELECTION);
            Subchannel selected = result.getSubchannel();
            if (null != selected && null != callback) {
                callback.set(new Selection(selected, () -> markSilent(selected)));
            }
            return result;
        }
        
        // Allow a slow member back after one HTTP/2 keep alive interval and its timeout.
        private synchronized void markSilent(final Subchannel member) {
            retry = Deadline.after(KEEP_ALIVE_TIME.plus(KEEP_ALIVE_TIMEOUT).toMillis(), TimeUnit.MILLISECONDS, ticker);
            silent = member;
        }
    }
}
