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
import io.grpc.MethodDescriptor;
import lombok.RequiredArgsConstructor;

import java.util.concurrent.TimeUnit;

/**
 * Deadline of the requests to etcd.
 *
 * <p>
 * The jetcd client has no deadline of its requests, so a request waits for as long as etcd cannot be reached.
 * This interceptor gives every unary request a deadline, which cancels the request, so that it is not sent after its caller has given up on it.
 * The request of a lock waits for the holder of the lock, so it has no deadline, and neither have the streams of watches and lease keep alive.
 * </p>
 *
 * <p>
 * Once the interceptor is closed, the deadline of a request has passed already, so that a request which the client retries then fails at once.
 * </p>
 */
@RequiredArgsConstructor
final class EtcdDeadlineInterceptor implements ClientInterceptor {
    
    private static final String LOCK_METHOD_NAME = "v3lockpb.Lock/Lock";
    
    private final long timeoutMilliseconds;
    
    private volatile boolean closed;
    
    void close() {
        closed = true;
    }
    
    @Override
    public <R, S> ClientCall<R, S> interceptCall(final MethodDescriptor<R, S> method, final CallOptions callOptions, final Channel next) {
        boolean bounded = MethodDescriptor.MethodType.UNARY == method.getType() && !LOCK_METHOD_NAME.equals(method.getFullMethodName()) && null == callOptions.getDeadline();
        return next.newCall(method, bounded ? callOptions.withDeadlineAfter(closed ? 0L : timeoutMilliseconds, TimeUnit.MILLISECONDS) : callOptions);
    }
}
