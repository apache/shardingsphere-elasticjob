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

package org.apache.shardingsphere.elasticjob.spring.core.scanner;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;

/**
 * Job configuration customizer.
 *
 * <p>
 * Beans of this type in the Spring container customize the job configuration generated from {@code @ElasticJobConfiguration}
 * of every job registered by {@link ElasticJobScan} or by the {@code <elasticjob:job-scanner>} tag of the Spring Namespace.
 * They are applied in the order of {@link org.springframework.core.Ordered} or {@link org.springframework.core.annotation.Order}.
 * An annotation can only create extra configurations without access to Spring beans,
 * so a customizer is the place to add the ones that need Spring beans, such as the tracing configuration.
 * </p>
 */
public interface JobConfigurationCustomizer {
    
    /**
     * Customize job configuration.
     *
     * <p>
     * The job configuration is generated for each job, so it is safe to modify it.
     * Add extra configurations to the collection returned by {@code getExtraConfigurations()}.
     * </p>
     *
     * @param jobConfig job configuration generated from the annotation of the job
     */
    void customize(JobConfiguration jobConfig);
}
