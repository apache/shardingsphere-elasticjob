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

package org.apache.shardingsphere.elasticjob.restful.pipeline;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.apache.shardingsphere.elasticjob.restful.NettyRestfulServiceConfiguration;
import org.apache.shardingsphere.elasticjob.restful.controller.IndexController;
import org.apache.shardingsphere.elasticjob.restful.pipeline.RestfulServiceChannelInitializer.IdleConnectionCloser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestfulServiceChannelInitializerTest {
    
    private final AtomicInteger requestCount = new AtomicInteger();
    
    private EmbeddedChannel channel;
    
    @BeforeEach
    void setUp() {
        NettyRestfulServiceConfiguration config = new NettyRestfulServiceConfiguration(0);
        config.addControllerInstances(new IndexController());
        config.addFilterInstances((httpRequest, httpResponse, filterChain) -> {
            requestCount.incrementAndGet();
            if (httpRequest.headers().contains("Close-By-Filter")) {
                httpResponse.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
                httpResponse.setStatus(HttpResponseStatus.OK);
                return;
            }
            filterChain.next(httpRequest);
        });
        channel = new EmbeddedChannel(new RestfulServiceChannelInitializer(config));
    }
    
    @AfterEach
    void tearDown() {
        channel.finishAndReleaseAll();
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"/", "/not/found"})
    void assertCloseAfterConnectionCloseRequest(final String path) {
        String actual = request("GET " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");
        assertThat(actual, startsWith("http/1.1 "));
        assertThat(actual, containsString("connection: close"));
        assertFalse(channel.isOpen());
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"/", "/not/found"})
    void assertCloseAfterHttp10Request(final String path) {
        String actual = request("GET " + path + " HTTP/1.0\r\n\r\n");
        assertThat(actual, startsWith("http/1."));
        assertThat(actual, not(containsString("keep-alive")));
        assertFalse(channel.isOpen());
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"HTTP/1.1\r\nHost: localhost", "HTTP/1.0\r\nConnection: keep-alive"})
    void assertServeNextRequestOnPersistentConnection(final String versionAndHeader) {
        for (int i = 0; i < 2; i++) {
            String actual = request("GET / " + versionAndHeader + "\r\n\r\n");
            assertThat(actual, containsString(" 200 "));
            assertThat(actual, not(containsString("connection: close")));
            assertTrue(channel.isOpen());
        }
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"HTTP/1.1\r\nHost: localhost\r\nConnection: close", "HTTP/1.0"})
    void assertDiscardRequestAfterLastRequest(final String versionAndHeader) {
        String actual = request("GET / " + versionAndHeader + "\r\nContent-Length: 2\r\n\r\nab" + "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assertThat(actual, containsString(" 200 "));
        assertThat(requestCount.get(), is(1));
        assertFalse(channel.isOpen());
    }
    
    @Test
    void assertDiscardRequestAfterFilterRespondsWithConnectionClose() {
        String actual = request("GET / HTTP/1.1\r\nHost: localhost\r\nClose-By-Filter: true\r\n\r\nGET / HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assertThat(actual, containsString(" 200 "));
        assertThat(actual, containsString("connection: close"));
        assertThat(requestCount.get(), is(1));
        assertFalse(channel.isOpen());
    }
    
    @Test
    void assertServePipelinedRequestsOnPersistentConnection() {
        request("GET / HTTP/1.1\r\nHost: localhost\r\n\r\nGET / HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assertThat(requestCount.get(), is(2));
        assertTrue(channel.isOpen());
    }
    
    @Test
    void assertIdleCheckInterval() {
        assertThat(channel.pipeline().get(IdleConnectionCloser.class).getAllIdleTimeInMillis(), is(30000L));
    }
    
    @Test
    void assertCloseConnectionAfterSecondIdleEventInARow() throws InterruptedException {
        EmbeddedChannel idleChannel = createIdleChannel();
        waitForIdleEvent(idleChannel);
        assertTrue(idleChannel.isOpen());
        idleChannel.writeInbound("request");
        waitForIdleEvent(idleChannel);
        waitForIdleEvent(idleChannel);
        assertTrue(idleChannel.isOpen());
        assertClosedSoon(idleChannel);
    }
    
    @Test
    void assertKeepConnectionWithRequestReadAfterSecondIdleEvent() throws InterruptedException {
        EmbeddedChannel idleChannel = createIdleChannel();
        waitForIdleEvent(idleChannel);
        waitForIdleEvent(idleChannel);
        // The request was waiting for the event loop when the second idle event came.
        idleChannel.writeInbound("request");
        waitForIdleEvent(idleChannel);
        waitForIdleEvent(idleChannel);
        assertTrue(idleChannel.isOpen());
        assertClosedSoon(idleChannel);
    }
    
    @Test
    void assertKeepConnectionWhenEventLoopIsBlockedDuringCloseDelay() throws InterruptedException {
        EmbeddedChannel idleChannel = createIdleChannel();
        waitForIdleEvent(idleChannel);
        waitForIdleEvent(idleChannel);
        // The task which closes the connection runs too late, so a request may be waiting which was sent in the meantime.
        TimeUnit.MILLISECONDS.sleep(300L);
        idleChannel.runScheduledPendingTasks();
        assertTrue(idleChannel.isOpen());
        idleChannel.writeInbound("request");
        waitForIdleEvent(idleChannel);
        assertTrue(idleChannel.isOpen());
        assertClosedSoon(idleChannel);
    }
    
    @Test
    void assertKeepIdleConnectionWithPendingResponse() throws InterruptedException {
        EmbeddedChannel idleChannel = createIdleChannel();
        idleChannel.write(Unpooled.copiedBuffer("response", StandardCharsets.US_ASCII));
        for (int i = 0; i < 4; i++) {
            waitForIdleEvent(idleChannel);
            assertTrue(idleChannel.isOpen());
        }
        idleChannel.flush();
        assertClosedSoon(idleChannel);
        idleChannel.finishAndReleaseAll();
    }
    
    private EmbeddedChannel createIdleChannel() {
        return new EmbeddedChannel(new IdleConnectionCloser(100L, 50L));
    }
    
    private void waitForIdleEvent(final EmbeddedChannel idleChannel) throws InterruptedException {
        TimeUnit.MILLISECONDS.sleep(150L);
        idleChannel.runScheduledPendingTasks();
    }
    
    private void assertClosedSoon(final EmbeddedChannel idleChannel) throws InterruptedException {
        for (int i = 0; i < 500 && idleChannel.isOpen(); i++) {
            TimeUnit.MILLISECONDS.sleep(10L);
            idleChannel.runScheduledPendingTasks();
        }
        assertFalse(idleChannel.isOpen());
    }
    
    private String request(final String request) {
        channel.writeInbound(Unpooled.copiedBuffer(request, StandardCharsets.US_ASCII));
        StringBuilder result = new StringBuilder();
        ByteBuf buffer;
        while (null != (buffer = channel.readOutbound())) {
            result.append(buffer.toString(StandardCharsets.UTF_8));
            buffer.release();
        }
        return result.toString().toLowerCase(Locale.ROOT);
    }
}
