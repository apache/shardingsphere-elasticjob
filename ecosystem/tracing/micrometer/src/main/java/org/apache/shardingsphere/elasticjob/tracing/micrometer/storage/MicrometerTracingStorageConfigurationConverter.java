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

package org.apache.shardingsphere.elasticjob.tracing.micrometer.storage;

import io.micrometer.core.instrument.MeterRegistry;
import org.apache.shardingsphere.elasticjob.spi.tracing.storage.TracingStorageConfiguration;
import org.apache.shardingsphere.elasticjob.spi.tracing.storage.TracingStorageConfigurationConverter;
import org.apache.shardingsphere.elasticjob.tracing.micrometer.config.MicrometerTracingStorageConfiguration;

/**
 * Micrometer tracing storage configuration converter.
 */
public final class MicrometerTracingStorageConfigurationConverter implements TracingStorageConfigurationConverter<MeterRegistry> {
    
    @Override
    public TracingStorageConfiguration<MeterRegistry> toConfiguration(final MeterRegistry meterRegistry) {
        return new MicrometerTracingStorageConfiguration(meterRegistry);
    }
    
    @Override
    public Class<MeterRegistry> storageType() {
        return MeterRegistry.class;
    }
}
