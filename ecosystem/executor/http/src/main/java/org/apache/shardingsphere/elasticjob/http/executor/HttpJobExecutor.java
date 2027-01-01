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

package org.apache.shardingsphere.elasticjob.http.executor;

import com.google.common.base.Strings;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.http.pojo.HttpParam;
import org.apache.shardingsphere.elasticjob.http.props.HttpJobProperties;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobExecutionException;
import org.apache.shardingsphere.elasticjob.kernel.infra.json.GsonFactory;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spi.executor.item.type.TypedJobItemExecutor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Http job executor.
 */
@Slf4j
public final class HttpJobExecutor implements TypedJobItemExecutor {
    
    private static final int MAX_LOGGED_RESPONSE_BODY_LENGTH = 4096;
    
    @Override
    public void process(final ElasticJob elasticJob, final JobConfiguration jobConfig, final JobRuntimeService jobRuntimeService, final ShardingContext shardingContext) {
        HttpParam httpParam = new HttpParam(jobConfig.getProps());
        HttpURLConnection connection = null;
        try {
            connection = getHttpURLConnection(httpParam, shardingContext);
            connection.connect();
            String data = Strings.nullToEmpty(httpParam.getData());
            boolean emptyDelete = "DELETE".equals(httpParam.getMethod()) && data.isEmpty();
            if (httpParam.isWriteMethod() && !emptyDelete) {
                try (OutputStream outputStream = connection.getOutputStream()) {
                    outputStream.write(data.getBytes(StandardCharsets.UTF_8));
                }
            }
            int responseCode = connection.getResponseCode();
            if (!isRequestSucceed(responseCode)) {
                String body = readResponseBodyPrefix(connection, responseCode);
                throw new JobExecutionException("HTTP job %s executed with response code %d and response body %s", jobConfig.getJobName(), responseCode, body);
            }
            if (log.isDebugEnabled()) {
                log.debug("HTTP job execute result : {}", readResponseBodyPrefix(connection, responseCode));
            }
        } catch (final IOException ex) {
            throw new JobExecutionException(ex);
        } finally {
            if (null != connection) {
                connection.disconnect();
            }
        }
    }
    
    private HttpURLConnection getHttpURLConnection(final HttpParam httpParam, final ShardingContext shardingContext) throws IOException {
        URL url = new URL(httpParam.getUrl());
        HttpURLConnection result = (HttpURLConnection) url.openConnection();
        result.setRequestMethod(httpParam.getMethod());
        result.setDoOutput(true);
        result.setInstanceFollowRedirects(httpParam.isRedirectFollowed());
        result.setConnectTimeout(httpParam.getConnectTimeoutMilliseconds());
        result.setReadTimeout(httpParam.getReadTimeoutMilliseconds());
        if (!Strings.isNullOrEmpty(httpParam.getContentType())) {
            result.setRequestProperty("Content-Type", httpParam.getContentType());
        }
        result.setRequestProperty(HttpJobProperties.SHARDING_CONTEXT_KEY, getShardingContextHeader(shardingContext));
        return result;
    }
    
    private String getShardingContextHeader(final ShardingContext shardingContext) {
        String json = GsonFactory.getGson().toJson(shardingContext);
        // Escape UTF-16 code units, including both halves of a surrogate pair, before the HTTP client encodes the header.
        StringBuilder result = new StringBuilder(json.length());
        for (int i = 0; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (ch < 0x7F) {
                result.append(ch);
            } else {
                result.append("\\u").append(Strings.padStart(Integer.toHexString(ch), 4, '0'));
            }
        }
        return result.toString();
    }
    
    private String readResponseBodyPrefix(final HttpURLConnection connection, final int responseCode) throws IOException {
        char[] result = new char[MAX_LOGGED_RESPONSE_BODY_LENGTH];
        int length = 0;
        try (Reader reader = new InputStreamReader(getConnectionInputStream(connection, responseCode), StandardCharsets.UTF_8)) {
            int readLength;
            while (length < result.length && -1 != (readLength = reader.read(result, length, result.length - length))) {
                length += readLength;
            }
        }
        return new String(result, 0, length);
    }
    
    private InputStream getConnectionInputStream(final HttpURLConnection connection, final int code) throws IOException {
        if (HttpURLConnection.HTTP_BAD_REQUEST > code) {
            return connection.getInputStream();
        }
        InputStream result = connection.getErrorStream();
        // There is no error stream if the response has no body.
        return null == result ? new ByteArrayInputStream(new byte[0]) : result;
    }
    
    private boolean isRequestSucceed(final int httpStatusCode) {
        return HttpURLConnection.HTTP_OK <= httpStatusCode && HttpURLConnection.HTTP_MULT_CHOICE > httpStatusCode;
    }
    
    @Override
    public String getType() {
        return "HTTP";
    }
}
