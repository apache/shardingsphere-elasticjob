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
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class ScriptJobExecutorQuotingTest {
    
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
    void assertShardingContextIsPassedAsAsciiJson(@TempDir final Path tempDir) throws IOException {
        assumeFalse(OS.isFamilyWindows());
        Path output = tempDir.resolve("output.txt");
        Path script = tempDir.resolve("context.sh");
        Files.write(script, Arrays.asList("for last; do :; done", "printf '%s' \"$last\" > '" + output + "'"));
        ShardingContext expected = new ShardingContext("作业", "task", 1, "café \\u0041", 0, "北京 😀", 1L);
        JobConfiguration jobConfig = JobConfiguration.newBuilder("scriptJob", 1).setProperty(ScriptJobProperties.SCRIPT_KEY, "sh '" + script + "'").build();
        new ScriptJobExecutor().process(null, jobConfig, null, expected);
        String actual = new String(Files.readAllBytes(output), StandardCharsets.UTF_8);
        assertTrue(actual.chars().allMatch(each -> each < 0x80), actual);
        ShardingContext actualContext = GsonFactory.getGson().fromJson(actual, ShardingContext.class);
        assertThat(actualContext.getJobName(), is(expected.getJobName()));
        assertThat(actualContext.getJobParameter(), is(expected.getJobParameter()));
        assertThat(actualContext.getShardingParameter(), is(expected.getShardingParameter()));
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
        JobConfiguration jobConfig = JobConfiguration.newBuilder("scriptJob", 1).setProperty(ScriptJobProperties.SCRIPT_KEY, commandLine).build();
        new ScriptJobExecutor().process(null, jobConfig, null, new ShardingContext("scriptJob", "task", 1, "", 0, "", 1L));
    }
}
