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

package org.apache.shardingsphere.elasticjob.reg.nacos;

import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NacosRegistryCenterTimeTest {
    
    private static final long ONE_HOUR = 3600000L;
    
    private final List<ServerSocket> serverSockets = new ArrayList<>();
    
    @AfterEach
    void tearDown() throws IOException {
        for (ServerSocket each : serverSockets) {
            each.close();
        }
    }
    
    @Test
    void assertGetTimeOfServerAheadOfLocalClock() throws IOException {
        assertTimeOffset(startServer("200 OK", () -> toDateHeader(ONE_HOUR)), ONE_HOUR);
    }
    
    @Test
    void assertGetTimeOfServerBehindLocalClockFromRejectedRequest() throws IOException {
        assertTimeOffset("nacos://" + startServer("403 Forbidden", () -> toDateHeader(-ONE_HOUR)), -ONE_HOUR);
    }
    
    @Test
    void assertGetTimeOfNextServerIfOneCannotBeReached() throws IOException {
        String unreachable;
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            unreachable = "127.0.0.1:" + serverSocket.getLocalPort();
        }
        assertTimeOffset(unreachable + ", http://" + startServer("200 OK", () -> toDateHeader(ONE_HOUR)), ONE_HOUR);
    }
    
    @Test
    void assertGetTimeFailsWithoutDateHeader() throws IOException {
        String address = startServer("200 OK", () -> "");
        assertThrows(RegException.class, () -> getRegistryCenterTime(address));
    }
    
    private void assertTimeOffset(final String serverLists, final long expectedOffset) {
        long before = System.currentTimeMillis();
        long actual = getRegistryCenterTime(serverLists);
        // The header has whole seconds only.
        assertThat(actual, greaterThanOrEqualTo(before + expectedOffset - 1000L));
        assertThat(actual, lessThanOrEqualTo(System.currentTimeMillis() + expectedOffset + 1000L));
    }
    
    private long getRegistryCenterTime(final String serverLists) {
        return new NacosRegistryCenter(new NacosConfiguration(serverLists, "test")).getRegistryCenterTime("/job/systemTime/current");
    }
    
    private static String toDateHeader(final long offset) {
        return "Date: " + DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC).plusNanos(offset * 1000000L)) + "\r\n";
    }
    
    // The HTTP server of the JDK always sets its own Date header, so the response is written to a socket.
    private String startServer(final String status, final Supplier<String> dateHeader) throws IOException {
        ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        serverSockets.add(serverSocket);
        CompletableFuture.runAsync(() -> {
            try (
                    Socket socket = serverSocket.accept();
                    BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))) {
                String line = reader.readLine();
                while (null != line && !line.isEmpty()) {
                    line = reader.readLine();
                }
                String response = "HTTP/1.1 " + status + "\r\n" + dateHeader.get() + "Content-Length: 0\r\nConnection: close\r\n\r\n";
                socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
            } catch (final IOException ignored) {
            }
        });
        return "127.0.0.1:" + serverSocket.getLocalPort();
    }
}
