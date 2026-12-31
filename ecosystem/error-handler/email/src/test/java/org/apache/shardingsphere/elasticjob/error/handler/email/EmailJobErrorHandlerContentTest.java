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
import org.mockito.ArgumentCaptor;

import javax.mail.Address;
import javax.mail.BodyPart;
import javax.mail.MessagingException;
import javax.mail.Session;
import javax.mail.Transport;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeMultipart;
import java.io.IOException;
import java.util.Properties;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmailJobErrorHandlerContentTest {
    
    @Test
    void assertStackTraceIsSentAsPlainText() throws MessagingException, IOException {
        RuntimeException cause = new RuntimeException("unknown <table>");
        cause.setStackTrace(new StackTraceElement[]{new StackTraceElement("Foo", "<init>", "Foo.java", 7)});
        BodyPart actual = ((MimeMultipart) sendEmail(cause).getContent()).getBodyPart(0);
        assertThat(actual.getContentType(), is("text/plain; charset=utf-8"));
        assertThat((String) actual.getContent(), containsString("unknown <table>" + System.lineSeparator() + "\tat Foo.<init>(Foo.java:7)"));
    }
    
    private MimeMessage sendEmail(final Throwable cause) throws MessagingException {
        Properties props = new Properties();
        props.setProperty(EmailPropertiesConstants.HOST, "localhost");
        props.setProperty(EmailPropertiesConstants.PORT, "25");
        props.setProperty(EmailPropertiesConstants.USERNAME, "user");
        props.setProperty(EmailPropertiesConstants.PASSWORD, "password");
        props.setProperty(EmailPropertiesConstants.FROM, "from@example.com");
        props.setProperty(EmailPropertiesConstants.TO, "to@example.com");
        EmailJobErrorHandler handler = new EmailJobErrorHandler();
        handler.init(props);
        Session session = mock(Session.class);
        Transport transport = mock(Transport.class);
        when(session.getProperties()).thenReturn(new Properties());
        when(session.getTransport()).thenReturn(transport);
        ReflectionUtils.setFieldValue(handler, "session", session);
        handler.handleException("test_job", cause);
        ArgumentCaptor<MimeMessage> result = ArgumentCaptor.forClass(MimeMessage.class);
        verify(transport).sendMessage(result.capture(), any(Address[].class));
        return result.getValue();
    }
}
