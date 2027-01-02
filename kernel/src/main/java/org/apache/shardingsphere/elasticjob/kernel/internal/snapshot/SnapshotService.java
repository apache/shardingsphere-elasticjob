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

package org.apache.shardingsphere.elasticjob.kernel.internal.snapshot;

import com.google.common.base.Preconditions;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.infra.exception.ElasticJobPreconditions;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.SensitiveInfoUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Snapshot service.
 */
@Slf4j
public final class SnapshotService {
    
    public static final String DUMP_COMMAND = "dump@";
    
    private static final long MAX_ACCEPT_BACKOFF_MILLIS = 1000L;
    
    private static final int ACCEPT_FAILURES_PER_LOG = 60;
    
    private static final int MAX_CONNECTIONS = 16;
    
    private static final long REJECTION_LOG_INTERVAL_MILLIS = 60_000L;
    
    private static final int MAX_COMMAND_LENGTH = 1024;
    
    private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
    
    private static final int RESPONSE_TIMEOUT_MILLIS = 60_000;
    
    private final int port;
    
    private final CoordinatorRegistryCenter regCenter;
    
    private volatile ServerSocket serverSocket;
    
    private final Set<Socket> connections = ConcurrentHashMap.newKeySet();
    
    private final Set<Socket> respondingConnections = ConcurrentHashMap.newKeySet();
    
    private long commandTimeoutMillis = 5_000L;
    
    private long writeTimeoutMillis = 30_000L;
    
    private long rejectionLogIntervalMillis = REJECTION_LOG_INTERVAL_MILLIS;
    
    public SnapshotService(final CoordinatorRegistryCenter regCenter, final int port) {
        Preconditions.checkArgument(port >= 0 && port <= 0xFFFF, "Port value out of range: " + port);
        this.regCenter = regCenter;
        this.port = port;
    }
    
    /**
     * Start to listen.
     */
    public void listen() {
        try {
            log.info("ElasticJob: Snapshot service is running on port '{}'", openSocket(port));
        } catch (final IOException ex) {
            log.error("ElasticJob: Snapshot service listen failure, error is: ", ex);
        }
    }
    
    private int openSocket(final int port) throws IOException {
        ServerSocket openedSocket = new ServerSocket(port);
        serverSocket = openedSocket;
        int localPort = openedSocket.getLocalPort();
        String threadName = String.format(Locale.ROOT, "elasticjob-snapshot-service-%d", localPort);
        newDaemonThreadFactory(threadName).newThread(() -> serve(openedSocket, threadName)).start();
        return localPort;
    }
    
    private ThreadFactory newDaemonThreadFactory(final String threadName) {
        return runnable -> {
            Thread result = new Thread(runnable, threadName);
            result.setDaemon(true);
            return result;
        };
    }
    
    private void serve(final ServerSocket openedSocket, final String threadName) {
        ThreadPoolExecutor connectionExecutor = new ThreadPoolExecutor(
                MAX_CONNECTIONS, MAX_CONNECTIONS, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), newDaemonThreadFactory(threadName + "-connection"));
        connectionExecutor.allowCoreThreadTimeOut(true);
        ScheduledThreadPoolExecutor timeoutExecutor = new ScheduledThreadPoolExecutor(1, newDaemonThreadFactory(threadName + "-timeout"));
        timeoutExecutor.setRemoveOnCancelPolicy(true);
        try {
            acceptConnections(openedSocket, connectionExecutor, timeoutExecutor);
        } finally {
            connectionExecutor.shutdown();
            timeoutExecutor.shutdown();
        }
    }
    
    private void acceptConnections(final ServerSocket openedSocket, final ThreadPoolExecutor connectionExecutor, final ScheduledExecutorService timeoutExecutor) {
        int acceptFailures = 0;
        int unloggedRejections = 0;
        long nextRejectionLogNanos = System.nanoTime();
        while (!openedSocket.isClosed()) {
            Socket socket;
            try {
                socket = openedSocket.accept();
                acceptFailures = 0;
                // CHECKSTYLE:OFF
            } catch (final IOException | RuntimeException ex) {
                // CHECKSTYLE:ON
                if (openedSocket.isClosed()) {
                    return;
                }
                if (0 == acceptFailures % ACCEPT_FAILURES_PER_LOG) {
                    log.error("ElasticJob: Snapshot service open socket failure, {} failures in a row, error is: ", acceptFailures + 1, ex);
                }
                acceptFailures++;
                pauseAfterAcceptFailure(acceptFailures);
                continue;
            }
            // The connections are counted here and not by the executor, as a thread may still be busy for a moment after its connection has been closed.
            if (MAX_CONNECTIONS <= connections.size()) {
                // A client which keeps connecting must not fill the log.
                if (0L <= System.nanoTime() - nextRejectionLogNanos) {
                    log.warn("ElasticJob: Snapshot service is serving {} connections already, close the new one, {} others closed since this was logged last",
                            MAX_CONNECTIONS, unloggedRejections);
                    nextRejectionLogNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(rejectionLogIntervalMillis);
                    unloggedRejections = 0;
                } else {
                    unloggedRejections++;
                }
                closeConnection(socket);
                continue;
            }
            connections.add(socket);
            // The service may have been closed before the connection was added, so close() may not have seen it.
            if (openedSocket.isClosed()) {
                closeConnection(socket);
                return;
            }
            connectionExecutor.execute(() -> serveConnection(openedSocket, socket, timeoutExecutor));
        }
    }
    
    private void serveConnection(final ServerSocket openedSocket, final Socket socket, final ScheduledExecutorService timeoutExecutor) {
        try {
            process(socket, timeoutExecutor);
            // CHECKSTYLE:OFF
        } catch (final IOException | RuntimeException ex) {
            // CHECKSTYLE:ON
            // A connection which is closed by a timeout or by close() has been removed already, so its failure is expected.
            if (connections.contains(socket) && !openedSocket.isClosed()) {
                log.error("ElasticJob: Snapshot service process request failure, error is: ", ex);
            }
        } finally {
            closeConnection(socket);
        }
    }
    
    private void closeConnection(final Socket socket) {
        connections.remove(socket);
        respondingConnections.remove(socket);
        try {
            socket.close();
        } catch (final IOException ex) {
            log.warn("ElasticJob: Snapshot service close connection failure, error is: ", ex);
        }
    }
    
    private void pauseAfterAcceptFailure(final int acceptFailures) {
        try {
            Thread.sleep(Math.min(MAX_ACCEPT_BACKOFF_MILLIS, 50L * acceptFailures));
        } catch (final InterruptedException ignored) {
            // A request may leave the interrupt flag set. It stays cleared here, because only closing the socket stops the service.
        }
    }
    
    private void process(final Socket socket, final ScheduledExecutorService timeoutExecutor) throws IOException {
        // The reader and the writer are not closed here. Closing either one closes the socket, which has to be left to closeConnection,
        // so that the connection is not counted any more when the client sees it closed.
        BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        Future<?> commandTimeout = closeAfter(socket, commandTimeoutMillis, "the command is not complete", timeoutExecutor);
        String cmdLine;
        try {
            cmdLine = readCommand(reader);
        } finally {
            commandTimeout.cancel(false);
        }
        if (cmdLine.startsWith(DUMP_COMMAND) && cmdLine.split("@").length == 2) {
            String jobName = cmdLine.split("@")[1];
            if (isValidJobName(jobName)) {
                String result = dumpJobDirectly(jobName);
                Future<?> writeTimeout;
                // close() either has closed the connection before this, or leaves it to receive the whole response.
                // It also stops the timeouts, so the one of this response has to be scheduled before.
                synchronized (respondingConnections) {
                    respondingConnections.add(socket);
                    writeTimeout = closeAfter(socket, writeTimeoutMillis, "the response is not sent", timeoutExecutor);
                }
                try {
                    outputMessage(socket, result);
                } finally {
                    writeTimeout.cancel(false);
                }
            }
        }
    }
    
    private Future<?> closeAfter(final Socket socket, final long delayMillis, final String reason, final ScheduledExecutorService timeoutExecutor) {
        return timeoutExecutor.schedule(() -> {
            if (connections.contains(socket)) {
                log.warn("ElasticJob: Snapshot service close a connection, as {} within {} milliseconds", reason, delayMillis);
                closeConnection(socket);
            }
        }, delayMillis, TimeUnit.MILLISECONDS);
    }
    
    private String readCommand(final Reader reader) throws IOException {
        StringBuilder result = new StringBuilder();
        int each = reader.read();
        while (-1 != each && '\n' != each && '\r' != each) {
            if (MAX_COMMAND_LENGTH == result.length()) {
                log.warn("ElasticJob: Snapshot service reject a command longer than {} characters", MAX_COMMAND_LENGTH);
                return "";
            }
            result.append((char) each);
            each = reader.read();
        }
        return result.toString();
    }
    
    private boolean isValidJobName(final String jobName) {
        return !jobName.contains("/") && !".".equals(jobName) && !"..".equals(jobName);
    }
    
    private void dumpDirectly(final String path, final List<String> result) {
        for (String each : regCenter.getChildrenKeys(path)) {
            String nodePath = path + "/" + each;
            String value = Optional.ofNullable(regCenter.getDirectly(nodePath)).orElse("");
            String cacheValue = Optional.ofNullable(regCenter.get(nodePath)).orElse("");
            if (value.equals(cacheValue)) {
                result.add(String.join(" | ", nodePath, value));
            } else {
                result.add(String.join(" | ", nodePath, value, nodePath, cacheValue));
            }
            dumpDirectly(nodePath, result);
        }
    }
    
    /**
     * Dump job.
     *
     * <p>Every node is dumped as {@code path | value}, with the value read from the registry center directly.
     * If the value read through the cache is different, the node is dumped as {@code path | value | path | cache value}.</p>
     *
     * @param jobName job's name
     * @return dump job's info
     */
    public String dumpJobDirectly(final String jobName) {
        String path = "/" + jobName;
        final List<String> result = new ArrayList<>();
        dumpDirectly(path, result);
        return String.join("\n", SensitiveInfoUtils.filterSensitiveIps(result)) + "\n";
    }
    
    /**
     * Dump job.
     * @param instanceIp job instance ip addr
     * @param dumpPort dump port
     * @param jobName job's name
     * @return dump job's info
     * @throws IOException if the service cannot be reached in time, or it closes or resets the connection instead of responding completely
     */
    public static String dumpJob(final String instanceIp, final int dumpPort, final String jobName) throws IOException {
        try (
                Socket socket = connect(instanceIp, dumpPort);
                BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
            writer.write(DUMP_COMMAND + jobName);
            writer.newLine();
            writer.flush();
            StringBuilder sb = new StringBuilder();
            String line;
            while (null != (line = reader.readLine())) {
                sb.append(line).append("\n");
            }
            // A response ends with a line break even if the job has no node.
            String result = sb.toString();
            ElasticJobPreconditions.checkNotEmpty(result, () -> new IOException("The snapshot service closed the connection without a response"));
            return result;
        }
    }
    
    private static Socket connect(final String instanceIp, final int dumpPort) throws IOException {
        Socket result = new Socket();
        try {
            result.connect(new InetSocketAddress(InetAddress.getByName(instanceIp), dumpPort), CONNECT_TIMEOUT_MILLIS);
            result.setSoTimeout(RESPONSE_TIMEOUT_MILLIS);
        } catch (final IOException ex) {
            result.close();
            throw ex;
        }
        return result;
    }
    
    private void outputMessage(final Socket socket, final String msg) throws IOException {
        // Closing the connection before the response is written resets it, so that the client cannot take a part of the response for all of it.
        socket.setSoLinger(true, 0);
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        writer.append(msg);
        writer.flush();
        socket.setSoLinger(false, 0);
    }
    
    /**
     * Close listener.
     */
    public void close() {
        synchronized (respondingConnections) {
            if (null != serverSocket && !serverSocket.isClosed()) {
                try {
                    serverSocket.close();
                } catch (final IOException ex) {
                    log.error("ElasticJob: Snapshot service close failure, error is: ", ex);
                }
            }
            // A connection whose response is being sent is closed once it is sent or the time limit for sending it is over.
            connections.stream().filter(each -> !respondingConnections.contains(each)).forEach(this::closeConnection);
        }
    }
}
