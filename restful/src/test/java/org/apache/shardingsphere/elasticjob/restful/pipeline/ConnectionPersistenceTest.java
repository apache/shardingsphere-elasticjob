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

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;

class ConnectionPersistenceTest {
    
    private EmbeddedChannel channel;
    
    @BeforeEach
    void setUp() {
        NettyRestfulServiceConfiguration config = new NettyRestfulServiceConfiguration(0);
        config.addControllerInstances(new IndexController());
        channel = new EmbeddedChannel(new RestfulServiceChannelInitializer(config));
    }
    
    @AfterEach
    void tearDown() {
        channel.finishAndReleaseAll();
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"/", "/not/found"})
    void assertCloseAfterConnectionCloseRequest(final String path) {
        String response = request("GET " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");
        assertThat(response, startsWith("http/1.1 "));
        assertThat(response, containsString("connection: close"));
        assertThat(channel.isOpen(), is(false));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"/", "/not/found"})
    void assertCloseAfterHttp10Request(final String path) {
        String response = request("GET " + path + " HTTP/1.0\r\n\r\n");
        assertThat(response, startsWith("http/1."));
        assertThat(response, not(containsString("keep-alive")));
        assertThat(channel.isOpen(), is(false));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"HTTP/1.1\r\nHost: localhost", "HTTP/1.0\r\nConnection: keep-alive"})
    void assertServeNextRequestOnPersistentConnection(final String versionAndHeader) {
        for (int i = 0; i < 2; i++) {
            String response = request("GET / " + versionAndHeader + "\r\n\r\n");
            assertThat(response, containsString(" 200 "));
            assertThat(response, not(containsString("connection: close")));
            assertThat(channel.isOpen(), is(true));
        }
    }
    
    @Test
    void assertIdleTimeout() {
        assertThat(channel.pipeline().get(IdleConnectionCloser.class).getAllIdleTimeInMillis(), is(60000L));
    }
    
    @Test
    void assertCloseIdleConnection() throws InterruptedException {
        EmbeddedChannel idleChannel = new EmbeddedChannel(new IdleConnectionCloser(100L));
        assertThat(idleChannel.isOpen(), is(true));
        TimeUnit.MILLISECONDS.sleep(200L);
        idleChannel.runScheduledPendingTasks();
        assertThat(idleChannel.isOpen(), is(false));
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
