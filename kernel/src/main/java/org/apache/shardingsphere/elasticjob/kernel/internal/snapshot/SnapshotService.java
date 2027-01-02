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
import org.apache.shardingsphere.elasticjob.kernel.infra.util.SensitiveInfoUtils;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Snapshot service.
 */
@Slf4j
public final class SnapshotService {
    
    public static final String DUMP_COMMAND = "dump@";
    
    private static final long MAX_ACCEPT_BACKOFF_MILLIS = 1000L;
    
    private static final int ACCEPT_FAILURES_PER_LOG = 60;
    
    private final int port;
    
    private final CoordinatorRegistryCenter regCenter;
    
    private volatile ServerSocket serverSocket;
    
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
        new Thread(() -> serve(openedSocket), threadName).start();
        return localPort;
    }
    
    private void serve(final ServerSocket openedSocket) {
        int acceptFailures = 0;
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
            try {
                process(socket);
                // CHECKSTYLE:OFF
            } catch (final IOException | RuntimeException ex) {
                // CHECKSTYLE:ON
                log.error("ElasticJob: Snapshot service process request failure, error is: ", ex);
            }
        }
    }
    
    private void pauseAfterAcceptFailure(final int acceptFailures) {
        try {
            Thread.sleep(Math.min(MAX_ACCEPT_BACKOFF_MILLIS, 50L * acceptFailures));
        } catch (final InterruptedException ignored) {
            // A request may leave the interrupt flag set. It stays cleared here, because only closing the socket stops the service.
        }
    }
    
    private void process(final Socket socket) throws IOException {
        try (
                BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
                Socket ignored = socket) {
            String cmdLine = reader.readLine();
            if (null != cmdLine && cmdLine.startsWith(DUMP_COMMAND) && cmdLine.split("@").length == 2) {
                String jobName = cmdLine.split("@")[1];
                if (isValidJobName(jobName)) {
                    String result = dumpJobDirectly(jobName);
                    outputMessage(writer, result);
                }
            }
        }
    }
    
    private boolean isValidJobName(final String jobName) {
        return !jobName.contains("/") && !".".equals(jobName) && !"..".equals(jobName);
    }
    
    private void dumpDirectly(final String path, final String configPath, final List<String> result) {
        for (String each : regCenter.getChildrenKeys(path)) {
            String nodePath = path + "/" + each;
            String value = Optional.ofNullable(regCenter.getDirectly(nodePath)).orElse("");
            String cacheValue = Optional.ofNullable(regCenter.get(nodePath)).orElse("");
            boolean isCacheInSync = value.equals(cacheValue);
            if (nodePath.equals(configPath)) {
                value = SensitiveInfoUtils.maskSensitiveJobExtraConfigurations(value);
                cacheValue = SensitiveInfoUtils.maskSensitiveJobExtraConfigurations(cacheValue);
            }
            if (isCacheInSync) {
                result.add(String.join(" | ", nodePath, value));
            } else {
                result.add(String.join(" | ", nodePath, value, nodePath, cacheValue));
            }
            dumpDirectly(nodePath, configPath, result);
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
        dumpDirectly(path, path + "/config", result);
        return String.join("\n", SensitiveInfoUtils.filterSensitiveIps(result)) + "\n";
    }
    
    /**
     * Dump job.
     * @param instanceIp job instance ip addr
     * @param dumpPort dump port
     * @param jobName job's name
     * @return dump job's info
     * @throws IOException i/o exception
     */
    public static String dumpJob(final String instanceIp, final int dumpPort, final String jobName) throws IOException {
        try (
                Socket socket = new Socket(instanceIp, dumpPort);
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
            return sb.toString();
        }
    }
    
    private void outputMessage(final BufferedWriter outputWriter, final String msg) throws IOException {
        outputWriter.append(msg);
        outputWriter.flush();
    }
    
    /**
     * Close listener.
     */
    public void close() {
        if (null != serverSocket && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (final IOException ex) {
                log.error("ElasticJob: Snapshot service close failure, error is: ", ex);
            }
        }
    }
}
