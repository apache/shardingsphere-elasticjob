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

package org.apache.shardingsphere.elasticjob.script;

import org.apache.commons.exec.OS;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.json.GsonFactory;
import org.apache.shardingsphere.elasticjob.script.executor.ScriptJobExecutor;
import org.apache.shardingsphere.elasticjob.script.props.ScriptJobProperties;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ScriptJobExecutorQuotingTest {
    
    @ParameterizedTest
    @ValueSource(strings = {"Beijing", "North China", "say \"hello\" in C:\\work\\", "backslash before a quote: \\\""})
    void assertLastArgumentIsShardingContextJson(final String parameter, @TempDir final Path tempDir) throws IOException, URISyntaxException {
        Path java = Paths.get(System.getProperty("java.home"), "bin", "java");
        Path classpath = Paths.get(ArgumentReceiver.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path output = tempDir.resolve("received arguments.txt");
        String commandLine = String.format("\"%s\" -cp \"%s\" %s \"%s\" \"first argument\"", java, classpath, ArgumentReceiver.class.getName(), output);
        ShardingContext context = new ShardingContext("scriptJob", "task", 1, "", 0, parameter, 1L);
        process(commandLine, context);
        assertThat(Files.readAllLines(output), is(Arrays.asList("first argument", GsonFactory.getGson().toJson(context))));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"demo.BAT", "demo.cmd"})
    @SuppressWarnings("removal")
    void assertBatchFileReceivesUnescapedJson(final String fileName, @TempDir final Path tempDir) throws IOException {
        assumeTrue(OS.isFamilyWindows());
        assumeFalse("false".equalsIgnoreCase(System.getProperty("jdk.lang.Process.allowAmbiguousCommands", null == System.getSecurityManager() ? "true" : "false")));
        Path script = tempDir.resolve(fileName);
        Files.write(script, Collections.singletonList("@>\"%~dp0output.txt\" echo %*"));
        ShardingContext context = new ShardingContext("scriptJob", "task", 1, "", 0, "Beijing", 1L);
        process("\"" + script + "\"", context);
        assertThat(Files.readAllLines(tempDir.resolve("output.txt")), is(Collections.singletonList(GsonFactory.getGson().toJson(context))));
    }
    
    @ParameterizedTest
    @MethodSource("commandLineArguments")
    void assertArgumentsArePassedUnchanged(final String arguments, final String expected, @TempDir final Path tempDir) throws IOException {
        assumeFalse(OS.isFamilyWindows());
        Path output = tempDir.resolve("output.txt");
        Path script = tempDir.resolve("directory with blanks").resolve("arguments.sh");
        Files.createDirectory(script.getParent());
        Files.write(script, Arrays.asList("for each in \"$@\"; do", "printf '[%s]' \"$each\" >> '" + output + "'", "done"));
        process("sh \"" + script + "\" " + arguments);
        String actual = new String(Files.readAllBytes(output), StandardCharsets.UTF_8);
        // The last argument is the sharding context.
        assertThat(actual.substring(0, actual.indexOf("[{\"jobName\"")), is(expected));
    }
    
    @Test
    @EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    void assertShardingContextIsEscapedUnderPosixLocale(@TempDir final Path tempDir) throws IOException, InterruptedException {
        assertEscapedShardingContext(processInNewJvm(tempDir, "POSIX"));
    }
    
    @Test
    void assertShardingContextIsEscapedIfDefaultCharsetCannotEncodeIt(@TempDir final Path tempDir) throws IOException, InterruptedException {
        assumeFalse(OS.isFamilyWindows());
        assertEscapedShardingContext(processInNewJvm(tempDir, "POSIX", "-Dfile.encoding=US-ASCII"));
    }
    
    @Test
    void assertShardingContextIsPassedUnchangedUnderUtf8Locale(@TempDir final Path tempDir) throws IOException, InterruptedException {
        assumeFalse(OS.isFamilyWindows());
        // An operating system without this locale falls back to POSIX, and the context is escaped.
        assumeTrue(isNativeEncodingUtf8("C.UTF-8"));
        String actual = processInNewJvm(tempDir, "C.UTF-8", "-Dfile.encoding=UTF-8");
        assertThat(actual, is(GsonFactory.getGson().toJson(ContextSender.createShardingContext())));
    }
    
    @Test
    void assertShardingContextIsPassedUnchangedOnWindows(@TempDir final Path tempDir) throws IOException {
        assumeTrue(OS.isFamilyWindows());
        Path script = tempDir.resolve("context.bat");
        Files.write(script, Arrays.asList("@chcp 65001>nul", "@>\"%~dp0output.txt\" echo %*"));
        ShardingContext context = new ShardingContext("作业", "task", 1, "café", 0, "北京", 1L);
        process("\"" + script + "\"", context);
        assertThat(Files.readAllLines(tempDir.resolve("output.txt"), StandardCharsets.UTF_8), is(Collections.singletonList(GsonFactory.getGson().toJson(context))));
    }
    
    private void assertEscapedShardingContext(final String actual) {
        assertTrue(actual.chars().allMatch(each -> each < 0x80), actual);
        ShardingContext expected = ContextSender.createShardingContext();
        ShardingContext actualContext = GsonFactory.getGson().fromJson(actual, ShardingContext.class);
        assertThat(actualContext.getJobName(), is(expected.getJobName()));
        assertThat(actualContext.getJobParameter(), is(expected.getJobParameter()));
        assertThat(actualContext.getShardingParameter(), is(expected.getShardingParameter()));
    }
    
    // The encodings of a JVM are fixed when it starts, so the job is executed by a new one.
    private boolean isNativeEncodingUtf8(final String locale) throws IOException, InterruptedException {
        ProcessBuilder processBuilder = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(), "-XshowSettings:properties", "-version").redirectErrorStream(true);
        processBuilder.environment().put("LC_ALL", locale);
        Process process = processBuilder.start();
        boolean result;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            result = reader.lines().collect(Collectors.toList()).stream().anyMatch(each -> each.trim().equals("sun.jnu.encoding = UTF-8"));
        }
        assertThat(process.waitFor(), is(0));
        return result;
    }
    
    private String processInNewJvm(final Path tempDir, final String locale, final String... jvmOptions) throws IOException, InterruptedException {
        Path output = tempDir.resolve("output.txt");
        Path script = tempDir.resolve("context.sh");
        Files.write(script, Arrays.asList("for last; do :; done", "printf '%s' \"$last\" > '" + output + "'"));
        List<String> command = new ArrayList<>();
        command.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(Arrays.asList(jvmOptions));
        command.addAll(Arrays.asList("-cp", System.getProperty("java.class.path"), ContextSender.class.getName(), script.toString()));
        ProcessBuilder processBuilder = new ProcessBuilder(command).inheritIO();
        processBuilder.environment().put("LC_ALL", locale);
        assertThat(processBuilder.start().waitFor(), is(0));
        return new String(Files.readAllBytes(output), StandardCharsets.UTF_8);
    }
    
    private static Stream<Arguments> commandLineArguments() {
        return Stream.of(
                Arguments.of("'a b' c", "[a b][c]"),
                Arguments.of("\"a b\"  \t c", "[a b][c]"),
                Arguments.of("' a ' \" b \"", "[ a ][ b ]"),
                Arguments.of("' ' c", "[ ][c]"),
                Arguments.of("\"\n\" 'a\n' \"\tb\r\n\"", "[\n][a\n][\tb\r\n]"),
                Arguments.of("'say \"hi\"' c", "[say \"hi\"][c]"),
                Arguments.of("\"it's\" c", "[it's][c]"),
                Arguments.of("--name='a b'\"c d\"e", "[--name=a bc de]"),
                Arguments.of("'' \"\" c", "[][][c]"),
                Arguments.of("C:\\dir\\file\nc", "[C:\\dir\\file][c]"),
                Arguments.of("c\r\n", "[c]"));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"sh 'a b", "sh \"a b", "   ", "'' a"})
    void assertInvalidCommandLine(final String commandLine) {
        assertThrows(JobConfigurationException.class, () -> process(commandLine));
    }
    
    private void process(final String commandLine) {
        process(commandLine, new ShardingContext("scriptJob", "task", 1, "", 0, "", 1L));
    }
    
    private static void process(final String commandLine, final ShardingContext shardingContext) {
        JobConfiguration jobConfig = JobConfiguration.newBuilder("scriptJob", 1).setProperty(ScriptJobProperties.SCRIPT_KEY, commandLine).build();
        new ScriptJobExecutor().process(null, jobConfig, null, shardingContext);
    }
    
    static final class ContextSender {
        
        // CHECKSTYLE:OFF
        public static void main(final String[] args) {
            // CHECKSTYLE:ON
            process("sh '" + args[0] + "'", createShardingContext());
        }
        
        private static ShardingContext createShardingContext() {
            return new ShardingContext("作业", "task", 1, "café \\u0041", 0, "北京 😀", 1L);
        }
    }
    
    static final class ArgumentReceiver {
        
        // CHECKSTYLE:OFF
        public static void main(final String[] args) throws IOException {
            // CHECKSTYLE:ON
            Files.write(Paths.get(args[0]), Arrays.asList(args).subList(1, args.length));
        }
    }
}
