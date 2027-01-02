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

package org.apache.shardingsphere.elasticjob.kernel.infra.env;

import com.google.common.net.InetAddresses;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.infra.exception.ElasticJobPreconditions;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.Enumeration;
import java.util.LinkedList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * IP address utility.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class IpUtils {
    
    /**
     * Regular expression of IPv4 address.
     */
    public static final String IP_REGEX = "((\\d|[1-9]\\d|1\\d{2}|2[0-4]\\d|25[0-5])(\\.(1\\d{2}|2[0-4]\\d|25[0-5]|[1-9]\\d|\\d)){3})";
    
    public static final String PREFERRED_NETWORK_INTERFACE = "elasticjob.preferred.network.interface";
    
    public static final String PREFERRED_NETWORK_IP = "elasticjob.preferred.network.ip";
    
    public static final String PREFERRED_NETWORK_IPV6 = "elasticjob.preferred.network.ipv6";
    
    public static final String INSTANCE_IP = "elasticjob.instance.ip";
    
    public static final String INSTANCE_IP_ENV = "ELASTICJOB_INSTANCE_IP";
    
    private static volatile String cachedIpAddress;
    
    private static volatile String cachedHostName;
    
    /**
     * Get IP address for localhost.
     * 
     * <p>The IPv4 or IPv6 address set by system property {@code elasticjob.instance.ip} or environment variable {@code ELASTICJOB_INSTANCE_IP} is used if present,
     * it does not need to belong to a local network interface. Otherwise, the IP address is detected from the local network interfaces.</p>
     * 
     * <p>An IPv4 address is detected first, and an IPv6 address is detected if there is no available IPv4 address.
     * If system property {@code elasticjob.preferred.network.ipv6} is {@code true}, an IPv6 address is detected first instead.
     * Loopback, link-local and multicast IPv6 addresses are never detected.
     * A link-local IPv4 address is detected only if there is no other available address.</p>
     * 
     * <p>An IPv6 address is returned in the canonical compressed form without zone ID, such as {@code 2001:db8::1},
     * so that the same address always has the same text.</p>
     * 
     * @return IP address for localhost
     * @throws HostException if the configured IP address is invalid, or no available IP address is detected
     */
    public static String getIp() {
        if (null != cachedIpAddress) {
            return cachedIpAddress;
        }
        Optional<String> instanceIp = EnvironmentUtils.findSetting(INSTANCE_IP, INSTANCE_IP_ENV);
        if (instanceIp.isPresent()) {
            cachedIpAddress = checkInstanceIp(instanceIp.get());
            return cachedIpAddress;
        }
        boolean preferIpv6 = Boolean.getBoolean(PREFERRED_NETWORK_IPV6);
        Optional<String> result = findIp(preferIpv6, false);
        if (!result.isPresent()) {
            result = findIp(!preferIpv6, false);
        }
        if (!result.isPresent()) {
            // A link-local IPv4 address, which a host gets without DHCP, is the last resort.
            result = findIp(false, true);
        }
        cachedIpAddress = result.orElseThrow(() -> new HostException(String.format(
                "No available IP address found on the network interfaces. Specify it by system property `%s` or environment variable `%s`.", INSTANCE_IP, INSTANCE_IP_ENV)));
        return cachedIpAddress;
    }
    
    /**
     * Convert an IP address given by a caller to the text in which servers are stored.
     *
     * @param ip IP address, which may be {@code null}
     * @return canonical compressed form without zone ID and brackets of an IPv6 address, anything else unchanged
     */
    public static String toCanonicalIp(final String ip) {
        if (null == ip || !ip.contains(":")) {
            return ip;
        }
        // Servers are stored without zone ID, and the zone ID of a caller may not name a network interface of this host. Brackets are taken from URLs.
        String address = removeZoneId(ip.startsWith("[") && ip.endsWith("]") ? ip.substring(1, ip.length() - 1) : ip);
        return InetAddresses.isInetAddress(address) ? InetAddresses.toAddrString(InetAddresses.forString(address)) : ip;
    }
    
    private static String checkInstanceIp(final String instanceIp) {
        ElasticJobPreconditions.checkState(InetAddresses.isInetAddress(instanceIp) && !instanceIp.contains("%"), () -> new HostException(String.format(
                "Invalid IP address `%s` set by system property `%s` or environment variable `%s`. It must be an IPv4 address or an IPv6 address without zone ID.",
                instanceIp, INSTANCE_IP, INSTANCE_IP_ENV)));
        return InetAddresses.toAddrString(InetAddresses.forString(instanceIp));
    }
    
    private static Optional<String> findIp(final boolean ipv6, final boolean linkLocalAllowed) {
        NetworkInterface networkInterface = findNetworkInterface(ipv6, linkLocalAllowed);
        if (null == networkInterface) {
            return Optional.empty();
        }
        Enumeration<InetAddress> ipAddresses = networkInterface.getInetAddresses();
        while (ipAddresses.hasMoreElements()) {
            InetAddress ipAddress = ipAddresses.nextElement();
            if (isValidAddress(ipAddress, ipv6, linkLocalAllowed) && isPreferredAddress(ipAddress)) {
                return Optional.of(getAddressText(ipAddress));
            }
        }
        return Optional.empty();
    }
    
    private static NetworkInterface findNetworkInterface(final boolean ipv6, final boolean linkLocalAllowed) {
        Enumeration<NetworkInterface> interfaces;
        try {
            interfaces = NetworkInterface.getNetworkInterfaces();
        } catch (final SocketException ex) {
            throw new HostException(ex);
        }
        List<NetworkInterface> validNetworkInterfaces = new LinkedList<>();
        while (interfaces.hasMoreElements()) {
            NetworkInterface networkInterface = interfaces.nextElement();
            if (ignoreNetworkInterface(networkInterface)) {
                continue;
            }
            validNetworkInterfaces.add(networkInterface);
        }
        NetworkInterface result = null;
        for (NetworkInterface each : validNetworkInterfaces) {
            if (isPreferredNetworkInterface(each)) {
                result = each;
                break;
            }
        }
        if (null == result) {
            result = getFirstNetworkInterface(validNetworkInterfaces, ipv6, linkLocalAllowed);
        }
        return result;
    }
    
    private static NetworkInterface getFirstNetworkInterface(final List<NetworkInterface> validNetworkInterfaces, final boolean ipv6, final boolean linkLocalAllowed) {
        NetworkInterface result = null;
        for (NetworkInterface each : validNetworkInterfaces) {
            Enumeration<InetAddress> addresses = each.getInetAddresses();
            while (addresses.hasMoreElements()) {
                InetAddress inetAddress = addresses.nextElement();
                if (isValidAddress(inetAddress, ipv6, linkLocalAllowed) && isPreferredAddress(inetAddress)) {
                    result = each;
                    break;
                }
            }
        }
        if (null == result && !validNetworkInterfaces.isEmpty()) {
            result = validNetworkInterfaces.get(0);
        }
        return result;
    }
    
    private static boolean isPreferredNetworkInterface(final NetworkInterface networkInterface) {
        String preferredNetworkInterface = System.getProperty(PREFERRED_NETWORK_INTERFACE);
        return Objects.equals(networkInterface.getDisplayName(), preferredNetworkInterface);
    }
    
    private static boolean ignoreNetworkInterface(final NetworkInterface networkInterface) {
        try {
            return null == networkInterface
                    || networkInterface.isLoopback()
                    || networkInterface.isVirtual()
                    || !networkInterface.isUp();
        } catch (final SocketException ex) {
            return true;
        }
    }
    
    private static boolean isPreferredAddress(final InetAddress inetAddress) {
        String preferredNetworkIp = System.getProperty(PREFERRED_NETWORK_IP);
        if (null == preferredNetworkIp) {
            return true;
        }
        String hostAddress = getAddressText(inetAddress);
        return hostAddress.startsWith(preferredNetworkIp) || hostAddress.matches(preferredNetworkIp);
    }
    
    private static boolean isValidAddress(final InetAddress inetAddress, final boolean ipv6, final boolean linkLocalAllowed) {
        return ipv6 == isIp6Address(inetAddress) && !inetAddress.isLoopbackAddress() && !inetAddress.isAnyLocalAddress()
                && (linkLocalAllowed || !inetAddress.isLinkLocalAddress()) && !(ipv6 && inetAddress.isMulticastAddress());
    }
    
    private static boolean isIp6Address(final InetAddress ipAddress) {
        return ipAddress instanceof Inet6Address;
    }
    
    private static String getAddressText(final InetAddress inetAddress) {
        String result = inetAddress.getHostAddress();
        if (!isIp6Address(inetAddress)) {
            return result;
        }
        return InetAddresses.toAddrString(InetAddresses.forString(removeZoneId(result)));
    }
    
    private static String removeZoneId(final String ip) {
        int zoneIdIndex = ip.indexOf('%');
        return -1 == zoneIdIndex ? ip : ip.substring(0, zoneIdIndex);
    }
    
    /**
     * Get host name for localhost.
     * 
     * @return host name for localhost
     */
    public static String getHostName() {
        if (null != cachedHostName) {
            return cachedHostName;
        }
        try {
            cachedHostName = InetAddress.getLocalHost().getHostName();
        } catch (final UnknownHostException ex) {
            cachedHostName = "unknown";
        }
        return cachedHostName;
    }
}
