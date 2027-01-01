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

import io.netty.handler.codec.http.HttpHeaderValues;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RequestBodyDeserializerFactoryTest {
    
    @Test
    void assertGetJsonDefaultDeserializer() {
        RequestBodyDeserializer deserializer = RequestBodyDeserializerFactory.getRequestBodyDeserializer(HttpHeaderValues.APPLICATION_JSON.toString());
        assertNotNull(deserializer);
    }
    
    @Test
    void assertDeserializerNotFound() {
        assertThrows(RequestBodyDeserializerNotFoundException.class, () -> RequestBodyDeserializerFactory.getRequestBodyDeserializer("Unknown"));
    }
    
    @Test
    void assertGetDeserializerIgnoringCase() {
        assertThat(RequestBodyDeserializerFactory.getRequestBodyDeserializer("Application/JSON"),
                is(RequestBodyDeserializerFactory.getRequestBodyDeserializer("application/json")));
    }
    
    @Test
    void assertUnknownMimeTypeIsNotCached() throws ReflectiveOperationException {
        Field field = RequestBodyDeserializerFactory.class.getDeclaredField("REQUEST_BODY_DESERIALIZERS");
        field.setAccessible(true);
        Map<?, ?> cache = (Map<?, ?>) field.get(null);
        assertThrows(RequestBodyDeserializerNotFoundException.class, () -> RequestBodyDeserializerFactory.getRequestBodyDeserializer("application/x-unknown"));
        assertFalse(cache.containsKey("application/x-unknown"));
    }
}
