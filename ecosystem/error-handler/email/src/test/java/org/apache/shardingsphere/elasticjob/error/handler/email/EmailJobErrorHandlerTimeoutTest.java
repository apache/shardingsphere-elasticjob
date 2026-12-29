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

package org.apache.shardingsphere.elasticjob.error.handler.email;

import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.mail.MessagingException;
import javax.mail.Session;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Properties;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class EmailJobErrorHandlerTimeoutTest {
    
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void assertHandleExceptionReturnsIfSmtpServerDoesNotAnswer(final boolean useSsl) throws IOException {
        // The TCP connection is established through the backlog of the server socket, but nothing ever answers.
        try (ServerSocket silentServer = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Properties props = createProperties(silentServer.getLocalPort());
            props.setProperty(EmailPropertiesConstants.IS_USE_SSL, Boolean.toString(useSsl));
            props.setProperty(EmailPropertiesConstants.READ_TIMEOUT_MILLISECONDS, "200");
            EmailJobErrorHandler handler = new EmailJobErrorHandler();
            handler.init(props);
            RuntimeException cause = new RuntimeException("test");
            assertTimeoutPreemptively(Duration.ofSeconds(10L), () -> handler.handleException("test_job", cause));
            assertThat(cause.getSuppressed()[0], instanceOf(MessagingException.class));
        }
    }
    
    @Test
    void assertDefaultTimeouts() {
        EmailJobErrorHandler handler = new EmailJobErrorHandler();
        handler.init(createProperties(25));
        Properties actual = ((Session) ReflectionUtils.getFieldValue(handler, "session")).getProperties();
        assertThat(actual.getProperty("mail.smtp.connectiontimeout"), is("3000"));
        assertThat(actual.getProperty("mail.smtp.timeout"), is("5000"));
        assertThat(actual.getProperty("mail.smtp.writetimeout"), is("5000"));
    }
    
    @Test
    void assertConfiguredTimeouts() {
        Properties props = createProperties(25);
        props.setProperty(EmailPropertiesConstants.CONNECT_TIMEOUT_MILLISECONDS, "100");
        props.setProperty(EmailPropertiesConstants.READ_TIMEOUT_MILLISECONDS, "200");
        EmailJobErrorHandler handler = new EmailJobErrorHandler();
        handler.init(props);
        Properties actual = ((Session) ReflectionUtils.getFieldValue(handler, "session")).getProperties();
        assertThat(actual.getProperty("mail.smtp.connectiontimeout"), is("100"));
        assertThat(actual.getProperty("mail.smtp.timeout"), is("200"));
        assertThat(actual.getProperty("mail.smtp.writetimeout"), is("200"));
    }
    
    private Properties createProperties(final int port) {
        Properties result = new Properties();
        result.setProperty(EmailPropertiesConstants.HOST, "127.0.0.1");
        result.setProperty(EmailPropertiesConstants.PORT, Integer.toString(port));
        result.setProperty(EmailPropertiesConstants.USERNAME, "user");
        result.setProperty(EmailPropertiesConstants.PASSWORD, "password");
        result.setProperty(EmailPropertiesConstants.FROM, "from@example.com");
        result.setProperty(EmailPropertiesConstants.TO, "to@example.com");
        return result;
    }
}
