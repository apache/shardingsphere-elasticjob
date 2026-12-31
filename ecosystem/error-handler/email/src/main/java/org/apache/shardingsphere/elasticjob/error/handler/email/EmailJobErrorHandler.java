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

import com.google.common.base.Strings;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;

import javax.mail.Authenticator;
import javax.mail.BodyPart;
import javax.mail.Message;
import javax.mail.MessagingException;
import javax.mail.Multipart;
import javax.mail.PasswordAuthentication;
import javax.mail.Session;
import javax.mail.Transport;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeBodyPart;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeMultipart;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Properties;

/**
 * Job error handler for send error message via email.
 */
@Slf4j
public final class EmailJobErrorHandler implements JobErrorHandler {
    
    private Session session;
    
    private WriteTimeoutSocketFactory socketFactory;
    
    private String subject;
    
    private String from;
    
    private String to;
    
    private String cc;
    
    private String bcc;
    
    @Override
    public void init(final Properties props) {
        String host = props.getProperty(EmailPropertiesConstants.HOST);
        int port = Integer.parseInt(props.getProperty(EmailPropertiesConstants.PORT));
        boolean isUseSSL = Boolean.parseBoolean(props.getProperty(EmailPropertiesConstants.IS_USE_SSL, EmailPropertiesConstants.DEFAULT_IS_USE_SSL));
        boolean isDebug = Boolean.parseBoolean(props.getProperty(EmailPropertiesConstants.IS_DEBUG, EmailPropertiesConstants.DEFAULT_IS_DEBUG));
        String username = props.getProperty(EmailPropertiesConstants.USERNAME);
        String password = props.getProperty(EmailPropertiesConstants.PASSWORD);
        String sslTrust = props.getProperty(EmailPropertiesConstants.SSL_TRUST);
        Properties sessionProps = createSessionProperties(host, port, isUseSSL, isDebug, sslTrust);
        setTimeouts(sessionProps, props);
        setSocketFactory(sessionProps, props);
        session = Session.getInstance(sessionProps, getSessionAuthenticator(username, password));
        subject = props.getProperty(EmailPropertiesConstants.SUBJECT, EmailPropertiesConstants.DEFAULT_SUBJECT);
        from = props.getProperty(EmailPropertiesConstants.FROM);
        to = props.getProperty(EmailPropertiesConstants.TO);
        cc = props.getProperty(EmailPropertiesConstants.CC);
        bcc = props.getProperty(EmailPropertiesConstants.BCC);
    }
    
    private Properties createSessionProperties(final String host, final int port, final boolean isUseSSL, final boolean isDebug, final String sslTrust) {
        Properties result = new Properties();
        result.put("mail.smtp.host", host);
        result.put("mail.smtp.port", port);
        result.put("mail.smtp.auth", Boolean.TRUE.toString());
        result.put("mail.transport.protocol", "smtp");
        result.setProperty("mail.debug", Boolean.toString(isDebug));
        if (isUseSSL) {
            result.setProperty("mail.smtp.ssl.enable", Boolean.TRUE.toString());
            // JavaMail does not verify by default that the certificate belongs to the host. A server trusted by email.ssl.trust is not verified.
            if (Strings.isNullOrEmpty(sslTrust)) {
                result.setProperty("mail.smtp.ssl.checkserveridentity", Boolean.TRUE.toString());
            } else {
                result.setProperty("mail.smtp.ssl.trust", sslTrust);
            }
        }
        return result;
    }
    
    private void setTimeouts(final Properties sessionProps, final Properties props) {
        String connectTimeout = props.getProperty(EmailPropertiesConstants.CONNECT_TIMEOUT_MILLISECONDS, EmailPropertiesConstants.DEFAULT_CONNECT_TIMEOUT_MILLISECONDS);
        String readTimeout = props.getProperty(EmailPropertiesConstants.READ_TIMEOUT_MILLISECONDS, EmailPropertiesConstants.DEFAULT_READ_TIMEOUT_MILLISECONDS);
        sessionProps.setProperty("mail.smtp.connectiontimeout", connectTimeout);
        sessionProps.setProperty("mail.smtp.timeout", readTimeout);
    }
    
    /*
     * The property mail.smtp.writetimeout of JavaMail is not used: JavaMail does not close the socket if the TLS handshake fails, and the non-daemon thread which it starts for the write timeout of
     * each socket then stays alive.
     */
    private void setSocketFactory(final Properties sessionProps, final Properties props) {
        socketFactory = new WriteTimeoutSocketFactory(Integer.parseInt(
                props.getProperty(EmailPropertiesConstants.READ_TIMEOUT_MILLISECONDS, EmailPropertiesConstants.DEFAULT_READ_TIMEOUT_MILLISECONDS)));
        sessionProps.put("mail.smtp.socketFactory", socketFactory);
        sessionProps.setProperty("mail.smtp.socketFactory.fallback", Boolean.FALSE.toString());
    }
    
    private Authenticator getSessionAuthenticator(final String username, final String password) {
        return new Authenticator() {
            
            @Override
            public PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(username, password);
            }
        };
    }
    
    @Override
    public void handleException(final String jobName, final Throwable cause) {
        String errorMessage = getErrorMessage(jobName, cause);
        try {
            sendMessage(createMessage(errorMessage));
            log.info("An exception has occurred in Job '{}', an email has been sent successfully.", jobName, cause);
        } catch (final MessagingException ex) {
            cause.addSuppressed(ex);
            log.error("An exception has occurred in Job '{}' but failed to send email because of", jobName, cause);
        }
    }
    
    private String getErrorMessage(final String jobName, final Throwable cause) {
        StringWriter writer = new StringWriter();
        cause.printStackTrace(new PrintWriter(writer, true));
        return String.format("Job '%s' exception occur in job processing, caused by %s", jobName, writer);
    }
    
    private Message createMessage(final String content) throws MessagingException {
        MimeMessage result = new MimeMessage(session);
        result.setFrom(new InternetAddress(from));
        result.setSubject(subject, StandardCharsets.UTF_8.name());
        result.setSentDate(new Date());
        Multipart multipart = new MimeMultipart();
        BodyPart mailBody = new MimeBodyPart();
        mailBody.setContent(content, "text/plain; charset=utf-8");
        multipart.addBodyPart(mailBody);
        result.setContent(multipart);
        addRecipients(result, Message.RecipientType.TO, to);
        addRecipients(result, Message.RecipientType.CC, cc);
        addRecipients(result, Message.RecipientType.BCC, bcc);
        result.saveChanges();
        return result;
    }
    
    private void addRecipients(final MimeMessage message, final Message.RecipientType recipientType, final String addresses) throws MessagingException {
        if (StringUtils.isBlank(addresses)) {
            return;
        }
        for (InternetAddress each : InternetAddress.parse(addresses)) {
            message.addRecipient(recipientType, each);
        }
    }
    
    private void sendMessage(final Message message) throws MessagingException {
        try (Transport transport = session.getTransport()) {
            transport.connect();
            transport.sendMessage(message, message.getAllRecipients());
        } finally {
            socketFactory.closeSocket();
        }
    }
    
    @Override
    public String getType() {
        return "EMAIL";
    }
}
