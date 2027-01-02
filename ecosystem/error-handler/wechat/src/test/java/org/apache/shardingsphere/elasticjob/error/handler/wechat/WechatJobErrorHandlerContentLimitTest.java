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

package org.apache.shardingsphere.elasticjob.error.handler.wechat;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import org.apache.shardingsphere.elasticjob.kernel.infra.json.GsonFactory;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WechatJobErrorHandlerContentLimitTest {
    
    @ParameterizedTest
    @ValueSource(strings = {"a", "é", "中", "😀"})
    void assertContentIsCutToLimit(final String character) throws IOException {
        String message = String.join("", Collections.nCopies(3000, character));
        String actual = sendAndGetContent(new RuntimeException(message));
        int actualLength = actual.getBytes(StandardCharsets.UTF_8).length;
        assertTrue(actualLength <= 2048);
        assertTrue(actualLength > 2048 - character.getBytes(StandardCharsets.UTF_8).length);
        String expectedPrefix = "Job 'test_job' exception occur in job processing, caused by java.lang.RuntimeException: ";
        assertTrue(actual.startsWith(expectedPrefix));
        assertTrue((expectedPrefix + message).startsWith(actual));
        assertFalse(Character.isHighSurrogate(actual.charAt(actual.length() - 1)));
    }
    
    @Test
    void assertContentWithinLimitIsNotCut() throws IOException {
        RuntimeException cause = new RuntimeException("test");
        cause.setStackTrace(new StackTraceElement[0]);
        assertThat(sendAndGetContent(cause), is("Job 'test_job' exception occur in job processing, caused by java.lang.RuntimeException: test" + System.lineSeparator()));
    }
    
    private String sendAndGetContent(final Throwable cause) throws IOException {
        AtomicReference<String> result = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            JsonObject request = GsonFactory.getGson().fromJson(new InputStreamReader(exchange.getRequestBody(), StandardCharsets.UTF_8), JsonObject.class);
            result.set(request.getAsJsonObject("text").get("content").getAsString());
            byte[] response = "{\"errcode\":0,\"errmsg\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream outputStream = exchange.getResponseBody()) {
                outputStream.write(response);
            }
        });
        server.start();
        try {
            Properties props = new Properties();
            props.setProperty(WechatPropertiesConstants.WEBHOOK, String.format("http://%s:%d/send?key=mocked_key", server.getAddress().getHostString(), server.getAddress().getPort()));
            TypedSPILoader.getService(JobErrorHandler.class, "WECHAT", props).handleException("test_job", cause);
        } finally {
            server.stop(0);
        }
        return result.get();
    }
}
