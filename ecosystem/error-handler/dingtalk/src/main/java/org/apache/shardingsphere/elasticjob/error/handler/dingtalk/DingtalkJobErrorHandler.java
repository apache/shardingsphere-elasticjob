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

package org.apache.shardingsphere.elasticjob.error.handler.dingtalk;

import com.google.common.base.Strings;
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

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Collections;
import java.util.Properties;

/**
 * Job error handler for send error message via Dingtalk.
 */
@Slf4j
public final class DingtalkJobErrorHandler implements JobErrorHandler {
    
    private final CloseableHttpClient httpclient = HttpClients.createDefault();
    
    private String webhook;
    
    private String keyword;
    
    private String secret;
    
    private int connectTimeoutMilliseconds;
    
    private int readTimeoutMilliseconds;
    
    @Override
    public void init(final Properties props) {
        webhook = props.getProperty(DingtalkPropertiesConstants.WEBHOOK);
        keyword = props.getProperty(DingtalkPropertiesConstants.KEYWORD);
        secret = props.getProperty(DingtalkPropertiesConstants.SECRET);
        connectTimeoutMilliseconds = Integer.parseInt(props.getProperty(DingtalkPropertiesConstants.CONNECT_TIMEOUT_MILLISECONDS, DingtalkPropertiesConstants.DEFAULT_CONNECT_TIMEOUT_MILLISECONDS));
        readTimeoutMilliseconds = Integer.parseInt(props.getProperty(DingtalkPropertiesConstants.READ_TIMEOUT_MILLISECONDS, DingtalkPropertiesConstants.DEFAULT_READ_TIMEOUT_MILLISECONDS));
    }
    
    @Override
    public void handleException(final String jobName, final Throwable cause) {
        try (CloseableHttpResponse response = httpclient.execute(createHTTPPostMethod(jobName, cause))) {
            int status = response.getStatusLine().getStatusCode();
            if (HttpURLConnection.HTTP_OK == status) {
                JsonObject body = null == response.getEntity() ? null : GsonFactory.getGson().fromJson(EntityUtils.toString(response.getEntity()), JsonObject.class);
                JsonElement errorCode = null == body ? null : body.get("errcode");
                if (null != errorCode && errorCode.isJsonPrimitive() && "0".equals(errorCode.getAsString())) {
                    log.info("An exception has occurred in Job '{}', an dingtalk message been sent successful.", jobName, cause);
                } else {
                    log.error("An exception has occurred in Job '{}' but failed to send dingtalk because of: {}", jobName, getFailureReason(body, errorCode), cause);
                }
            } else {
                log.error("An exception has occurred in Job '{}' but failed to send dingtalk because of: unexpected http response status: {}", jobName, status, cause);
            }
        } catch (final IOException | JsonParseException ex) {
            cause.addSuppressed(ex);
            log.error("An exception has occurred in Job '{}', but failed to send dingtalk because of", jobName, cause);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            // Notification failures must not interrupt job processing.
            // An invalid request URI can include the webhook token in the exception message.
            log.error("An exception has occurred in Job '{}' but failed to send dingtalk because of: {}", jobName, ex.getClass().getSimpleName(), cause);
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
        HttpPost result = new HttpPost(getURL());
        RequestConfig requestConfig = RequestConfig.custom().setConnectTimeout(connectTimeoutMilliseconds).setSocketTimeout(readTimeoutMilliseconds).build();
        result.setConfig(requestConfig);
        result.setEntity(new StringEntity(getJsonParameter(getErrorMessage(jobName, cause)), ContentType.APPLICATION_JSON));
        return result;
    }
    
    private String getURL() {
        return Strings.isNullOrEmpty(secret) ? webhook : getSignedURL();
    }
    
    private String getSignedURL() {
        long timestamp = System.currentTimeMillis();
        return String.format("%s&timestamp=%s&sign=%s", webhook, timestamp, generateSignature(timestamp));
    }
    
    @SneakyThrows({NoSuchAlgorithmException.class, UnsupportedEncodingException.class, InvalidKeyException.class})
    private String generateSignature(final long timestamp) {
        String algorithmName = "HmacSHA256";
        Mac mac = Mac.getInstance(algorithmName);
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), algorithmName));
        byte[] signData = mac.doFinal((timestamp + "\n" + secret).getBytes(StandardCharsets.UTF_8));
        return URLEncoder.encode(new String(Base64.getEncoder().encode(signData)), StandardCharsets.UTF_8.name());
    }
    
    private String getJsonParameter(final String message) {
        return GsonFactory.getGson().toJson(ImmutableMap.of("msgtype", "text", "text", Collections.singletonMap("content", message)));
    }
    
    private String getErrorMessage(final String jobName, final Throwable cause) {
        StringWriter writer = new StringWriter();
        cause.printStackTrace(new PrintWriter(writer, true));
        String result = String.format("Job '%s' exception occur in job processing, caused by %s", jobName, writer);
        if (!Strings.isNullOrEmpty(keyword)) {
            result = keyword.concat(result);
        }
        return result;
    }
    
    @Override
    public String getType() {
        return "DINGTALK";
    }
    
    @SneakyThrows(IOException.class)
    @Override
    public void close() {
        httpclient.close();
    }
}
