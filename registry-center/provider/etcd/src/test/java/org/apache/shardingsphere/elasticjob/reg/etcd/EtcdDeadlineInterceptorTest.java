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
import io.grpc.MethodDescriptor;
import io.grpc.MethodDescriptor.MethodType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class EtcdDeadlineInterceptorTest {
    
    @Test
    void assertUnaryRequestHasDeadline() {
        CallOptions actual = intercept(new EtcdDeadlineInterceptor(5000L), MethodType.UNARY, "etcdserverpb.KV/Put");
        assertNotNull(actual.getDeadline());
        assertTrue(actual.getDeadline().timeRemaining(TimeUnit.MILLISECONDS) <= 5000L);
    }
    
    @Test
    void assertLockRequestHasNoDeadline() {
        assertNull(intercept(new EtcdDeadlineInterceptor(5000L), MethodType.UNARY, "v3lockpb.Lock/Lock").getDeadline());
    }
    
    @Test
    void assertStreamHasNoDeadline() {
        assertNull(intercept(new EtcdDeadlineInterceptor(5000L), MethodType.BIDI_STREAMING, "etcdserverpb.Watch/Watch").getDeadline());
    }
    
    @Test
    void assertDeadlineOfRequestAfterCloseHasPassed() {
        EtcdDeadlineInterceptor interceptor = new EtcdDeadlineInterceptor(5000L);
        interceptor.close();
        assertTrue(intercept(interceptor, MethodType.UNARY, "etcdserverpb.KV/Put").getDeadline().isExpired());
    }
    
    @SuppressWarnings("unchecked")
    private CallOptions intercept(final EtcdDeadlineInterceptor interceptor, final MethodType type, final String methodName) {
        MethodDescriptor.Marshaller<Object> marshaller = mock(MethodDescriptor.Marshaller.class);
        MethodDescriptor<Object, Object> method = MethodDescriptor.newBuilder(marshaller, marshaller).setType(type).setFullMethodName(methodName).build();
        Channel channel = mock(Channel.class);
        interceptor.interceptCall(method, CallOptions.DEFAULT, channel);
        ArgumentCaptor<CallOptions> result = ArgumentCaptor.forClass(CallOptions.class);
        verify(channel).newCall(eq(method), result.capture());
        return result.getValue();
    }
}
