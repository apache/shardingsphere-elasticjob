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

package org.apache.shardingsphere.elasticjob.error.handler.wechat;

import com.google.common.collect.ImmutableMap;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.json.GsonFactory;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Properties;

/**
 * Job error handler for send error message via wechat.
 */
@Slf4j
public final class WechatJobErrorHandler implements JobErrorHandler {
    
    private static final int MAX_CONTENT_BYTES = 2048;
    
    private final CloseableHttpClient httpclient = HttpClients.createDefault();
    
    private String webhook;
    
    private int connectTimeoutMilliseconds;
    
    private int readTimeoutMilliseconds;
    
    @Override
    public void init(final Properties props) {
        webhook = props.getProperty(WechatPropertiesConstants.WEBHOOK);
        connectTimeoutMilliseconds = Integer.parseInt(props.getProperty(WechatPropertiesConstants.CONNECT_TIMEOUT_MILLISECONDS, WechatPropertiesConstants.DEFAULT_CONNECT_TIMEOUT_MILLISECONDS));
        readTimeoutMilliseconds = Integer.parseInt(props.getProperty(WechatPropertiesConstants.READ_TIMEOUT_MILLISECONDS, WechatPropertiesConstants.DEFAULT_READ_TIMEOUT_MILLISECONDS));
    }
    
    @Override
    public void handleException(final String jobName, final Throwable cause) {
        try (CloseableHttpResponse response = httpclient.execute(createHTTPPostMethod(jobName, cause))) {
            int status = response.getStatusLine().getStatusCode();
            if (HttpURLConnection.HTTP_OK == status) {
                JsonObject body = null == response.getEntity() ? null : GsonFactory.getGson().fromJson(EntityUtils.toString(response.getEntity()), JsonObject.class);
                JsonElement errorCode = null == body ? null : body.get("errcode");
                if (null != errorCode && errorCode.isJsonPrimitive() && "0".equals(errorCode.getAsString())) {
                    log.info("An exception has occurred in Job '{}', an wechat message has been sent successful.", jobName, cause);
                } else {
                    log.error("An exception has occurred in Job '{}' but failed to send wechat because of: {}", jobName, getFailureReason(body, errorCode), cause);
                }
            } else {
                log.error("An exception has occurred in Job '{}' but failed to send wechat because of: unexpected http response status: {}", jobName, status, cause);
            }
        } catch (final IOException | JsonParseException ex) {
            cause.addSuppressed(ex);
            log.error("An exception has occurred in Job '{}' but failed to send wechat because of", jobName, cause);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            // Notification failures must not interrupt job processing.
            // An invalid request URI can include the webhook token in the exception message.
            log.error("An exception has occurred in Job '{}' but failed to send wechat because of: {}", jobName, ex.getClass().getSimpleName(), cause);
        }
    }
    
    private String getFailureReason(final JsonObject body, final JsonElement errorCode) {
        JsonElement errorMessage = null == body ? null : body.get("errmsg");
        if (null != errorMessage && errorMessage.isJsonPrimitive() && !errorMessage.getAsString().isEmpty()) {
            return errorMessage.getAsString();
        }
        return null != errorCode && errorCode.isJsonPrimitive() ? "errcode: " + errorCode.getAsString() : "invalid response";
    }
    
    private HttpPost createHTTPPostMethod(final String jobName, final Throwable cause) {
        HttpPost result = new HttpPost(webhook);
        RequestConfig requestConfig = RequestConfig.custom().setConnectTimeout(connectTimeoutMilliseconds).setSocketTimeout(readTimeoutMilliseconds).build();
        result.setConfig(requestConfig);
        result.setEntity(new StringEntity(getJsonParameter(getErrorMessage(jobName, cause)), ContentType.APPLICATION_JSON));
        return result;
    }
    
    private String getJsonParameter(final String message) {
        return GsonFactory.getGson().toJson(ImmutableMap.of("msgtype", "text", "text", Collections.singletonMap("content", message)));
    }
    
    private String getErrorMessage(final String jobName, final Throwable cause) {
        StringWriter stringWriter = new StringWriter();
        cause.printStackTrace(new PrintWriter(stringWriter, true));
        return truncateContent(String.format("Job '%s' exception occur in job processing, caused by %s", jobName, stringWriter));
    }
    
    private String truncateContent(final String content) {
        CharBuffer result = CharBuffer.wrap(content);
        // The encoder stops before the first character which does not fit as a whole.
        StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPLACE).encode(result, ByteBuffer.allocate(MAX_CONTENT_BYTES), true);
        return content.substring(0, result.position());
    }
    
    @Override
    public String getType() {
        return "WECHAT";
    }
    
    @SneakyThrows(IOException.class)
    @Override
    public void close() {
        httpclient.close();
    }
}
