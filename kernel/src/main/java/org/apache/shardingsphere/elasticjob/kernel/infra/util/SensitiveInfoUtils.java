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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
