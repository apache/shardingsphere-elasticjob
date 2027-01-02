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

package org.apache.shardingsphere.elasticjob.restful.deserializer;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.infra.exception.ElasticJobPreconditions;
import org.apache.shardingsphere.elasticjob.restful.deserializer.factory.DeserializerFactory;
import org.apache.shardingsphere.infra.spi.ShardingSphereServiceLoader;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Request body deserializer factory.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class RequestBodyDeserializerFactory {
    
    private static final Map<String, RequestBodyDeserializer> REQUEST_BODY_DESERIALIZERS = new ConcurrentHashMap<>();
    
    private static final Map<String, DeserializerFactory> DEFAULT_REQUEST_BODY_DESERIALIZER_FACTORIES = new ConcurrentHashMap<>();
    
    static {
        for (RequestBodyDeserializer deserializer : ShardingSphereServiceLoader.getServiceInstances(RequestBodyDeserializer.class)) {
            REQUEST_BODY_DESERIALIZERS.put(toLowerCase(deserializer.mimeType()), deserializer);
        }
        for (DeserializerFactory factory : ShardingSphereServiceLoader.getServiceInstances(DeserializerFactory.class)) {
            DEFAULT_REQUEST_BODY_DESERIALIZER_FACTORIES.put(toLowerCase(factory.mimeType()), factory);
        }
    }
    
    /**
     * Get deserializer for specific HTTP content type.
     *
     * <p>
     * This method will look for a deserializer instance of specific MIME type, which is case-insensitive.
     * If deserializer not found, this method would look for deserializer factory by MIME type.
     * A MIME type which has neither of them is not cached, as it is chosen by the client.
     * </p>
     *
     * <p>
     * Some default deserializer will be provided by {@link DeserializerFactory},
     * so developers can implement {@link RequestBodyDeserializer} and register it by SPI to override default deserializer.
     * </p>
     *
     * @param contentType HTTP content type
     * @return Deserializer
     */
    public static RequestBodyDeserializer getRequestBodyDeserializer(final String contentType) {
        String mimeType = toLowerCase(contentType);
        RequestBodyDeserializer result = REQUEST_BODY_DESERIALIZERS.get(mimeType);
        if (null != result) {
            return result;
        }
        DeserializerFactory factory = DEFAULT_REQUEST_BODY_DESERIALIZER_FACTORIES.get(mimeType);
        ElasticJobPreconditions.checkNotNull(factory, () -> new RequestBodyDeserializerNotFoundException(contentType));
        return REQUEST_BODY_DESERIALIZERS.computeIfAbsent(mimeType, key -> factory.createDeserializer());
    }
    
    private static String toLowerCase(final String mimeType) {
        return mimeType.toLowerCase(Locale.ROOT);
    }
}
