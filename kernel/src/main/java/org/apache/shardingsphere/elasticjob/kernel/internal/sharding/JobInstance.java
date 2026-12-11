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

package org.apache.shardingsphere.elasticjob.kernel.internal.sharding;

import com.google.common.base.Splitter;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import org.apache.shardingsphere.elasticjob.kernel.infra.env.EnvironmentUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.env.IpUtils;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Job instance.
 * 
 * <p>The job instance ID is composed of the server IP and an instance suffix, separated by {@link #DELIMITER}.
 * The instance suffix is composed of the process ID and a random part generated once per JVM,
 * so that the processes which share the same IP and process ID, such as containers on different hosts, still have different job instance IDs.</p>
 */
@AllArgsConstructor
@Getter
@Setter
@EqualsAndHashCode(of = "jobInstanceId")
public final class JobInstance {
    
    public static final String DELIMITER = "@-@";
    
    public static final String INSTANCE_LABELS = "elasticjob.instance.labels";
    
    public static final String INSTANCE_LABELS_ENV = "ELASTICJOB_INSTANCE_LABELS";
    
    private static final String LABEL_DELIMITER = ",";
    
    private static volatile String localInstanceSuffix;
    
    private String jobInstanceId;
    
    private String labels;
    
    private String serverIp;
    
    /**
     * Construct job instance with the default ID of the local JVM process.
     * 
     * <p>Labels are not loaded here, because this constructor is also used to unmarshal job instances of other processes from YAML,
     * and a missing labels entry in YAML would be filled with the local labels. Use {@link #createLocalInstance()} for the local job instance.</p>
     */
    public JobInstance() {
        this(IpUtils.getIp() + DELIMITER + getLocalInstanceSuffix());
    }
    
    public JobInstance(final String jobInstanceId) {
        this(jobInstanceId, null);
    }
    
    public JobInstance(final String jobInstanceId, final String labels) {
        this(jobInstanceId, labels, IpUtils.getIp());
    }
    
    /**
     * Create job instance of the local JVM process.
     * 
     * <p>The labels are loaded from system property {@code elasticjob.instance.labels} or environment variable {@code ELASTICJOB_INSTANCE_LABELS},
     * which are separated by comma.</p>
     *
     * @return job instance of the local JVM process
     */
    public static JobInstance createLocalInstance() {
        JobInstance result = new JobInstance();
        result.setLabels(loadLocalLabels());
        return result;
    }
    
    private static String getLocalInstanceSuffix() {
        if (null == localInstanceSuffix) {
            synchronized (JobInstance.class) {
                if (null == localInstanceSuffix) {
                    localInstanceSuffix = ManagementFactory.getRuntimeMXBean().getName().split("@")[0] + "-" + UUID.randomUUID().toString().substring(0, 8);
                }
            }
        }
        return localInstanceSuffix;
    }
    
    private static String loadLocalLabels() {
        Optional<String> configuredLabels = EnvironmentUtils.findSetting(INSTANCE_LABELS, INSTANCE_LABELS_ENV);
        if (!configuredLabels.isPresent()) {
            return null;
        }
        List<String> result = Splitter.on(LABEL_DELIMITER).trimResults().omitEmptyStrings().splitToList(configuredLabels.get());
        return result.isEmpty() ? null : String.join(LABEL_DELIMITER, result);
    }
    
    /**
     * Parse server IP from job instance ID.
     *
     * <p>
     * The server IP is the part of job instance ID before the first delimiter.
     * </p>
     *
     * @param jobInstanceId job instance ID
     * @return server IP, empty if job instance ID does not contain the delimiter
     */
    public static Optional<String> parseServerIp(final String jobInstanceId) {
        int delimiterIndex = jobInstanceId.indexOf(DELIMITER);
        return delimiterIndex < 0 ? Optional.empty() : Optional.of(jobInstanceId.substring(0, delimiterIndex));
    }
}
