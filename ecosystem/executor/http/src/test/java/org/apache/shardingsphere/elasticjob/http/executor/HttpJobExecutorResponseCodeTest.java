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

package org.apache.shardingsphere.elasticjob.http.executor;

import com.google.common.io.ByteStreams;
import com.sun.net.httpserver.HttpServer;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.http.props.HttpJobProperties;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionException;
import org.apache.shardingsphere.elasticjob.kernel.infra.json.GsonFactory;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpJobExecutorResponseCodeTest {
    
    private final List<String> requests = new CopyOnWriteArrayList<>();
    
    private HttpServer server;
    
    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.add(exchange.getRequestMethod() + " " + path);
            String[] segments = path.split("/");
            int statusCode = Integer.parseInt(segments[1]);
            byte[] body = segments.length > 2 && !path.endsWith("/https") ? segments[2].getBytes(StandardCharsets.UTF_8) : new byte[0];
            // "/301/https" redirects to another protocol, which is never followed.
            exchange.getResponseHeaders().add("Location", path.endsWith("/https") ? "https://127.0.0.1:1/200" : "/200");
            exchange.sendResponseHeaders(statusCode, 0 == body.length ? -1 : body.length);
            try (OutputStream outputStream = exchange.getResponseBody()) {
                outputStream.write(body);
            }
        });
        server.start();
    }
    
    @AfterEach
    void tearDown() {
        server.stop(0);
    }
    
    @ParameterizedTest
    @CsvSource({"get, GET", "post, POST", "Post, POST", "pUt, PUT", "DELETE, DELETE"})
    void assertProcessWithNormalizedMethod(final String method, final String expectedMethod) {
        process(method, "/200");
        assertThat(requests, is(Collections.singletonList(expectedMethod + " /200")));
    }
    
    @ParameterizedTest
    @ValueSource(ints = {200, 201, 204, 299})
    void assertProcessWithSuccessfulResponseCode(final int statusCode) {
        assertDoesNotThrow(() -> process("POST", "/" + statusCode));
    }
    
    @ParameterizedTest
    @CsvSource({"301, ''", "302, ''", "307, moved", "404, ''", "500, broken", "503, unavailable"})
    void assertProcessWithFailedResponseCode(final int statusCode, final String body) {
        JobExecutionException actual = assertThrows(JobExecutionException.class, () -> process("POST", "/" + statusCode + "/" + body));
        assertThat(actual.getMessage(), is(String.format("HTTP job httpJob executed with response code %d and response body %s", statusCode, body)));
    }
    
    @ParameterizedTest
    @CsvSource({"GET, 301", "GET, 302", "GET, 303", "GET, 307", "HEAD, 302"})
    void assertProcessWithFollowedRedirect(final String method, final int statusCode) {
        assertDoesNotThrow(() -> process(method, "/" + statusCode));
        assertThat(requests, is(Arrays.asList(method + " /" + statusCode, method + " /200")));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "DELETE"})
    void assertProcessWithoutFollowingRedirect(final String method) {
        assertThrows(JobExecutionException.class, () -> process(method, "/302"));
        assertThat(requests, is(Collections.singletonList(method + " /302")));
    }
    
    @Test
    void assertProcessWithRedirectToAnotherProtocol() {
        JobExecutionException actual = assertThrows(JobExecutionException.class, () -> process("GET", "/301/https"));
        assertThat(actual.getMessage(), is("HTTP job httpJob executed with response code 301 and response body "));
        assertThat(requests, is(Collections.singletonList("GET /301/https")));
    }
    
    @ParameterizedTest
    @CsvSource({"POST,, 0", "POST, '', 0", "PUT,, 0", "PUT, '', 0", "POST, abc, 3", "PUT, abc, 3", "DELETE,,", "DELETE, abc, 3"})
    void assertRequestContentLength(final String method, final String data, final String expectedLength) {
        AtomicReference<String> contentLength = new AtomicReference<>();
        AtomicReference<byte[]> body = new AtomicReference<>();
        server.createContext("/body", exchange -> {
            contentLength.set(exchange.getRequestHeaders().getFirst("Content-Length"));
            body.set(ByteStreams.toByteArray(exchange.getRequestBody()));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        process(method, "/body", data);
        byte[] expected = null == data ? new byte[0] : data.getBytes(StandardCharsets.UTF_8);
        assertThat(contentLength.get(), is(expectedLength));
        assertThat(body.get(), is(expected));
    }
    
    @Test
    void assertShardingContextHeaderPreservesUnicode() {
        AtomicReference<String> header = new AtomicReference<>();
        server.createContext("/context", exchange -> {
            header.set(exchange.getRequestHeaders().getFirst(HttpJobProperties.SHARDING_CONTEXT_KEY));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        ShardingContext context = new ShardingContext("café", "task", 1, "🚀", 0, "北京", 1L);
        process("GET", "/context", null, context);
        assertTrue(StandardCharsets.US_ASCII.newEncoder().canEncode(header.get()));
        ShardingContext actual = GsonFactory.getGson().fromJson(header.get(), ShardingContext.class);
        assertThat(actual.getJobName(), is(context.getJobName()));
        assertThat(actual.getJobParameter(), is(context.getJobParameter()));
        assertThat(actual.getShardingParameter(), is(context.getShardingParameter()));
    }
    
    private void process(final String method, final String path) {
        process(method, path, "name=elasticjob");
    }
    
    private void process(final String method, final String path, final String data) {
        process(method, path, data, new ShardingContext("httpJob", "task", 1, "", 0, "", 1L));
    }
    
    private void process(final String method, final String path, final String data, final ShardingContext context) {
        JobConfiguration.Builder builder = JobConfiguration.newBuilder("httpJob", 1)
                .setProperty(HttpJobProperties.URI_KEY, String.format("http://%s:%d%s", server.getAddress().getHostString(), server.getAddress().getPort(), path))
                .setProperty(HttpJobProperties.METHOD_KEY, method);
        if (null != data) {
            builder.setProperty(HttpJobProperties.DATA_KEY, data);
        }
        new HttpJobExecutor().process(null, builder.build(), null, context);
    }
}
