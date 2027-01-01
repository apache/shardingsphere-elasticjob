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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.sun.net.httpserver.HttpServer;
import lombok.SneakyThrows;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.http.props.HttpJobProperties;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionException;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HttpJobExecutorResponseBodyTest {
    
    private HttpServer server;
    
    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.start();
    }
    
    @AfterEach
    void tearDown() {
        server.stop(0);
    }
    
    @Test
    void assertProcessWithFailedResponseCodeAndLargeResponseBody() {
        server.createContext("/large", exchange -> {
            exchange.sendResponseHeaders(500, 0);
            try (OutputStream outputStream = exchange.getResponseBody()) {
                outputStream.write(createResponseBody(8192).getBytes(StandardCharsets.UTF_8));
            }
        });
        JobExecutionException actual = assertThrows(JobExecutionException.class, () -> process("GET", "/large"));
        assertThat(actual.getMessage(), is("HTTP job httpJob executed with response code 500 and response body " + createResponseBody(4096)));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"DEBUG", "INFO"})
    void assertProcessWithEndlessResponseBody(final String logLevel) {
        CountDownLatch latch = new CountDownLatch(1);
        server.createContext("/endless", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream outputStream = exchange.getResponseBody()) {
                outputStream.write(createResponseBody(8192).getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
                awaitQuietly(latch);
            }
        });
        Logger logger = (Logger) LoggerFactory.getLogger(HttpJobExecutor.class);
        Level originalLevel = logger.getLevel();
        logger.setLevel(Level.toLevel(logLevel));
        try {
            assertDoesNotThrow(() -> process("GET", "/endless"));
        } finally {
            logger.setLevel(originalLevel);
            latch.countDown();
        }
    }
    
    private String createResponseBody(final int length) {
        StringBuilder result = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            result.append(63 == i % 64 ? '\n' : 'a');
        }
        return result.toString();
    }
    
    @SneakyThrows(InterruptedException.class)
    private void awaitQuietly(final CountDownLatch latch) {
        latch.await(30L, TimeUnit.SECONDS);
    }
    
    private void process(final String method, final String path) {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("httpJob", 1)
                .setProperty(HttpJobProperties.URI_KEY, String.format("http://%s:%d%s", server.getAddress().getHostString(), server.getAddress().getPort(), path))
                .setProperty(HttpJobProperties.METHOD_KEY, method)
                .build();
        new HttpJobExecutor().process(null, jobConfig, null, new ShardingContext("httpJob", "task", 1, "", 0, "", 1L));
    }
}
