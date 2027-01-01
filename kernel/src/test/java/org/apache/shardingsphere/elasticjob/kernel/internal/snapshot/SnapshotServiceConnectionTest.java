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
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SnapshotServiceConnectionTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    private final Collection<Socket> clients = new ArrayList<>();
    
    private SnapshotService snapshotService;
    
    private int port;
    
    @BeforeEach
    void setUp() {
        snapshotService = new SnapshotService(regCenter, 0);
        snapshotService.listen();
        port = ((ServerSocket) ReflectionUtils.getFieldValue(snapshotService, "serverSocket")).getLocalPort();
    }
    
    @AfterEach
    void tearDown() throws IOException {
        for (Socket each : clients) {
            each.close();
        }
        snapshotService.close();
    }
    
    @Test
    void assertIdleConnectionDoesNotBlockOtherClients() throws IOException {
        mockJob("value");
        openClient("");
        assertThat(readLine(openClient("dump@test_job\n")), is("/test_job/config | value"));
    }
    
    @Test
    void assertCloseConnectionWhichSendsNoCompleteCommandInTime() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 500L);
        assertTrue(isClosedByServer(openClient("dump@test_job")));
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertRejectTooLongCommand() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 60_000L);
        char[] command = new char[2000];
        Arrays.fill(command, 'a');
        assertTrue(isClosedByServer(openClient("dump@" + new String(command))));
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertCloseConnectionBeyondLimit() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 60_000L);
        for (int i = 0; i < 16; i++) {
            openClient("");
        }
        assertTrue(isClosedByServer(openClient("")));
    }
    
    @Test
    void assertCloseConnectionWhichDoesNotReadResponse() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "writeTimeoutMillis", 500L);
        // Larger than the buffers of both sockets, so that writing it blocks while the client does not read.
        char[] value = new char[16 * 1024 * 1024];
        Arrays.fill(value, 'a');
        mockJob(new String(value));
        Socket client = openClient("dump@test_job\n");
        Set<?> connections = (Set<?>) ReflectionUtils.getFieldValue(snapshotService, "connections");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> 1 == connections.size());
        // Filtering the IP addresses of a value of this size takes a while before the response is written.
        Awaitility.await().atMost(60L, TimeUnit.SECONDS).until(connections::isEmpty);
        assertTrue(countBytesUntilClosed(client) < value.length);
    }
    
    @Test
    void assertCloseServedConnectionsOnClose() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 60_000L);
        Socket client = openClient("");
        Set<?> connections = (Set<?>) ReflectionUtils.getFieldValue(snapshotService, "connections");
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> 1 == connections.size());
        snapshotService.close();
        assertTrue(isClosedByServer(client));
    }
    
    @Test
    void assertServeByDaemonThreads() throws IOException {
        openClient("");
        String prefix = "elasticjob-snapshot-service-" + port;
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> 3 == getThreads(prefix).size());
        assertTrue(getThreads(prefix).stream().allMatch(Thread::isDaemon));
    }
    
    @Test
    void assertDumpJobWithTimeouts() throws IOException {
        try (
                MockedConstruction<Socket> mocked = mockConstruction(Socket.class, (mock, context) -> {
                    when(mock.getInputStream()).thenReturn(new ByteArrayInputStream("value\n".getBytes(StandardCharsets.UTF_8)));
                    when(mock.getOutputStream()).thenReturn(new ByteArrayOutputStream());
                })) {
            assertThat(SnapshotService.dumpJob("127.0.0.1", 9888, "test_job"), is("value\n"));
            Socket socket = mocked.constructed().get(0);
            verify(socket).connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 9888), 10_000);
            verify(socket).setSoTimeout(60_000);
        }
    }
    
    private void mockJob(final String value) {
        when(regCenter.getChildrenKeys("/test_job")).thenReturn(Collections.singletonList("config"));
        when(regCenter.getChildrenKeys("/test_job/config")).thenReturn(Collections.emptyList());
        when(regCenter.getDirectly("/test_job/config")).thenReturn(value);
        when(regCenter.get("/test_job/config")).thenReturn(value);
    }
    
    private Socket openClient(final String content) throws IOException {
        Socket result = new Socket("127.0.0.1", port);
        clients.add(result);
        result.setSoTimeout(3000);
        result.getOutputStream().write(content.getBytes(StandardCharsets.UTF_8));
        return result;
    }
    
    private String readLine(final Socket socket) throws IOException {
        return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)).readLine();
    }
    
    private long countBytesUntilClosed(final Socket socket) throws IOException {
        long result = 0L;
        byte[] buffer = new byte[64 * 1024];
        try {
            for (int length = socket.getInputStream().read(buffer); -1 != length; length = socket.getInputStream().read(buffer)) {
                result += length;
            }
        } catch (final SocketException ignored) {
            // The connection is reset.
        }
        return result;
    }
    
    private boolean isClosedByServer(final Socket socket) throws IOException {
        try {
            return -1 == socket.getInputStream().read();
        } catch (final SocketException ignored) {
            // The connection is reset if the server closes it before reading all that was sent.
            return true;
        }
    }
    
    private List<Thread> getThreads(final String prefix) {
        List<Thread> result = new ArrayList<>(Thread.getAllStackTraces().keySet());
        result.removeIf(each -> !each.getName().startsWith(prefix));
        return result;
    }
}
