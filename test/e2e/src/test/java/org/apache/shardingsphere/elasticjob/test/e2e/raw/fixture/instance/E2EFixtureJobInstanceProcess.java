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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.instance;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Job instance which runs in its own JVM, see {@link E2EFixtureJobInstanceMain}.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class E2EFixtureJobInstanceProcess {
    
    private static final long EXIT_TIMEOUT_SECONDS = 30L;
    
    private static final int MAX_OUTPUT_LENGTH = 8000;
    
    private final Process process;
    
    private final Path outputFile;
    
    /**
     * Start a job instance in its own JVM.
     *
     * @param connectString connect string of the registry center
     * @param namespace namespace of the registry center
     * @param jobName job name
     * @param instanceName name of the job instance, which is chosen by the test
     * @param labels labels of the job instance, which are separated by comma, or null if it has none
     * @param blocking whether the job blocks when it is executed
     * @return job instance
     * @throws IOException IO exception
     */
    public static E2EFixtureJobInstanceProcess start(final String connectString, final String namespace, final String jobName,
                                                     final String instanceName, final String labels, final boolean blocking) throws IOException {
        List<String> command = new ArrayList<>();
        command.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Xmx128m");
        // A job instance does little work, so compiling its code with C1 only makes its JVM start faster and takes less CPU from the other JVMs of the test.
        command.add("-XX:TieredStopAtLevel=1");
        if (null != labels) {
            command.add("-D" + JobInstance.INSTANCE_LABELS + "=" + labels);
        }
        command.add("-cp");
        // If Surefire starts the forked JVM with a manifest-only JAR, which refers to every entry of the class path, it keeps the path of the JAR in this property.
        // The JAR is much shorter than the class path, which keeps the command line within the limit of the platforms with a short one, such as Windows.
        command.add(System.getProperty("surefire.real.class.path", System.getProperty("java.class.path")));
        command.add(E2EFixtureJobInstanceMain.class.getName());
        command.addAll(Arrays.asList(connectString, namespace, jobName, instanceName, String.valueOf(blocking)));
        Path outputFile = Paths.get("target", "e2e-job-instances", jobName + "-" + instanceName + ".log");
        Files.createDirectories(outputFile.getParent());
        return new E2EFixtureJobInstanceProcess(new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(outputFile.toFile()).start(), outputFile);
    }
    
    /**
     * Stop the job instance gracefully, like an application which is shut down.
     *
     * @throws IOException IO exception
     * @throws InterruptedException interrupted exception
     */
    public void stop() throws IOException, InterruptedException {
        process.getOutputStream().close();
        if (!process.waitFor(EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            kill();
        }
    }
    
    /**
     * Kill the job instance without giving it a chance to clean up, like a server which crashes.
     *
     * @throws InterruptedException interrupted exception
     */
    public void kill() throws InterruptedException {
        process.destroyForcibly();
        process.waitFor(EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
    
    /**
     * Judge whether the job instance is running.
     *
     * @return whether the job instance is running
     */
    public boolean isAlive() {
        return process.isAlive();
    }
    
    /**
     * Get the end of the output of the job instance, which helps to find out why a test has failed.
     *
     * @return end of the output of the job instance
     */
    public String getOutput() {
        try {
            String result = new String(Files.readAllBytes(outputFile), StandardCharsets.UTF_8);
            return result.length() > MAX_OUTPUT_LENGTH ? result.substring(result.length() - MAX_OUTPUT_LENGTH) : result;
        } catch (final IOException ex) {
            return "The output is not available: " + ex.getMessage();
        }
    }
}
