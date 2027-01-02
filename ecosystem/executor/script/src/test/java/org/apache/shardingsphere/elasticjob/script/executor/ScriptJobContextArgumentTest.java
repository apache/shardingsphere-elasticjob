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

package org.apache.shardingsphere.elasticjob.script.executor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

class ScriptJobContextArgumentTest {
    
    private static final String JSON = "{\"value\":\"North China\"}";
    
    private static final String ESCAPED = "{\\\"value\\\":\\\"North China\\\"}";
    
    @Test
    void assertNonWindowsCommandsReceiveUnchangedJson() {
        assertThat(ScriptJobExecutor.getContextArgument("python", JSON, false), is(JSON));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"cmd", "CMD.EXE", "C:\\Windows\\System32\\cmd.exe", "run.BAT", "tools/run.cmd"})
    void assertWindowsBatchCommandsReceiveUnchangedJson(final String executable) {
        assertThat(ScriptJobExecutor.getContextArgument(executable, JSON, true), is(JSON));
    }
    
    @Test
    @SuppressWarnings("removal")
    void assertWindowsExecutableUsesJdkQuotingMode() {
        String allowAmbiguous = System.getProperty("jdk.lang.Process.allowAmbiguousCommands", null == System.getSecurityManager() ? "true" : "false");
        assertThat(ScriptJobExecutor.getContextArgument("python.exe", JSON, true), is("false".equalsIgnoreCase(allowAmbiguous) ? JSON : ESCAPED));
    }
    
    @Test
    void assertSecurityManagerDeterminesDefaultQuotingMode() {
        assertThat(ScriptJobExecutor.quoteWindowsArgument(JSON, null, false), is(ESCAPED));
        assertThat(ScriptJobExecutor.quoteWindowsArgument(JSON, null, true), is(JSON));
    }
    
    @Test
    void assertExplicitQuotingModeOverridesDefault() {
        assertThat(ScriptJobExecutor.quoteWindowsArgument(JSON, "FALSE", false), is(JSON));
        assertThat(ScriptJobExecutor.quoteWindowsArgument(JSON, "true", true), is(ESCAPED));
    }
    
    @Test
    void assertOnlyBackslashesImmediatelyBeforeQuotesAreDoubled() {
        String json = "{\"path\":\"C:\\\\work\\\\\",\"text\":\"say \\\"hi\\\"\"}";
        String expected = "{\\\"path\\\":\\\"C:\\\\work\\\\\\\\\\\",\\\"text\\\":\\\"say \\\\\\\"hi\\\\\\\"\\\"}";
        assertThat(ScriptJobExecutor.quoteWindowsArgument(json, null, false), is(expected));
    }
}
