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

package org.apache.shardingsphere.elasticjob.restful;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NettyRestfulServiceStartupFailureTest {
    
    private static final String HOST = "127.0.0.1";
    
    @Test
    void assertEventLoopThreadsEndWhenPortIsOccupied() throws IOException, InterruptedException {
        Set<Thread> threadsBefore = getEventLoopThreads();
        try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
            NettyRestfulServiceConfiguration config = new NettyRestfulServiceConfiguration(occupied.getLocalPort());
            config.setHost(HOST);
            NettyRestfulService restfulService = new NettyRestfulService(config);
            assertThrows(BindException.class, restfulService::startup);
            Set<Thread> threads = getEventLoopThreads();
            threads.removeAll(threadsBefore);
            for (Thread each : threads) {
                each.join(TimeUnit.SECONDS.toMillis(10L));
                assertThat(each.getName(), each.isAlive(), is(false));
            }
            assertDoesNotThrow(restfulService::shutdown);
        }
    }
    
    @Test
    void assertShutdownBeforeStartup() {
        assertDoesNotThrow(() -> new NettyRestfulService(new NettyRestfulServiceConfiguration(0)).shutdown());
    }
    
    private Set<Thread> getEventLoopThreads() {
        return Thread.getAllStackTraces().keySet().stream().filter(each -> each.getName().startsWith("nioEventLoopGroup")).collect(Collectors.toSet());
    }
}
