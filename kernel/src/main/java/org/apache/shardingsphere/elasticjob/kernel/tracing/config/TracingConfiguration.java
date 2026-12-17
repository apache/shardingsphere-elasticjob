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

package org.apache.shardingsphere.elasticjob.kernel.tracing.config;

import lombok.Getter;
import org.apache.shardingsphere.elasticjob.api.JobExtraConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.storage.TracingStorageConverterFactory;
import org.apache.shardingsphere.elasticjob.spi.tracing.storage.TracingStorageConfiguration;
import org.apache.shardingsphere.infra.spi.exception.ServiceProviderNotFoundException;

/**
 * Tracing configuration.
 *
 * @param <T> type of tracing storage
 */
@Getter
public final class TracingConfiguration<T> implements JobExtraConfiguration {
    
    private final String type;
    
    private TracingStorageConfiguration<T> tracingStorageConfiguration;
    
    public TracingConfiguration(final String type, final TracingStorageConfiguration<T> tracingStorageConfiguration) {
        this.type = type;
        this.tracingStorageConfiguration = tracingStorageConfiguration;
    }
    
    private TracingConfiguration(final String type) {
        this.type = type;
    }
    
    /**
     * Create tracing configuration from storage.
     *
     * @param type tracing type
     * @param storage tracing storage
     */
    @SuppressWarnings("unchecked")
    public TracingConfiguration(final String type, final T storage) {
        this.type = type;
        if (null == storage) {
            tracingStorageConfiguration = null;
        } else {
            tracingStorageConfiguration = TracingStorageConverterFactory.findConverter((Class<T>) storage.getClass())
                    .orElseThrow(() -> new ServiceProviderNotFoundException(storage.getClass(), storage.getClass().getSimpleName())).toConfiguration(storage);
        }
    }
    
    /**
     * Create tracing configuration from an already converted local storage configuration.
     *
     * @param type tracing type
     * @param tracingStorageConfiguration tracing storage configuration
     * @param <T> storage type
     * @return tracing configuration
     */
    public static <T> TracingConfiguration<T> fromStorageConfiguration(final String type,
                                                                       final TracingStorageConfiguration<T> tracingStorageConfiguration) {
        return new TracingConfiguration<>(type, tracingStorageConfiguration);
    }
}
