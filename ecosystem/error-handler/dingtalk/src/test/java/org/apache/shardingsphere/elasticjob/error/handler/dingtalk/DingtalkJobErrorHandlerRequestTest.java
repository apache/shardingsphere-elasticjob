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

package org.apache.shardingsphere.elasticjob.error.handler.dingtalk;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;
import org.apache.http.HttpVersion;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.message.BasicStatusLine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class DingtalkJobErrorHandlerRequestTest {
    
    private ListAppender<ILoggingEvent> appender;
    
    @BeforeEach
    void setUp() {
        Logger logger = (Logger) LoggerFactory.getLogger(DingtalkJobErrorHandler.class);
        appender = (ListAppender<ILoggingEvent>) logger.getAppender("DingtalkJobErrorHandlerTestAppender");
        appender.list.clear();
    }
    
    @Test
    void assertRequestDeclaresCharsetInContentType() throws IOException {
        Headers actual = sendNotification("{\"errcode\":0,\"errmsg\":\"ok\"}");
        assertThat(actual.getFirst("Content-Type"), is("application/json; charset=UTF-8"));
        assertThat(actual.getFirst("Content-Encoding"), nullValue());
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"", "<html>login required</html>", "{", "null", "{}", "{\"errcode\":null}", "{\"errcode\":[]}", "{\"errcode\":1}", "{\"errcode\":1,\"errmsg\":{}}"})
    void assertInvalidResponseLogsNotificationFailure(final String responseBody) throws IOException {
        assertThat(sendNotification(responseBody), notNullValue());
        assertThat(appender.list.size(), is(1));
        assertThat(appender.list.get(0).getLevel(), is(Level.ERROR));
        assertThat(appender.list.get(0).getFormattedMessage(), containsString("failed to send dingtalk"));
    }
    
    @Test
    void assertResponseWithoutEntityLogsNotificationFailure() throws IOException {
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        CloseableHttpResponse response = mock(CloseableHttpResponse.class);
        when(response.getStatusLine()).thenReturn(new BasicStatusLine(HttpVersion.HTTP_1_1, 200, "OK"));
        when(client.execute(any(HttpPost.class))).thenReturn(response);
        Properties props = new Properties();
        props.setProperty(DingtalkPropertiesConstants.WEBHOOK, "http://localhost/send");
        try (MockedStatic<HttpClients> clients = mockStatic(HttpClients.class)) {
            clients.when(HttpClients::createDefault).thenReturn(client);
            try (DingtalkJobErrorHandler handler = new DingtalkJobErrorHandler()) {
                handler.init(props);
                handler.handleException("test_job", new RuntimeException("test"));
            }
        }
        assertThat(appender.list.size(), is(1));
        assertThat(appender.list.get(0).getLevel(), is(Level.ERROR));
        assertThat(appender.list.get(0).getFormattedMessage(), containsString("failed to send dingtalk because of: invalid response"));
    }
    
    private Headers sendNotification(final String responseBody) throws IOException {
        AtomicReference<Headers> result = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            result.set(exchange.getRequestHeaders());
            byte[] response = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream outputStream = exchange.getResponseBody()) {
                outputStream.write(response);
            }
        });
        Properties props = new Properties();
        props.setProperty(DingtalkPropertiesConstants.WEBHOOK, String.format("http://%s:%d/send?access_token=mocked_token", server.getAddress().getHostString(), server.getAddress().getPort()));
        server.start();
        try (JobErrorHandler handler = TypedSPILoader.getService(JobErrorHandler.class, "DINGTALK", props)) {
            handler.handleException("test_job", new RuntimeException("test"));
        } finally {
            server.stop(0);
        }
        return result.get();
    }
}
