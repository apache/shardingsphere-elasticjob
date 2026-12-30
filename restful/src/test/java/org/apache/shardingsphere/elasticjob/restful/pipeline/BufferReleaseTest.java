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

import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import org.apache.shardingsphere.elasticjob.restful.Filter;
import org.apache.shardingsphere.elasticjob.restful.Http;
import org.apache.shardingsphere.elasticjob.restful.RestfulController;
import org.apache.shardingsphere.elasticjob.restful.annotation.Mapping;
import org.apache.shardingsphere.elasticjob.restful.annotation.RequestBody;
import org.apache.shardingsphere.elasticjob.restful.filter.FilterChain;
import org.apache.shardingsphere.elasticjob.restful.pojo.JobPojo;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

class BufferReleaseTest {
    
    @ParameterizedTest
    @CsvSource({
            "/echo, '{\"name\":\"foo\"}', 200",
            "/not/found, '{}', 404",
            "/echo, '{bad', 500",
            "/filter/reply, '{}', 200",
            "/filter/throw, '{}', 500",
            "/filter/throw/after/next, '{\"name\":\"foo\"}', 200"
    })
    void assertNoBufferLeft(final String uri, final String body, final int expectedStatusCode) {
        AtomicReference<FullHttpResponse> preparedResponse = new AtomicReference<>();
        EmbeddedChannel channel = new EmbeddedChannel(new ContextInitializationInboundHandler(),
                new FilterChainInboundHandler(Collections.singletonList(new TestFilter(preparedResponse))),
                new HttpRequestDispatcher(Collections.singletonList(new EchoController()), false),
                new HandlerParameterDecoder(), new HandleMethodExecutor(), new ExceptionHandling(Collections.emptyMap()));
        FullHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, uri, Unpooled.copiedBuffer(body, StandardCharsets.UTF_8));
        request.headers().set(HttpHeaderNames.CONTENT_TYPE, Http.DEFAULT_CONTENT_TYPE);
        channel.writeInbound(request);
        FullHttpResponse actual = channel.readOutbound();
        assertThat(actual.status().code(), is(expectedStatusCode));
        actual.release();
        assertThat(request.refCnt(), is(0));
        // The prepared response is dropped when the request fails, so it must not take memory from a pool
        assertThat(preparedResponse.get().content().alloc(), is(UnpooledByteBufAllocator.DEFAULT));
    }
    
    public static final class EchoController implements RestfulController {
        
        /**
         * Echo the name of the job.
         *
         * @param job job
         * @return name of the job
         */
        @Mapping(method = Http.POST, path = "/echo")
        public String echo(@RequestBody final JobPojo job) {
            return job.getName();
        }
        
        /**
         * A handle method behind a filter which fails after passing the request.
         *
         * @param job job
         * @return name of the job
         */
        @Mapping(method = Http.POST, path = "/filter/throw/after/next")
        public String passed(@RequestBody final JobPojo job) {
            return job.getName();
        }
    }
    
    private static final class TestFilter implements Filter {
        
        private final AtomicReference<FullHttpResponse> preparedResponse;
        
        private TestFilter(final AtomicReference<FullHttpResponse> preparedResponse) {
            this.preparedResponse = preparedResponse;
        }
        
        @Override
        public void doFilter(final FullHttpRequest httpRequest, final FullHttpResponse httpResponse, final FilterChain filterChain) {
            preparedResponse.set(httpResponse);
            if (httpRequest.uri().startsWith("/filter/reply")) {
                httpResponse.setStatus(HttpResponseStatus.OK);
                return;
            }
            if ("/filter/throw".equals(httpRequest.uri())) {
                throw new IllegalStateException("denied");
            }
            filterChain.next(httpRequest);
            if (httpRequest.uri().startsWith("/filter/throw")) {
                throw new IllegalStateException("failed after passing");
            }
        }
    }
}
