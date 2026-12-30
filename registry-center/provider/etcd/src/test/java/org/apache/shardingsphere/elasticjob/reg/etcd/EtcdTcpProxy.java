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

package org.apache.shardingsphere.elasticjob.reg.etcd;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * TCP proxy in front of etcd, which drops or stalls the client connections on demand, so that one registry center cannot reach etcd while others still can.
 */
final class EtcdTcpProxy implements Closeable {
    
    private static final String HOST = "127.0.0.1";
    
    private final ServerSocket serverSocket;
    
    private final int targetPort;
    
    private final Collection<Socket> sockets = ConcurrentHashMap.newKeySet();
    
    private final ExecutorService pipes = Executors.newCachedThreadPool();
    
    private volatile boolean accepting = true;
    
    private volatile boolean stalled;
    
    EtcdTcpProxy(final int targetPort) throws IOException {
        this.targetPort = targetPort;
        serverSocket = new ServerSocket(0, 50, InetAddress.getByName(HOST));
        Thread acceptor = new Thread(this::acceptConnections, "etcd-tcp-proxy-acceptor");
        acceptor.setDaemon(true);
        acceptor.start();
    }
    
    String getServerLists() {
        return "http://" + HOST + ":" + serverSocket.getLocalPort();
    }
    
    /**
     * Drop every client connection through the proxy, and refuse new ones until {@link #allowConnections()} is called.
     */
    void dropConnections() {
        accepting = false;
        for (Socket each : sockets) {
            closeQuietly(each);
        }
        sockets.clear();
    }
    
    void allowConnections() {
        accepting = true;
    }
    
    /**
     * Keep the connections open but forward nothing any more, so that the requests through the proxy stay unanswered.
     */
    void stallConnections() {
        stalled = true;
    }
    
    private void acceptConnections() {
        while (!serverSocket.isClosed()) {
            Socket client;
            try {
                client = serverSocket.accept();
            } catch (final IOException ignored) {
                return;
            }
            if (!accepting) {
                closeQuietly(client);
                continue;
            }
            try {
                Socket server = new Socket(HOST, targetPort);
                sockets.add(client);
                sockets.add(server);
                pipes.execute(() -> copy(client, server));
                pipes.execute(() -> copy(server, client));
            } catch (final IOException ignored) {
                closeQuietly(client);
            }
        }
    }
    
    private void copy(final Socket from, final Socket to) {
        try (InputStream input = from.getInputStream(); OutputStream output = to.getOutputStream()) {
            byte[] buffer = new byte[8192];
            int length = input.read(buffer);
            while (-1 != length) {
                if (!stalled) {
                    output.write(buffer, 0, length);
                    output.flush();
                }
                length = input.read(buffer);
            }
        } catch (final IOException ignored) {
            // The connection is dropped on purpose by the test, which ends the copy.
        } finally {
            closeQuietly(from);
            closeQuietly(to);
        }
    }
    
    private static void closeQuietly(final Socket socket) {
        try {
            socket.close();
        } catch (final IOException ignored) {
            // The socket is closed already.
        }
    }
    
    @Override
    public void close() throws IOException {
        accepting = false;
        serverSocket.close();
        dropConnections();
        pipes.shutdownNow();
    }
}
