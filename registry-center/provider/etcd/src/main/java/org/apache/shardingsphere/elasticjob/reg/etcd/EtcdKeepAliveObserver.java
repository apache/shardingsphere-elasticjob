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

import io.etcd.jetcd.lease.LeaseKeepAliveResponse;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.function.LongConsumer;

/**
 * Keep alive observer of etcd lease.
 *
 * <p>
 * The TTL which each keep alive response carries is passed to the kept alive callback.
 * </p>
 *
 * <p>
 * The jetcd client calls {@link #onError(Throwable)} when etcd answers that the lease does not exist any more,
 * and calls {@link #onCompleted()} when no keep alive response arrives within the TTL of the lease.
 * Both mean that the lease is lost, so the lost callback is invoked with the id of the lease.
 * The callbacks run on a thread of the jetcd client, so they must not block.
 * </p>
 */
@RequiredArgsConstructor
@Slf4j
final class EtcdKeepAliveObserver implements StreamObserver<LeaseKeepAliveResponse> {
    
    private final long leaseId;
    
    private final LongConsumer keptAliveCallback;
    
    private final LongConsumer lostCallback;
    
    @Override
    public void onNext(final LeaseKeepAliveResponse response) {
        log.trace("Elastic job: etcd lease {} is kept alive, TTL is {} seconds.", Long.toHexString(leaseId), response.getTTL());
        keptAliveCallback.accept(response.getTTL());
    }
    
    @Override
    public void onError(final Throwable throwable) {
        log.debug("Elastic job: keep alive of etcd lease {} failed.", Long.toHexString(leaseId), throwable);
        lostCallback.accept(leaseId);
    }
    
    @Override
    public void onCompleted() {
        log.debug("Elastic job: etcd lease {} is not kept alive within its TTL.", Long.toHexString(leaseId));
        lostCallback.accept(leaseId);
    }
}
