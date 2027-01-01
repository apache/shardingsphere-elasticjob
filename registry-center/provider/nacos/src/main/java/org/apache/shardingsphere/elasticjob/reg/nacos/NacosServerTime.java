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

package org.apache.shardingsphere.elasticjob.reg.nacos;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Time of a Nacos server.
 *
 * <p>Nacos has no API which returns its time, so it is read from the {@code Date} header of a response of the HTTP server,
 * which every response has, also one which rejects the request.</p>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
@Slf4j
final class NacosServerTime {
    
    private static final int DEFAULT_PORT = 8848;
    
    /**
     * Get the time of the first server which answers.
     *
     * @param serverAddresses server addresses, separated by commas
     * @param timeoutMilliseconds timeout of connecting and of reading the response
     * @return time of the server in milliseconds
     * @throws RegException if no server tells its time
     */
    static long get(final String serverAddresses, final int timeoutMilliseconds) {
        IOException failure = null;
        for (String each : serverAddresses.split(",")) {
            try {
                return read(toUrl(each.trim()), timeoutMilliseconds);
            } catch (final IOException ex) {
                log.debug("Elastic job: cannot get the time of the nacos server {}.", each, ex);
                failure = ex;
            }
        }
        throw new RegException(new IllegalStateException("Cannot get the time of the nacos server " + serverAddresses, failure));
    }
    
    // An address without a scheme is a host with an optional port, as for the nacos client.
    private static URL toUrl(final String address) throws IOException {
        URL result = new URL(address.contains("://") ? address : "http://" + address);
        int port = -1 == result.getPort() && !address.contains("://") ? DEFAULT_PORT : result.getPort();
        return new URL(result.getProtocol(), result.getHost(), port, "/nacos/");
    }
    
    private static long read(final URL url, final int timeoutMilliseconds) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("HEAD");
        connection.setConnectTimeout(timeoutMilliseconds);
        connection.setReadTimeout(timeoutMilliseconds);
        connection.setUseCaches(false);
        connection.setInstanceFollowRedirects(false);
        try {
            long requestedAt = System.currentTimeMillis();
            connection.getResponseCode();
            long answeredAt = System.currentTimeMillis();
            long date = connection.getDate();
            if (0L == date) {
                throw new IOException("No Date header in the response of " + url);
            }
            // The header has whole seconds only, so the local time is kept if it is within the second which the header tells.
            long localTime = requestedAt + (answeredAt - requestedAt) / 2L;
            long serverTime = Math.max(date, Math.min(localTime, date + 999L));
            return serverTime + System.currentTimeMillis() - localTime;
        } finally {
            connection.disconnect();
        }
    }
}
