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
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.script.executor.ScriptJobExecutor;
import org.apache.shardingsphere.elasticjob.script.props.ScriptJobProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ScriptJobExecutorTest {
    
    @Mock
    private ElasticJob elasticJob;
    
    @Mock
    private JobConfiguration jobConfig;
    
    @Mock
    private JobRuntimeService jobRuntimeService;
    
    @Mock
    private Properties properties;
    
    @Mock
    private ShardingContext shardingContext;
    
    private ScriptJobExecutor jobExecutor;
    
    @BeforeEach
    void setUp() {
        jobExecutor = new ScriptJobExecutor();
    }
    
    @Test
    void assertProcessWithJobConfigurationException() {
        assertThrows(JobConfigurationException.class, () -> {
            when(jobConfig.getProps()).thenReturn(properties);
            jobExecutor.process(elasticJob, jobConfig, jobRuntimeService, shardingContext);
        });
    }
    
    @Test
    void assertProcessWithJobSystemException() {
        assertThrows(JobSystemException.class, () -> {
            when(jobConfig.getProps()).thenReturn(properties);
            when(properties.getProperty(ScriptJobProperties.SCRIPT_KEY)).thenReturn("demo.sh");
            jobExecutor.process(elasticJob, jobConfig, jobRuntimeService, shardingContext);
        });
    }
    
    @Test
    void assertProcess() {
        when(jobConfig.getProps()).thenReturn(properties);
        when(properties.getProperty(ScriptJobProperties.SCRIPT_KEY)).thenReturn(determineCommandByPlatform());
        jobExecutor.process(elasticJob, jobConfig, jobRuntimeService, shardingContext);
    }
    
    @Test
    void assertProcessWhenThreadInterrupted(@TempDir final Path tempDir) throws IOException, InterruptedException {
        assumeFalse(OS.isFamilyWindows());
        Path started = tempDir.resolve("started");
        Path script = tempDir.resolve("sleep.sh");
        // "exec" makes the sleeping process the one destroyed on interruption, so that no process is left running.
        Files.write(script, Arrays.asList("touch '" + started + "'", "exec sleep 30"));
        when(jobConfig.getProps()).thenReturn(properties);
        when(properties.getProperty(ScriptJobProperties.SCRIPT_KEY)).thenReturn("sh " + script);
        AtomicReference<Throwable> actual = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                jobExecutor.process(elasticJob, jobConfig, jobRuntimeService, shardingContext);
            } catch (final JobSystemException ex) {
                actual.set(ex);
            }
        });
        thread.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L);
        while (!Files.exists(started) && System.nanoTime() - deadline < 0L) {
            Thread.sleep(10L);
        }
        assertTrue(Files.exists(started));
        thread.interrupt();
        thread.join(TimeUnit.SECONDS.toMillis(10L));
        assertFalse(thread.isAlive());
        assertThat(actual.get(), instanceOf(JobSystemException.class));
    }
    
    @Test
    void assertProcessReturnsOnceScriptHasExitedAndLeftProcessRunning(@TempDir final Path tempDir) throws IOException, InterruptedException {
        assumeFalse(OS.isFamilyWindows());
        Path pid = tempDir.resolve("pid");
        Path script = tempDir.resolve("background.sh");
        // The process which the script leaves running keeps the output of the script open.
        Files.write(script, Arrays.asList("sleep 60 &", "echo $! > '" + pid + "'", "sleep 1"));
        when(jobConfig.getProps()).thenReturn(properties);
        when(properties.getProperty(ScriptJobProperties.SCRIPT_KEY)).thenReturn("sh " + script);
        AtomicReference<Throwable> actual = new AtomicReference<>();
        Thread thread = new Thread(() -> jobExecutor.process(elasticJob, jobConfig, jobRuntimeService, shardingContext));
        thread.setUncaughtExceptionHandler((ignored, ex) -> actual.set(ex));
        thread.start();
        try {
            thread.join(TimeUnit.SECONDS.toMillis(30L));
            assertFalse(thread.isAlive());
            assertNull(actual.get());
        } finally {
            Runtime.getRuntime().exec("kill " + new String(Files.readAllBytes(pid)).trim()).waitFor();
        }
    }
    
    private String determineCommandByPlatform() {
        return OS.isFamilyWindows() ? getWindowsEcho() : getEcho();
    }
    
    private String getWindowsEcho() {
        return "cmd /c echo script-job";
    }
    
    private String getEcho() {
        return "echo script-job";
    }
    
    @Test
    void assertGetType() {
        assertThat(jobExecutor.getType(), is("SCRIPT"));
    }
}
