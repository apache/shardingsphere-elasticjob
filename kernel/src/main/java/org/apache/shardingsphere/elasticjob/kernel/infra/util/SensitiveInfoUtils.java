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

package org.apache.shardingsphere.elasticjob.kernel.infra.util;

import com.google.common.net.InetAddresses;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.kernel.infra.env.IpUtils;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Sensitive info utility.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SensitiveInfoUtils {
    
    private static final String FAKE_IP_SAMPLE = "ip";
    
    /**
     * A candidate of IPv6 address is a run of hexadecimal digits and colons which contains a colon and is not a part of a longer word,
     * so text such as `host:2181` or `12:30:45.123` is not a candidate. It may follow a key such as `ip:`, which has a character that is not a hexadecimal digit.
     * A candidate is replaced only if it is a valid IPv6 address.
     */
    private static final String IPV6_CANDIDATE_REGEX = "(?:(?<![0-9A-Za-z:.])|(?<=[G-Zg-z_][0-9A-Za-z_]{0,64}:))[0-9A-Fa-f]*+:[0-9A-Fa-f:]*+(?![0-9A-Za-z:]|\\.[0-9])";
    
    private static final Pattern IP_PATTERN = Pattern.compile(IPV6_CANDIDATE_REGEX + "|" + IpUtils.IP_REGEX);
    
    private static final String JOB_EXTRA_CONFIGURATIONS_KEY = "jobExtraConfigurations";
    
    private static final String MASK = "'******'";
    
    /**
     * Mask the user names, passwords, secrets, tokens, API keys, URLs and connection properties in the extra configurations of a job configuration, such as those of the data source of RDB tracing.
     *
     * <p>A value is masked if its key, ignoring case, contains {@code password}, {@code secret} or {@code useroverrides},
     * or ends with {@code user}, {@code users}, {@code username}, {@code token}, {@code apikey}, {@code url} or {@code properties}. Every value under such a key is masked.
     * The user overrides of c3p0 are keyed by user name, in a serialized form, and its {@code allUsers} is a list of user names.
     * Connection properties in a string, such as those of Druid and Tomcat JDBC, may contain credentials.
     * The rest of the text is left as it is. Text which cannot be parsed and mentions extra configurations is masked as a whole.</p>
     *
     * @param jobConfigYaml job configuration in YAML
     * @return job configuration with masked values
     */
    public static String maskSensitiveJobExtraConfigurations(final String jobConfigYaml) {
        if (!jobConfigYaml.contains(JOB_EXTRA_CONFIGURATIONS_KEY)) {
            return jobConfigYaml;
        }
        Set<Node> sensitiveValues = new LinkedHashSet<>();
        try {
            LoaderOptions loaderOptions = new LoaderOptions();
            // Composing creates no object of the tagged classes, so every tag can be accepted.
            loaderOptions.setTagInspector(tag -> true);
            Node root = new Yaml(loaderOptions).compose(new StringReader(jobConfigYaml));
            if (root instanceof MappingNode) {
                for (NodeTuple each : ((MappingNode) root).getValue()) {
                    if (JOB_EXTRA_CONFIGURATIONS_KEY.equals(getScalarValue(each.getKeyNode()))) {
                        findSensitiveValues(each.getValueNode(), false, new HashSet<>(), sensitiveValues);
                    }
                }
            }
        } catch (final YAMLException ignored) {
            return MASK;
        }
        return mask(jobConfigYaml, new ArrayList<>(sensitiveValues));
    }
    
    private static void findSensitiveValues(final Node node, final boolean isSensitive, final Set<Node> visited, final Set<Node> result) {
        if (isSensitive && node instanceof ScalarNode) {
            result.add(node);
            return;
        }
        // An alias is the same node as its anchor, which may even contain the alias.
        if (!visited.add(node)) {
            return;
        }
        if (node instanceof SequenceNode) {
            ((SequenceNode) node).getValue().forEach(each -> findSensitiveValues(each, isSensitive, visited, result));
        } else if (node instanceof MappingNode) {
            for (NodeTuple each : ((MappingNode) node).getValue()) {
                findSensitiveValues(each.getValueNode(), isSensitive || isSensitiveKey(getScalarValue(each.getKeyNode())), visited, result);
            }
        }
    }
    
    private static String getScalarValue(final Node node) {
        return node instanceof ScalarNode ? ((ScalarNode) node).getValue() : "";
    }
    
    private static boolean isSensitiveKey(final String key) {
        String lowerCaseKey = key.toLowerCase(Locale.ROOT);
        return lowerCaseKey.contains("password") || lowerCaseKey.contains("secret") || lowerCaseKey.contains("useroverrides")
                || lowerCaseKey.endsWith("user") || lowerCaseKey.endsWith("users") || lowerCaseKey.endsWith("username") || lowerCaseKey.endsWith("token")
                || lowerCaseKey.endsWith("apikey") || lowerCaseKey.endsWith("url") || lowerCaseKey.endsWith("properties");
    }
    
    private static String mask(final String text, final List<Node> values) {
        StringBuilder result = new StringBuilder(text);
        // Replace from the end, so that the positions of the values before stay valid. The positions of SnakeYAML count code points.
        values.sort(Comparator.<Node>comparingInt(each -> each.getStartMark().getIndex()).reversed());
        for (Node each : values) {
            int start = text.offsetByCodePoints(0, each.getStartMark().getIndex());
            int end = text.offsetByCodePoints(0, each.getEndMark().getIndex());
            // A block scalar ends after its line break.
            while (end > start && Character.isWhitespace(text.charAt(end - 1))) {
                end--;
            }
            result.replace(start, end, MASK);
        }
        return result.toString();
    }
    
    /**
     * Filter sensitive IP addresses.
     * 
     * <p>IPv4 addresses and IPv6 addresses are replaced with fake names such as {@code ip1}. The same text of an address always gets the same name.</p>
     * 
     * @param target IP addresses to be filtered
     * @return filtered IP addresses
     */
    public static List<String> filterSensitiveIps(final List<String> target) {
        final Map<String, String> fakeIpMap = new HashMap<>();
        final AtomicInteger step = new AtomicInteger();
        return target.stream().map(input -> {
            Matcher matcher = IP_PATTERN.matcher(input);
            StringBuffer result = new StringBuffer();
            while (matcher.find()) {
                String candidate = matcher.group();
                String realIp = removePunctuation(candidate);
                String replacement = InetAddresses.isInetAddress(realIp)
                        ? fakeIpMap.computeIfAbsent(realIp, key -> FAKE_IP_SAMPLE + step.incrementAndGet()) + candidate.substring(realIp.length())
                        : candidate;
                matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
            }
            matcher.appendTail(result);
            return result.toString();
        }).collect(Collectors.toList());
    }
    
    private static String removePunctuation(final String candidate) {
        // A colon may follow an address, such as `2001:db8::1: connection refused`.
        return candidate.endsWith(":") && !InetAddresses.isInetAddress(candidate) ? candidate.substring(0, candidate.length() - 1) : candidate;
    }
}
