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
import javax.mail.MessagingException;
import javax.mail.Session;
import javax.mail.Transport;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeUtility;
import java.lang.reflect.Field;
import java.util.Properties;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmailJobErrorHandlerSubjectTest {
    
    @Test
    void assertSubjectIsEncodedWithUtf8WhateverDefaultCharsetIs() throws MessagingException, ReflectiveOperationException {
        // JavaMail derives its default charset from the platform and caches it.
        Field defaultCharset = MimeUtility.class.getDeclaredField("defaultMIMECharset");
        defaultCharset.setAccessible(true);
        Object originalCharset = defaultCharset.get(null);
        defaultCharset.set(null, "us-ascii");
        try {
            MimeMessage actual = sendEmail("任务失败");
            assertThat(actual.getHeader("Subject", null), startsWith("=?UTF-8?"));
            assertThat(actual.getSubject(), is("任务失败"));
        } finally {
            defaultCharset.set(null, originalCharset);
        }
    }
    
    private MimeMessage sendEmail(final String subject) throws MessagingException {
        Properties props = new Properties();
        props.setProperty(EmailPropertiesConstants.HOST, "localhost");
        props.setProperty(EmailPropertiesConstants.PORT, "25");
        props.setProperty(EmailPropertiesConstants.USERNAME, "user");
        props.setProperty(EmailPropertiesConstants.PASSWORD, "password");
        props.setProperty(EmailPropertiesConstants.SUBJECT, subject);
        props.setProperty(EmailPropertiesConstants.FROM, "from@example.com");
        props.setProperty(EmailPropertiesConstants.TO, "to@example.com");
        EmailJobErrorHandler handler = new EmailJobErrorHandler();
        handler.init(props);
        Session session = mock(Session.class);
        Transport transport = mock(Transport.class);
        when(session.getProperties()).thenReturn(new Properties());
        when(session.getTransport()).thenReturn(transport);
        ReflectionUtils.setFieldValue(handler, "session", session);
        handler.handleException("test_job", new RuntimeException("test"));
        ArgumentCaptor<MimeMessage> result = ArgumentCaptor.forClass(MimeMessage.class);
        verify(transport).sendMessage(result.capture(), any(Address[].class));
        return result.getValue();
    }
}
