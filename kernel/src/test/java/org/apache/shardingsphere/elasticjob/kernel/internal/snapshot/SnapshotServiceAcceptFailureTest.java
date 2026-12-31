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
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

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
    
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    
    private Level originalLevel;
    
    private SnapshotService snapshotService;
    
    @BeforeEach
    void setUp() {
        snapshotService = new SnapshotService(regCenter, 0);
        appender.start();
        originalLevel = getLogger().getLevel();
        getLogger().setLevel(Level.ERROR);
        getLogger().setAdditive(false);
        getLogger().addAppender(appender);
    }
    
    @AfterEach
    void tearDown() {
        snapshotService.close();
        getLogger().detachAppender(appender);
        getLogger().setLevel(originalLevel);
        getLogger().setAdditive(true);
    }
    
    @Test
    void assertBackOffWhileAcceptKeepsFailing() throws InterruptedException {
        try (MockedConstruction<ServerSocket> ignored = mockServerSocket(this::failToAccept)) {
            snapshotService.listen();
            TimeUnit.MILLISECONDS.sleep(500L);
        }
        assertThat(acceptCount.get(), lessThan(10));
    }
    
    @Test
    void assertServeAfterAcceptFailures() throws IOException {
        Socket socket = mockDumpRequest();
        assertServe(count -> 3 == count ? socket : failToAccept(count));
    }
    
    @Test
    void assertServeAfterRuntimeExceptionOfAccept() throws IOException {
        Socket socket = mockDumpRequest();
        assertServe(count -> {
            if (1 == count) {
                throw new SecurityException("Rejected client");
            }
            return 2 == count ? socket : failToAccept(count);
        });
    }
    
    @Test
    void assertServeAfterAcceptFailureWithInterruptFlag() throws IOException {
        Socket socket = mockDumpRequest();
        assertServe(count -> {
            if (1 == count) {
                Thread.currentThread().interrupt();
            }
            return 2 == count ? socket : failToAccept(count);
        });
    }
    
    @Test
    void assertLogFirstFailureOfEachSeriesOnly() throws IOException {
        Socket socket = mock(Socket.class);
        when(socket.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(socket.getOutputStream()).thenReturn(output);
        try (MockedConstruction<ServerSocket> ignored = mockServerSocket(count -> 3 == count ? socket : failToAccept(count))) {
            snapshotService.listen();
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> acceptCount.get() >= 6);
        }
        String expectedMessage = "ElasticJob: Snapshot service open socket failure, 1 failures in a row, error is: ";
        assertThat(getAcceptFailureMessages(), is(Arrays.asList(expectedMessage, expectedMessage)));
    }
    
    @Test
    void assertServeByOneThreadAfterListenAgainDuringPause() throws InterruptedException {
        Set<Thread> threads = ConcurrentHashMap.newKeySet();
        try (MockedConstruction<ServerSocket> ignored = mockServerSocket(this::failToAccept)) {
            snapshotService.listen();
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).until(() -> acceptCount.get() >= 5);
            snapshotService.close();
        }
        try (MockedConstruction<ServerSocket> ignored = mockServerSocket(count -> {
            threads.add(Thread.currentThread());
            return failToAccept(count);
        })) {
            snapshotService.listen();
            TimeUnit.MILLISECONDS.sleep(500L);
        }
        assertThat(threads.size(), is(1));
    }
    
    private void assertServe(final AcceptBehavior acceptBehavior) {
        try (MockedConstruction<ServerSocket> ignored = mockServerSocket(acceptBehavior)) {
            snapshotService.listen();
            Awaitility.await().atMost(5L, TimeUnit.SECONDS).untilAsserted(() -> assertThat(output.toString("UTF-8"), is("/test_job/config | value\n")));
        }
    }
    
    private Socket mockDumpRequest() throws IOException {
        when(regCenter.getChildrenKeys("/test_job")).thenReturn(Collections.singletonList("config"));
        when(regCenter.getChildrenKeys("/test_job/config")).thenReturn(Collections.emptyList());
        when(regCenter.getDirectly("/test_job/config")).thenReturn("value");
        when(regCenter.get("/test_job/config")).thenReturn("value");
        Socket result = mock(Socket.class);
        when(result.getInputStream()).thenReturn(new ByteArrayInputStream((SnapshotService.DUMP_COMMAND + "test_job\n").getBytes(StandardCharsets.UTF_8)));
        when(result.getOutputStream()).thenReturn(output);
        return result;
    }
    
    private Socket failToAccept(final int count) throws IOException {
        throw new IOException("Too many open files");
    }
    
    private MockedConstruction<ServerSocket> mockServerSocket(final AcceptBehavior acceptBehavior) {
        return mockConstruction(ServerSocket.class, (mock, context) -> {
            AtomicBoolean closed = new AtomicBoolean();
            when(mock.isClosed()).thenAnswer(invocation -> closed.get());
            doAnswer(invocation -> {
                closed.set(true);
                return null;
            }).when(mock).close();
            when(mock.accept()).thenAnswer(invocation -> acceptBehavior.accept(acceptCount.incrementAndGet()));
        });
    }
    
    private List<String> getAcceptFailureMessages() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).filter(each -> each.contains("open socket failure")).collect(Collectors.toList());
    }
    
    private Logger getLogger() {
        return (Logger) LoggerFactory.getLogger(SnapshotService.class);
    }
    
    @FunctionalInterface
    private interface AcceptBehavior {
        
        Socket accept(int count) throws IOException;
    }
}
