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

import javax.mail.PasswordAuthentication;
import javax.mail.Session;
import java.util.Properties;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;

class EmailJobErrorHandlerSessionTest {
    
    @Test
    void assertEachHandlerKeepsItsOwnSmtpSettings() {
        Session first = createSession("smtp-a.example.com", 465, "user-a", "password-a", true, "100", "200");
        Session second = createSession("smtp-b.example.com", 2525, "user-b", "password-b", false, "300", "400");
        assertSession(first, "smtp-a.example.com", 465, "user-a", "password-a", "100", "200");
        assertSession(second, "smtp-b.example.com", 2525, "user-b", "password-b", "300", "400");
        assertThat(first.getProperties().getProperty("mail.smtp.ssl.enable"), is("true"));
        assertFalse(second.getProperties().containsKey("mail.smtp.ssl.enable"));
    }
    
    @Test
    void assertServerIdentityIsCheckedUnlessSslTrustIsConfigured() {
        Properties props = new Properties();
        props.setProperty(EmailPropertiesConstants.HOST, "smtp.example.com");
        props.setProperty(EmailPropertiesConstants.PORT, "465");
        EmailJobErrorHandler handler = new EmailJobErrorHandler();
        handler.init(props);
        assertThat(((Session) ReflectionUtils.getFieldValue(handler, "session")).getProperties().getProperty("mail.smtp.ssl.checkserveridentity"), is("true"));
        props.setProperty(EmailPropertiesConstants.SSL_TRUST, "smtp.example.com");
        handler.init(props);
        assertFalse(((Session) ReflectionUtils.getFieldValue(handler, "session")).getProperties().containsKey("mail.smtp.ssl.checkserveridentity"));
    }
    
    private Session createSession(final String host, final int port, final String username, final String password, final boolean useSsl, final String connectTimeout, final String readTimeout) {
        Properties props = new Properties();
        props.setProperty(EmailPropertiesConstants.HOST, host);
        props.setProperty(EmailPropertiesConstants.PORT, Integer.toString(port));
        props.setProperty(EmailPropertiesConstants.USERNAME, username);
        props.setProperty(EmailPropertiesConstants.PASSWORD, password);
        props.setProperty(EmailPropertiesConstants.IS_USE_SSL, Boolean.toString(useSsl));
        props.setProperty(EmailPropertiesConstants.CONNECT_TIMEOUT_MILLISECONDS, connectTimeout);
        props.setProperty(EmailPropertiesConstants.READ_TIMEOUT_MILLISECONDS, readTimeout);
        EmailJobErrorHandler handler = new EmailJobErrorHandler();
        handler.init(props);
        return (Session) ReflectionUtils.getFieldValue(handler, "session");
    }
    
    private void assertSession(final Session session, final String host, final int port, final String username, final String password, final String connectTimeout, final String readTimeout) {
        assertThat(session.getProperties().get("mail.smtp.host"), is(host));
        assertThat(session.getProperties().get("mail.smtp.port"), is(port));
        assertThat(session.getProperties().getProperty("mail.smtp.connectiontimeout"), is(connectTimeout));
        assertThat(session.getProperties().getProperty("mail.smtp.timeout"), is(readTimeout));
        PasswordAuthentication actual = session.requestPasswordAuthentication(null, port, "smtp", null, null);
        assertThat(actual.getUserName(), is(username));
        assertThat(actual.getPassword(), is(password));
    }
}
