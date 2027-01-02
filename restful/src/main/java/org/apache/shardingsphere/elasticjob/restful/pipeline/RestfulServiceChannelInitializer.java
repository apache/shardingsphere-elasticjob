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

import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpServerKeepAliveHandler;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.ReferenceCountUtil;
import org.apache.shardingsphere.elasticjob.restful.NettyRestfulServiceConfiguration;

import java.util.concurrent.TimeUnit;

/**
 * Initialize channel pipeline.
 */
public final class RestfulServiceChannelInitializer extends ChannelInitializer<Channel> {
    
    private static final long IDLE_CHECK_SECONDS = 30L;
    
    private static final long CLOSE_DELAY_SECONDS = 1L;
    
    private final ContextInitializationInboundHandler contextInitializationInboundHandler;
    
    private final FilterChainInboundHandler filterChainInboundHandler;
    
    private final HttpRequestDispatcher httpRequestDispatcher;
    
    private final HandlerParameterDecoder handlerParameterDecoder;
    
    private final HandleMethodExecutor handleMethodExecutor;
    
    private final ExceptionHandling exceptionHandling;
    
    public RestfulServiceChannelInitializer(final NettyRestfulServiceConfiguration config) {
        contextInitializationInboundHandler = new ContextInitializationInboundHandler();
        filterChainInboundHandler = new FilterChainInboundHandler(config.getFilterInstances());
        httpRequestDispatcher = new HttpRequestDispatcher(config.getControllerInstances(), config.isTrailingSlashSensitive());
        handlerParameterDecoder = new HandlerParameterDecoder();
        handleMethodExecutor = new HandleMethodExecutor();
        exceptionHandling = new ExceptionHandling(config.getExceptionHandlers());
    }
    
    @Override
    protected void initChannel(final Channel channel) {
        ChannelPipeline pipeline = channel.pipeline();
        pipeline.addLast("idleConnectionCloser", new IdleConnectionCloser(TimeUnit.SECONDS.toMillis(IDLE_CHECK_SECONDS), TimeUnit.SECONDS.toMillis(CLOSE_DELAY_SECONDS)));
        pipeline.addLast("codec", new HttpServerCodec());
        pipeline.addLast("requestAfterCloseDiscarder", new RequestAfterCloseDiscarder());
        pipeline.addLast("keepAlive", new HttpServerKeepAliveHandler());
        pipeline.addLast("aggregator", new HttpObjectAggregator(1024 * 1024));
        pipeline.addLast("contextInitialization", contextInitializationInboundHandler);
        pipeline.addLast("filterChain", filterChainInboundHandler);
        pipeline.addLast("dispatcher", httpRequestDispatcher);
        pipeline.addLast("handlerParameterDecoder", handlerParameterDecoder);
        pipeline.addLast("handleMethodExecutor", handleMethodExecutor);
        pipeline.addLast("exceptionHandling", exceptionHandling);
    }
    
    /**
     * Close a connection shortly after the second idle event in a row, so after twice the given time plus the delay.
     *
     * <p>An idle event can come before a request is read which has been waiting for a busy event loop.
     * The delay lets the event loop read such a request first, and the connection is kept if anything has been read in the meantime.
     * If the event loop is blocked during the delay, a request may still be waiting when the delay is over, so the connection is kept until the delay after a later idle event ends in time.</p>
     *
     * <p>A connection with a response which has not been sent completely is kept, as a slow client may not take any of it between two idle events.</p>
     */
    static final class IdleConnectionCloser extends IdleStateHandler {
        
        private static final long MAX_CLOSE_LATENESS_MILLIS = 100L;
        
        private final long closeDelayMillis;
        
        private long readCount;
        
        IdleConnectionCloser(final long idleCheckMillis, final long closeDelayMillis) {
            super(true, 0L, 0L, idleCheckMillis, TimeUnit.MILLISECONDS);
            this.closeDelayMillis = closeDelayMillis;
        }
        
        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object msg) throws Exception {
            readCount++;
            super.channelRead(ctx, msg);
        }
        
        @Override
        protected void channelIdle(final ChannelHandlerContext ctx, final IdleStateEvent evt) {
            if (!evt.isFirst() && !hasPendingResponse(ctx.channel())) {
                long readCountWhenIdle = readCount;
                long scheduledNanos = System.nanoTime();
                ctx.executor().schedule(() -> closeIfStillIdle(ctx, readCountWhenIdle, scheduledNanos), closeDelayMillis, TimeUnit.MILLISECONDS);
            }
        }
        
        private void closeIfStillIdle(final ChannelHandlerContext ctx, final long readCountWhenIdle, final long scheduledNanos) {
            boolean isInTime = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - scheduledNanos) <= closeDelayMillis + MAX_CLOSE_LATENESS_MILLIS;
            if (isInTime && readCount == readCountWhenIdle && !hasPendingResponse(ctx.channel())) {
                ctx.close();
            }
        }
        
        private boolean hasPendingResponse(final Channel channel) {
            ChannelOutboundBuffer outboundBuffer = channel.unsafe().outboundBuffer();
            return null != outboundBuffer && outboundBuffer.totalPendingWriteBytes() > 0L;
        }
    }
    
    /**
     * Discard everything which is received after the last request of a connection, which the request or its response asks to close.
     */
    private static final class RequestAfterCloseDiscarder extends ChannelDuplexHandler {
        
        private boolean closeRequested;
        
        private boolean lastRequestReceived;
        
        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object msg) {
            if (lastRequestReceived) {
                ReferenceCountUtil.release(msg);
                return;
            }
            if (msg instanceof HttpRequest) {
                closeRequested = !HttpUtil.isKeepAlive((HttpRequest) msg);
            }
            if (closeRequested && msg instanceof LastHttpContent) {
                lastRequestReceived = true;
            }
            ctx.fireChannelRead(msg);
        }
        
        @Override
        public void write(final ChannelHandlerContext ctx, final Object msg, final ChannelPromise promise) {
            if (msg instanceof HttpResponse && !HttpUtil.isKeepAlive((HttpResponse) msg)) {
                lastRequestReceived = true;
            }
            ctx.write(msg, promise);
        }
    }
}
