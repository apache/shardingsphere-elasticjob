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

import com.google.common.base.CharMatcher;
import com.google.common.base.Splitter;
import lombok.AccessLevel;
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
    
    private static final CharMatcher LABEL_WHITESPACE = CharMatcher.whitespace();
    
    private static final Splitter LABEL_SPLITTER = Splitter.on(LABEL_DELIMITER).trimResults(LABEL_WHITESPACE).omitEmptyStrings();
    
    private static volatile String localInstanceSuffix;
    
    // Tells the registrations of this JVM apart, which have the same job instance ID. It is not a property of the job instance, so it is not marshalled.
    @Getter(AccessLevel.NONE)
    private final transient String registration = UUID.randomUUID().toString();
    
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
     * Get the ID which tells this object apart from the other job instances of this JVM.
     *
     * @return registration ID
     */
    public String registrationId() {
        return registration;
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
        List<String> result = LABEL_SPLITTER.splitToList(configuredLabels.get());
        return result.isEmpty() ? null : String.join(LABEL_DELIMITER, result);
    }
    
    /**
     * Normalize a label, so that the labels of the job instances and the label of a job are compared in the same way.
     * 
     * <p>The whitespace around the label is removed, which includes the non-breaking spaces.</p>
     *
     * @param label label, which may be null
     * @return label without the whitespace around it, which is empty for a null or blank label
     */
    public static String normalizeLabel(final String label) {
        return null == label ? "" : LABEL_WHITESPACE.trimFrom(label);
    }
    
    /**
     * Judge whether a label is blank, that is it is null, empty or consists of whitespace only.
     * 
     * <p>A job with a blank label has no label.</p>
     *
     * @param label label, which may be null
     * @return whether the label is blank
     */
    public static boolean isBlankLabel(final String label) {
        return normalizeLabel(label).isEmpty();
    }
    
    /**
     * Judge whether the job instance has the label.
     * 
     * <p>The label must be equal to one of the labels of the job instance, which are separated by comma.
     * The comparison is case-sensitive, and the whitespace around the labels, including non-breaking spaces, is ignored.</p>
     *
     * @param label label to find
     * @return whether the job instance has the label, which is always false for a blank label
     */
    public boolean hasLabel(final String label) {
        return null != labels && LABEL_SPLITTER.splitToList(labels).contains(normalizeLabel(label));
    }
    
    /**
     * Judge whether the job instance can run the job which has the label.
     * 
     * <p>A job without a label runs on every job instance, while a job with a label only runs on the job instances which have the label.</p>
     *
     * @param jobLabel label of the job
     * @return whether the job instance can run the job
     */
    public boolean isEligibleFor(final String jobLabel) {
        return isBlankLabel(jobLabel) || hasLabel(jobLabel);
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
