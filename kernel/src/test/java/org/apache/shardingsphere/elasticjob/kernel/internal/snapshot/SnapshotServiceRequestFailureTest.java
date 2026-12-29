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

import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SnapshotServiceRequestFailureTest {
    
    @Mock
    private CoordinatorRegistryCenter regCenter;
    
    private SnapshotService snapshotService;
    
    private int port;
    
    @BeforeEach
    void setUp() {
        snapshotService = new SnapshotService(regCenter, 0);
        snapshotService.listen();
        port = ((ServerSocket) ReflectionUtils.getFieldValue(snapshotService, "serverSocket")).getLocalPort();
    }
    
    @AfterEach
    void tearDown() {
        snapshotService.close();
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"/test_job", "test_job/", "test_job/servers", "/", ".", ".."})
    void assertDumpInvalidJobName(final String jobName) throws IOException {
        assertThat(requestDump(jobName), nullValue());
        verifyNoInteractions(regCenter);
    }
    
    @Test
    void assertServeAfterRegistryCenterFailure() throws IOException {
        when(regCenter.getChildrenKeys("/broken_job")).thenThrow(new RegException(new IllegalStateException("Session expired")));
        when(regCenter.getChildrenKeys("/test_job")).thenReturn(Collections.singletonList("config"));
        when(regCenter.getChildrenKeys("/test_job/config")).thenReturn(Collections.emptyList());
        when(regCenter.getDirectly("/test_job/config")).thenReturn("value");
        when(regCenter.get("/test_job/config")).thenReturn("value");
        assertThat(requestDump("broken_job"), nullValue());
        assertThat(requestDump("test_job"), is("/test_job/config | value"));
    }
    
    private String requestDump(final String jobName) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write((SnapshotService.DUMP_COMMAND + jobName + "\n").getBytes(StandardCharsets.UTF_8));
            return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)).readLine();
        }
    }
}
