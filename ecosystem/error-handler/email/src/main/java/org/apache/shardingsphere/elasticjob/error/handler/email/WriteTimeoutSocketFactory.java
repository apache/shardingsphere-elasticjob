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

import javax.net.SocketFactory;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Factory of the SMTP sockets, which closes a socket if a write to it does not complete in time.
 *
 * <p>JavaMail creates the socket on the thread which sends the message, and layers SSL over it if SSL is enabled.</p>
 */
final class WriteTimeoutSocketFactory extends SocketFactory {
    
    private static final ScheduledThreadPoolExecutor WATCHDOG = createWatchdog();
    
    private final int writeTimeoutMilliseconds;
    
    private final ThreadLocal<Socket> currentSocket = new ThreadLocal<>();
    
    WriteTimeoutSocketFactory(final int writeTimeoutMilliseconds) {
        this.writeTimeoutMilliseconds = writeTimeoutMilliseconds;
    }
    
    private static ScheduledThreadPoolExecutor createWatchdog() {
        ScheduledThreadPoolExecutor result = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "elasticjob-email-write-timeout");
            thread.setDaemon(true);
            return thread;
        });
        result.setRemoveOnCancelPolicy(true);
        result.setKeepAliveTime(1L, TimeUnit.MINUTES);
        result.allowCoreThreadTimeOut(true);
        return result;
    }
    
    @Override
    public Socket createSocket() {
        Socket result = new Socket() {
            
            @Override
            public OutputStream getOutputStream() throws IOException {
                return new WriteTimeoutOutputStream(super.getOutputStream(), this);
            }
        };
        currentSocket.set(result);
        return result;
    }
    
    @Override
    public Socket createSocket(final String host, final int port) {
        throw new UnsupportedOperationException();
    }
    
    @Override
    public Socket createSocket(final String host, final int port, final InetAddress localHost, final int localPort) {
        throw new UnsupportedOperationException();
    }
    
    @Override
    public Socket createSocket(final InetAddress host, final int port) {
        throw new UnsupportedOperationException();
    }
    
    @Override
    public Socket createSocket(final InetAddress address, final int port, final InetAddress localAddress, final int localPort) {
        throw new UnsupportedOperationException();
    }
    
    /**
     * Close the socket created last by the current thread. JavaMail leaves it open if the TLS handshake fails.
     */
    void closeSocket() {
        Socket socket = currentSocket.get();
        currentSocket.remove();
        if (null != socket) {
            close(socket);
        }
    }
    
    private static void close(final Socket socket) {
        try {
            socket.close();
        } catch (final IOException ignored) {
        }
    }
    
    private final class WriteTimeoutOutputStream extends FilterOutputStream {
        
        private final Socket socket;
        
        private WriteTimeoutOutputStream(final OutputStream outputStream, final Socket socket) {
            super(outputStream);
            this.socket = socket;
        }
        
        @Override
        public void write(final int data) throws IOException {
            write(new byte[]{(byte) data}, 0, 1);
        }
        
        @Override
        public void write(final byte[] data, final int offset, final int length) throws IOException {
            ScheduledFuture<?> timeout = WATCHDOG.schedule(() -> WriteTimeoutSocketFactory.close(socket), writeTimeoutMilliseconds, TimeUnit.MILLISECONDS);
            try {
                out.write(data, offset, length);
            } finally {
                timeout.cancel(false);
            }
        }
    }
}
