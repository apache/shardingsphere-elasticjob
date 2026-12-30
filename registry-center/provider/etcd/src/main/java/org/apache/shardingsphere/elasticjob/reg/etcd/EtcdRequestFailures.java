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

import io.etcd.jetcd.common.exception.ClosedClientException;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.nio.channels.ClosedChannelException;
import java.util.concurrent.RejectedExecutionException;

/**
 * Failures of requests to etcd.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class EtcdRequestFailures {
    
    /**
     * Whether a failed request is ignored, because etcd could not be asked, rather than etcd having rejected it.
     *
     * @param ex failure of the request
     * @return whether the failure is ignorable
     */
    static boolean isIgnorable(final Exception ex) {
        // A request with the session lease fails like this after the lease is lost, until the session has granted a new one.
        if (EtcdRegistryCenter.isLeaseNotFound(ex)) {
            return true;
        }
        Status.Code code = null;
        boolean channelClosed = false;
        for (Throwable each = ex; null != each; each = each.getCause()) {
            // The jetcd client of a closed registry center rejects the request, or a watch, whose client tells that it is closed.
            if (each instanceof RejectedExecutionException || each instanceof ClosedClientException) {
                return true;
            }
            // The innermost status is the reason, for example the authentication of a request fails with the status of the request which asks for the token.
            if (each instanceof StatusRuntimeException) {
                code = ((StatusRuntimeException) each).getStatus().getCode();
            }
            if (each instanceof ClosedChannelException) {
                channelClosed = true;
            }
        }
        // gRPC reports UNKNOWN for a lost connection if it notices that the channel is closed before it knows why. A status which etcd sends has no cause.
        return Status.Code.UNAVAILABLE == code || Status.Code.DEADLINE_EXCEEDED == code || Status.Code.CANCELLED == code || Status.Code.UNKNOWN == code && channelClosed;
    }
}
