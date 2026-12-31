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

package org.apache.shardingsphere.elasticjob.kernel.internal.snapshot;

import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.lessThan;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SnapshotServiceAcceptFailureTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    private final AtomicInteger acceptCount = new AtomicInteger();
    
    @Test
    void assertBackOffWhileAcceptKeepsFailing() throws InterruptedException {
        SnapshotService snapshotService = new SnapshotService(regCenter, 0);
        try (MockedConstruction<ServerSocket> ignored = mockServerSocket(Integer.MAX_VALUE, null)) {
            snapshotService.listen();
            TimeUnit.MILLISECONDS.sleep(500L);
        } finally {
            snapshotService.close();
        }
        assertThat(acceptCount.get(), lessThan(10));
    }
    
    @Test
    void assertServeAfterAcceptFailures() throws IOException {
        when(regCenter.getChildrenKeys("/test_job")).thenReturn(Collections.singletonList("config"));
        when(regCenter.getChildrenKeys("/test_job/config")).thenReturn(Collections.emptyList());
        when(regCenter.getDirectly("/test_job/config")).thenReturn("value");
        when(regCenter.get("/test_job/config")).thenReturn("value");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Socket socket = mock(Socket.class);
        when(socket.getInputStream()).thenReturn(new ByteArrayInputStream((SnapshotService.DUMP_COMMAND + "test_job\n").getBytes(StandardCharsets.UTF_8)));
        when(socket.getOutputStream()).thenReturn(output);
        SnapshotService snapshotService = new SnapshotService(regCenter, 0);
        try (MockedConstruction<ServerSocket> ignored = mockServerSocket(2, socket)) {
            snapshotService.listen();
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).untilAsserted(() -> assertThat(output.toString("UTF-8"), is("/test_job/config | value\n")));
        } finally {
            snapshotService.close();
        }
    }
    
    private MockedConstruction<ServerSocket> mockServerSocket(final int failures, final Socket socket) {
        AtomicBoolean closed = new AtomicBoolean();
        return mockConstruction(ServerSocket.class, (mock, context) -> {
            when(mock.isClosed()).thenAnswer(invocation -> closed.get());
            doAnswer(invocation -> {
                closed.set(true);
                return null;
            }).when(mock).close();
            when(mock.accept()).thenAnswer(invocation -> {
                if (closed.get() || acceptCount.incrementAndGet() != failures + 1) {
                    throw new IOException("Too many open files");
                }
                return socket;
            });
        });
    }
}
