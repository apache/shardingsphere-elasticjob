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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import org.slf4j.LoggerFactory;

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
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    
    private Level originalLevel;
    
    @BeforeEach
    void setUp() {
        appender.start();
        originalLevel = getLogger().getLevel();
        getLogger().setLevel(Level.WARN);
        getLogger().setAdditive(false);
        getLogger().addAppender(appender);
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
        getLogger().detachAppender(appender);
        getLogger().setLevel(originalLevel);
        getLogger().setAdditive(true);
    }
    
    @Test
    void assertListenWithIdleConnection() throws IOException {
        mockJob("value");
        openClient("");
        assertThat(readLine(openClient("dump@test_job\n")), is("/test_job/config | value"));
    }
    
    @Test
    void assertListenWithIncompleteCommand() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 500L);
        assertTrue(isClosedByServer(openClient("dump@test_job")));
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertListenWithTooLongCommand() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 60_000L);
        char[] command = new char[2000];
        Arrays.fill(command, 'a');
        assertTrue(isClosedByServer(openClient("dump@" + new String(command))));
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertListenWithConnectionBeyondLimit() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 60_000L);
        for (int i = 0; i < 16; i++) {
            openClient("");
        }
        assertTrue(isClosedByServer(openClient("")));
    }
    
    @Test
    void assertListenWithUnreadResponse() throws IOException {
        // Long enough for the client to receive the first byte before the connection is reset.
        ReflectionUtils.setFieldValue(snapshotService, "writeTimeoutMillis", 2_000L);
        mockJob(newLargeValue());
        Socket client = openClientWhichReadsFirstByte();
        Set<?> connections = (Set<?>) ReflectionUtils.getFieldValue(snapshotService, "connections");
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(connections::isEmpty);
        assertThrows(SocketException.class, () -> readUntilClosed(client));
        awaitIdleConnectionThread();
        assertThat(getLogMessages(Level.WARN), is(Collections.singletonList("ElasticJob: Snapshot service close a connection, as the response is not sent within 2000 milliseconds")));
        assertTrue(getLogMessages(Level.ERROR).isEmpty());
    }
    
    @Test
    void assertCloseWithResponseBeingSent() throws IOException {
        String value = newLargeValue();
        mockJob(value);
        Socket client = openClientWhichReadsFirstByte();
        snapshotService.close();
        assertThat(1L + readUntilClosed(client), is((long) "/test_job/config | \n".length() + value.length()));
    }
    
    @Test
    void assertCloseWithUnreadResponse() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "writeTimeoutMillis", 2_000L);
        mockJob(newLargeValue());
        Socket client = openClientWhichReadsFirstByte();
        snapshotService.close();
        Set<?> connections = (Set<?>) ReflectionUtils.getFieldValue(snapshotService, "connections");
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(connections::isEmpty);
        assertThrows(SocketException.class, () -> readUntilClosed(client));
    }
    
    @Test
    void assertCloseWithResponseNotReady() throws IOException {
        CountDownLatch dumping = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        when(regCenter.getChildrenKeys("/test_job")).thenAnswer(invocation -> {
            dumping.countDown();
            awaitLatch(closed);
            return Collections.emptyList();
        });
        Socket client = openClient("dump@test_job\n");
        awaitLatch(dumping);
        snapshotService.close();
        assertTrue(isClosedByServer(client));
        closed.countDown();
        awaitIdleConnectionThread();
        assertTrue(getLogMessages(Level.ERROR).isEmpty());
    }
    
    @Test
    void assertListenWithCommandTimeoutLog() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 500L);
        assertTrue(isClosedByServer(openClient("")));
        awaitIdleConnectionThread();
        assertThat(getLogMessages(Level.WARN), is(Collections.singletonList("ElasticJob: Snapshot service close a connection, as the command is not complete within 500 milliseconds")));
        assertTrue(getLogMessages(Level.ERROR).isEmpty());
    }
    
    @Test
    void assertListenWithCountedConnectionNotYetClosed() throws IOException {
        CountDownLatch latch = new CountDownLatch(1);
        ReflectionUtils.setFieldValue(snapshotService, "connections", new CopyOnWriteArraySet<Object>() {
            
            @Override
            public boolean remove(final Object element) {
                awaitLatch(latch);
                return super.remove(element);
            }
        });
        mockJob("value");
        Socket client = openClient("dump@test_job\n");
        BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
        assertThat(reader.readLine(), is("/test_job/config | value"));
        client.setSoTimeout(500);
        assertThrows(SocketTimeoutException.class, reader::readLine);
        latch.countDown();
        assertThat(reader.readLine(), nullValue());
    }
    
    @Test
    void assertListenWithThreadsStillClosingConnections() throws IOException {
        CountDownLatch latch = new CountDownLatch(1);
        ReflectionUtils.setFieldValue(snapshotService, "connections", new CopyOnWriteArraySet<Object>() {
            
            @Override
            public boolean remove(final Object element) {
                boolean result = super.remove(element);
                awaitLatch(latch);
                return result;
            }
        });
        mockJob("value");
        for (int i = 0; i < 16; i++) {
            assertThat(readLine(openClient("dump@test_job\n")), is("/test_job/config | value"));
        }
        Socket client = openClient("dump@test_job\n");
        client.setSoTimeout(500);
        assertThrows(SocketTimeoutException.class, () -> readLine(client));
        latch.countDown();
        client.setSoTimeout(3000);
        assertThat(readLine(client), is("/test_job/config | value"));
    }
    
    @Test
    void assertListenWithRepeatedRejections() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 60_000L);
        ReflectionUtils.setFieldValue(snapshotService, "rejectionLogIntervalMillis", 2_000L);
        for (int i = 0; i < 16; i++) {
            openClient("");
        }
        for (int i = 0; i < 3; i++) {
            assertTrue(isClosedByServer(openClient("")));
        }
        String message = "ElasticJob: Snapshot service is serving 16 connections already, close the new one, %d others closed since this was logged last";
        assertThat(getLogMessages(Level.WARN), is(Collections.singletonList(String.format(message, 0))));
        AtomicInteger rejections = new AtomicInteger(3);
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).pollInterval(100L, TimeUnit.MILLISECONDS).until(() -> {
            assertTrue(isClosedByServer(openClient("")));
            rejections.incrementAndGet();
            return 2 == getLogMessages(Level.WARN).size();
        });
        // Every rejection between the two messages is counted by the second one.
        assertThat(getLogMessages(Level.WARN).get(1), is(String.format(message, rejections.get() - 2)));
    }
    
    @Test
    void assertCloseWithFailedCommand() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 60_000L);
        Socket client = openClient("");
        awaitScheduledTimeout();
        reset(client);
        awaitNoConnection();
        snapshotService.close();
        awaitNoTimeoutThread();
    }
    
    @Test
    void assertCloseWithFailedResponse() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "writeTimeoutMillis", 60_000L);
        mockJob(newLargeValue());
        reset(openClientWhichReadsFirstByte());
        awaitNoConnection();
        snapshotService.close();
        awaitNoTimeoutThread();
    }
    
    @Test
    void assertCloseWithResponseAboutToBeSent() throws IOException {
        CountDownLatch closing = new CountDownLatch(1);
        CountDownLatch responded = new CountDownLatch(1);
        ReflectionUtils.setFieldValue(snapshotService, "respondingConnections", new CopyOnWriteArraySet<Object>() {
            
            @Override
            public boolean contains(final Object element) {
                boolean result = super.contains(element);
                closing.countDown();
                // Gives the connection thread time to send the response, unless it waits for close() to finish.
                awaitBriefly(responded);
                return result;
            }
            
            @Override
            public boolean remove(final Object element) {
                boolean result = super.remove(element);
                responded.countDown();
                return result;
            }
        });
        when(regCenter.getChildrenKeys("/test_job")).thenAnswer(invocation -> {
            awaitLatch(closing);
            return Collections.singletonList("config");
        });
        when(regCenter.getChildrenKeys("/test_job/config")).thenReturn(Collections.emptyList());
        when(regCenter.getDirectly("/test_job/config")).thenReturn("value");
        when(regCenter.get("/test_job/config")).thenReturn("value");
        Socket client = openClient("dump@test_job\n");
        awaitConnection();
        snapshotService.close();
        assertTrue(isClosedByServer(client));
    }
    
    @Test
    void assertDumpJobWithoutResponse() {
        IOException actual = assertThrows(IOException.class, () -> SnapshotService.dumpJob("127.0.0.1", port, "test_job/"));
        assertThat(actual.getMessage(), is("The snapshot service closed the connection without a response"));
    }
    
    @Test
    void assertCloseWithServedConnection() throws IOException {
        ReflectionUtils.setFieldValue(snapshotService, "commandTimeoutMillis", 60_000L);
        Socket client = openClient("");
        Set<?> connections = (Set<?>) ReflectionUtils.getFieldValue(snapshotService, "connections");
        Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> 1 == connections.size());
        snapshotService.close();
        assertTrue(isClosedByServer(client));
    }
    
    @Test
    void assertListenWithDaemonThreads() throws IOException {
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
    
    private String newLargeValue() {
        // Larger than the buffers of both sockets, so that writing it blocks while the client does not read.
        char[] result = new char[16 * 1024 * 1024];
        Arrays.fill(result, '-');
        return new String(result);
    }
    
    private Socket openClientWhichReadsFirstByte() throws IOException {
        Socket result = openClient("dump@test_job\n");
        // Filtering the IP addresses of a large value takes a while before the response is written.
        result.setSoTimeout(60_000);
        assertThat(result.getInputStream().read(), is((int) '/'));
        return result;
    }
    
    private long readUntilClosed(final Socket socket) throws IOException {
        long result = 0L;
        byte[] buffer = new byte[64 * 1024];
        for (int length = socket.getInputStream().read(buffer); -1 != length; length = socket.getInputStream().read(buffer)) {
            result += length;
        }
        return result;
    }
    
    private void awaitIdleConnectionThread() {
        String prefix = "elasticjob-snapshot-service-" + port + "-connection";
        // An idle thread of the pool waits with a timeout, so whatever it logs for its connection has been logged.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> getThreads(prefix).stream().allMatch(each -> Thread.State.TIMED_WAITING == each.getState()));
    }
    
    private void awaitLatch(final CountDownLatch latch) {
        try {
            assertTrue(latch.await(30L, TimeUnit.SECONDS));
        } catch (final InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
    
    @SuppressWarnings("unchecked")
    private Set<Socket> getConnections() {
        return (Set<Socket>) ReflectionUtils.getFieldValue(snapshotService, "connections");
    }
    
    private void reset(final Socket socket) throws IOException {
        socket.setSoLinger(true, 0);
        socket.close();
    }
    
    private void awaitConnection() {
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> 1 == getConnections().size());
    }
    
    private void awaitNoConnection() {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> getConnections().isEmpty());
    }
    
    private void awaitScheduledTimeout() {
        String prefix = "elasticjob-snapshot-service-" + port + "-timeout";
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> getThreads(prefix).stream().anyMatch(each -> Thread.State.TIMED_WAITING == each.getState()));
    }
    
    private void awaitNoTimeoutThread() {
        // The thread which closes connections in time stays as long as one of its tasks has neither run nor been cancelled.
        String prefix = "elasticjob-snapshot-service-" + port + "-timeout";
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> getThreads(prefix).isEmpty());
    }
    
    private void awaitBriefly(final CountDownLatch latch) {
        try {
            latch.await(2L, TimeUnit.SECONDS);
        } catch (final InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
    
    private List<String> getLogMessages(final Level level) {
        return appender.list.stream().filter(each -> level == each.getLevel()).map(ILoggingEvent::getFormattedMessage).collect(Collectors.toList());
    }
    
    private Logger getLogger() {
        return (Logger) LoggerFactory.getLogger(SnapshotService.class);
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
