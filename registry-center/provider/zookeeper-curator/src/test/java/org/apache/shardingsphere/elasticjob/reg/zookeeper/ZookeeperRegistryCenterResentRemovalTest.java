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

package org.apache.shardingsphere.elasticjob.reg.zookeeper;

import org.apache.curator.test.TestingServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;

class ZookeeperRegistryCenterResentRemovalTest {
    
    // The server applies the removal, the connection is lost before the response arrives, and the node is created again before the client has reconnected.
    @Test
    @Timeout(60)
    void assertRemovalWhoseResponseIsLostDoesNotRemoveNodeCreatedSince() throws Exception {
        try (
                TestingServer server = new TestingServer();
                LosingProxy proxy = new LosingProxy(server.getPort())) {
            ZookeeperRegistryCenter removing = createRegistryCenter("127.0.0.1:" + proxy.getPort());
            ZookeeperRegistryCenter other = createRegistryCenter(server.getConnectString());
            try {
                removing.persistEphemeral("/node", "old");
                proxy.loseResponseOfNextDelete(() -> other.persistEphemeral("/node", "new"));
                removing.removeIfEquals("/node", "old");
                assertNull(proxy.beforeReconnection.get());
                assertThat(other.getDirectly("/node"), is("new"));
            } finally {
                removing.close();
                other.close();
            }
        }
    }
    
    private ZookeeperRegistryCenter createRegistryCenter(final String serverLists) {
        ZookeeperRegistryCenter result = new ZookeeperRegistryCenter(new ZookeeperConfiguration(serverLists, "resent"));
        result.init();
        return result;
    }
    
    // Forwards the connections to the server, and can drop one right after it has forwarded a delete request.
    private static final class LosingProxy implements AutoCloseable {
        
        private static final int DELETE_OPERATION = 2;
        
        private final ServerSocket serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        
        private final AtomicReference<Runnable> beforeReconnection = new AtomicReference<>();
        
        private volatile boolean lost;
        
        private final int targetPort;
        
        private LosingProxy(final int targetPort) throws IOException {
            this.targetPort = targetPort;
            start(this::accept);
        }
        
        private int getPort() {
            return serverSocket.getLocalPort();
        }
        
        private void loseResponseOfNextDelete(final Runnable task) {
            beforeReconnection.set(task);
        }
        
        private void accept() {
            while (!serverSocket.isClosed()) {
                try {
                    Socket client = serverSocket.accept();
                    if (lost) {
                        lost = false;
                        beforeReconnection.getAndSet(null).run();
                    }
                    Socket server = new Socket(InetAddress.getLoopbackAddress(), targetPort);
                    start(() -> forwardRequests(client, server));
                    start(() -> forwardResponses(client, server));
                } catch (final IOException ignored) {
                    return;
                }
            }
        }
        
        private void forwardRequests(final Socket client, final Socket server) {
            try (
                    Socket ignoredClient = client;
                    Socket ignoredServer = server) {
                DataInputStream input = new DataInputStream(client.getInputStream());
                DataOutputStream output = new DataOutputStream(server.getOutputStream());
                // The first packet connects, and has no operation.
                for (boolean connected = false;; connected = true) {
                    byte[] packet = new byte[input.readInt()];
                    input.readFully(packet);
                    boolean losing = connected && null != beforeReconnection.get() && DELETE_OPERATION == ByteBuffer.wrap(packet).getInt(4);
                    if (losing) {
                        lost = true;
                        // Nothing of the server reaches the client from now on.
                        client.shutdownOutput();
                    }
                    output.writeInt(packet.length);
                    output.write(packet);
                    output.flush();
                    if (losing) {
                        Thread.sleep(500L);
                        return;
                    }
                }
            } catch (final IOException ignored) {
                // The connection is closed.
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        
        private void forwardResponses(final Socket client, final Socket server) {
            try {
                byte[] buffer = new byte[4096];
                for (int length = server.getInputStream().read(buffer); 0 <= length; length = server.getInputStream().read(buffer)) {
                    client.getOutputStream().write(buffer, 0, length);
                }
            } catch (final IOException ignored) {
                // The connection is closed.
            }
        }
        
        private void start(final Runnable task) {
            Thread result = new Thread(task);
            result.setDaemon(true);
            result.start();
        }
        
        @Override
        public void close() throws IOException {
            serverSocket.close();
        }
    }
}
