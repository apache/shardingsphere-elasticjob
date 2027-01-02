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

package org.apache.shardingsphere.elasticjob.error.handler.email;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.mail.MessagingException;
import javax.net.SocketFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmailJobErrorHandlerResourceTest {
    
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void assertNoThreadAndNoSocketLeftIfSmtpServerDoesNotAnswer(final boolean useSsl) throws IOException {
        try (ServerSocket silentServer = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            EmailJobErrorHandler handler = new EmailJobErrorHandler();
            handler.init(createProperties(silentServer.getLocalPort(), useSsl));
            Set<Thread> threadsBefore = getNonDaemonThreads();
            handler.handleException("test_job", new RuntimeException("test"));
            Set<Thread> leftThreads = getNonDaemonThreads();
            leftThreads.removeAll(threadsBefore);
            assertTrue(leftThreads.isEmpty(), leftThreads.toString());
            try (Socket accepted = silentServer.accept()) {
                accepted.setSoTimeout(5000);
                // Reading reaches the end of the stream only if the handler has closed the connection.
                assertTimeoutPreemptively(Duration.ofSeconds(10L), () -> readToEnd(accepted.getInputStream()));
            }
        }
    }
    
    @Test
    void assertHandleExceptionReturnsIfSmtpServerStopsReading() throws IOException {
        try (ServerSocket server = new ServerSocket()) {
            server.setReceiveBufferSize(1024);
            server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            final CompletableFuture<Socket> connection = CompletableFuture.supplyAsync(() -> acceptAndStopReadingAtData(server));
            EmailJobErrorHandler handler = new EmailJobErrorHandler();
            Properties props = createProperties(server.getLocalPort(), false);
            props.setProperty(EmailPropertiesConstants.READ_TIMEOUT_MILLISECONDS, "2000");
            handler.init(props);
            // The message is larger than the socket buffers, so writing it cannot complete.
            RuntimeException cause = new RuntimeException(String.join("", Collections.nCopies(16 * 1024 * 1024, "x")));
            assertTimeoutPreemptively(Duration.ofSeconds(30L), () -> handler.handleException("test_job", cause));
            // A read timeout would not be a SocketException, so this is the write which was cut off.
            assertThat(((MessagingException) cause.getSuppressed()[0]).getNextException(), instanceOf(SocketException.class));
            connection.join().close();
        }
    }
    
    @Test
    void assertUnsupportedSocketCreations() {
        SocketFactory actual = new WriteTimeoutSocketFactory(1);
        InetAddress address = InetAddress.getLoopbackAddress();
        assertThrows(UnsupportedOperationException.class, () -> actual.createSocket("localhost", 25));
        assertThrows(UnsupportedOperationException.class, () -> actual.createSocket("localhost", 25, address, 0));
        assertThrows(UnsupportedOperationException.class, () -> actual.createSocket(address, 25));
        assertThrows(UnsupportedOperationException.class, () -> actual.createSocket(address, 25, address, 0));
    }
    
    @Test
    void assertWriteSingleByte() throws IOException {
        WriteTimeoutSocketFactory factory = new WriteTimeoutSocketFactory(5000);
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket socket = factory.createSocket();
            socket.connect(server.getLocalSocketAddress());
            try (Socket accepted = server.accept()) {
                socket.getOutputStream().write('x');
                assertThat(accepted.getInputStream().read(), is((int) 'x'));
            }
            factory.closeSocket();
            assertTrue(socket.isClosed());
        }
    }
    
    private Socket acceptAndStopReadingAtData(final ServerSocket server) {
        try {
            Socket result = server.accept();
            BufferedReader reader = new BufferedReader(new InputStreamReader(result.getInputStream(), StandardCharsets.US_ASCII));
            reply(result, "220 ready");
            String line;
            while (null != (line = reader.readLine())) {
                if (line.startsWith("EHLO")) {
                    reply(result, "250 AUTH PLAIN");
                } else if (line.startsWith("AUTH")) {
                    reply(result, "235 authenticated");
                } else if ("DATA".equals(line)) {
                    reply(result, "354 go ahead");
                    break;
                } else {
                    reply(result, "250 ok");
                }
            }
            return result;
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
    
    private void reply(final Socket socket, final String reply) throws IOException {
        socket.getOutputStream().write((reply + "\r\n").getBytes(StandardCharsets.US_ASCII));
    }
    
    private Set<Thread> getNonDaemonThreads() {
        // The thread of the preemptive timeout of JUnit is not a thread of the handler.
        return Thread.getAllStackTraces().keySet().stream().filter(each -> !each.isDaemon() && !each.getName().startsWith("junit-")).collect(Collectors.toSet());
    }
    
    private void readToEnd(final InputStream inputStream) throws IOException {
        byte[] buffer = new byte[1024];
        while (-1 != inputStream.read(buffer)) {
            continue;
        }
    }
    
    private Properties createProperties(final int port, final boolean useSsl) {
        Properties result = new Properties();
        result.setProperty(EmailPropertiesConstants.HOST, "127.0.0.1");
        result.setProperty(EmailPropertiesConstants.PORT, Integer.toString(port));
        result.setProperty(EmailPropertiesConstants.USERNAME, "user");
        result.setProperty(EmailPropertiesConstants.PASSWORD, "password");
        result.setProperty(EmailPropertiesConstants.FROM, "from@example.com");
        result.setProperty(EmailPropertiesConstants.TO, "to@example.com");
        result.setProperty(EmailPropertiesConstants.IS_USE_SSL, Boolean.toString(useSsl));
        result.setProperty(EmailPropertiesConstants.READ_TIMEOUT_MILLISECONDS, "500");
        return result;
    }
}
