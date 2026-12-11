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
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Vector;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class IpUtilsTest {
    
    private Object originalCachedIpAddress;
    
    @BeforeEach
    void setUp() {
        originalCachedIpAddress = ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedIpAddress");
    }
    
    @AfterEach
    void tearDown() {
        System.clearProperty(IpUtils.INSTANCE_IP);
        System.clearProperty(IpUtils.PREFERRED_NETWORK_IP);
        System.clearProperty(IpUtils.PREFERRED_NETWORK_IPV6);
        System.clearProperty(IpUtils.PREFERRED_NETWORK_INTERFACE);
        EnvironmentUtils.setEnvironmentVariableReader(System::getenv);
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", originalCachedIpAddress);
    }
    
    @Test
    void assertGetIp() {
        assertNotNull(IpUtils.getIp());
    }
    
    @Test
    void assertGetIpWithInstanceIpSystemProperty() {
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", null);
        System.setProperty(IpUtils.INSTANCE_IP, " 192.0.2.10 ");
        EnvironmentUtils.setEnvironmentVariableReader(name -> IpUtils.INSTANCE_IP_ENV.equals(name) ? "198.51.100.20" : null);
        assertThat(IpUtils.getIp(), is("192.0.2.10"));
        assertThat(ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedIpAddress"), is("192.0.2.10"));
    }
    
    @Test
    void assertGetIpWithInstanceIpEnvironmentVariable() {
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", null);
        EnvironmentUtils.setEnvironmentVariableReader(name -> IpUtils.INSTANCE_IP_ENV.equals(name) ? "198.51.100.20" : null);
        assertThat(IpUtils.getIp(), is("198.51.100.20"));
        assertThat(ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedIpAddress"), is("198.51.100.20"));
    }
    
    @ParameterizedTest
    @ValueSource(strings = {"256.0.0.1", "192.0.2", "192.0.2.1.1", "01.0.2.1", "192.0.2.1/24", "localhost", "example.com", "2001:db8::g", "2001:db8:::1", "1:2:3:4:5:6:7:8:9", "2001:db8::1/64",
            "[2001:db8::1]", "fe80::1%eth0", "2001:db8::1%1", "2001:db8::1%"})
    void assertGetIpWithInvalidInstanceIp(final String instanceIp) {
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", null);
        System.setProperty(IpUtils.INSTANCE_IP, instanceIp);
        HostException actual = assertThrows(HostException.class, IpUtils::getIp);
        assertThat(actual.getMessage(), containsString(instanceIp));
        assertThat(actual.getMessage(), containsString(IpUtils.INSTANCE_IP));
        assertThat(actual.getMessage(), containsString(IpUtils.INSTANCE_IP_ENV));
        assertThat(actual.getMessage(), containsString("IPv4 address or an IPv6 address"));
        assertNull(ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedIpAddress"));
    }
    
    @ParameterizedTest
    @CsvSource({"2001:db8::1, 2001:db8::1", "2001:DB8::1, 2001:db8::1", "2001:0db8:0000:0000:0000:0000:0000:0001, 2001:db8::1", "2001:db8:0:0:1:0:0:1, 2001:db8::1:0:0:1",
            "FD00:0:0:0:0:0:0:0, fd00::", "0:0:0:0:0:0:0:1, ::1", "fe80::1, fe80::1", "::ffff:192.0.2.10, 192.0.2.10", "64:ff9b::192.0.2.1, 64:ff9b::c000:201"})
    void assertGetIpWithIpv6InstanceIp(final String instanceIp, final String expected) {
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", null);
        System.setProperty(IpUtils.INSTANCE_IP, " " + instanceIp + " ");
        assertThat(IpUtils.getIp(), is(expected));
        assertThat(ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedIpAddress"), is(expected));
    }
    
    @Test
    void assertGetIpWithIpv6InstanceIpEnvironmentVariable() {
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", null);
        EnvironmentUtils.setEnvironmentVariableReader(name -> IpUtils.INSTANCE_IP_ENV.equals(name) ? "2001:DB8:0:0:0:0:0:10" : null);
        assertThat(IpUtils.getIp(), is("2001:db8::10"));
    }
    
    @Test
    void assertGetIpPreferIpv4ByDefault() throws IOException {
        InetAddress ipv6Address = mockIp6Address("2001:db8:0:0:0:0:0:1");
        InetAddress ipv4Address = mockIp4Address("192.0.2.10");
        assertThat(detectIp(mockNetworkInterface("eth0", ipv6Address, ipv4Address)), is("192.0.2.10"));
    }
    
    @Test
    void assertGetIpPreferIpv4FromAnotherNetworkInterface() throws IOException {
        NetworkInterface ipv4NetworkInterface = mockNetworkInterface("eth0", mockIp4Address("192.0.2.10"));
        NetworkInterface ipv6NetworkInterface = mockNetworkInterface("eth1", mockIp6Address("2001:db8:0:0:0:0:0:1"));
        assertThat(detectIp(ipv4NetworkInterface, ipv6NetworkInterface), is("192.0.2.10"));
        assertThat(detectIp(ipv6NetworkInterface, ipv4NetworkInterface), is("192.0.2.10"));
    }
    
    @Test
    void assertGetIpPreferIpv6WithOptIn() throws IOException {
        System.setProperty(IpUtils.PREFERRED_NETWORK_IPV6, "true");
        InetAddress ipv4Address = mockIp4Address("192.0.2.10");
        InetAddress ipv6Address = mockIp6Address("2001:db8:0:0:0:0:0:1");
        assertThat(detectIp(mockNetworkInterface("eth0", ipv4Address, ipv6Address)), is("2001:db8::1"));
        assertThat(detectIp(mockNetworkInterface("eth0", ipv4Address), mockNetworkInterface("eth1", ipv6Address)), is("2001:db8::1"));
    }
    
    @Test
    void assertGetIpPreferIpv4WithOptInDisabled() throws IOException {
        System.setProperty(IpUtils.PREFERRED_NETWORK_IPV6, "false");
        assertThat(detectIp(mockNetworkInterface("eth0", mockIp6Address("2001:db8:0:0:0:0:0:1"), mockIp4Address("192.0.2.10"))), is("192.0.2.10"));
    }
    
    @Test
    void assertGetIpFallbackToIpv4WithOptInButWithoutIpv6() throws IOException {
        System.setProperty(IpUtils.PREFERRED_NETWORK_IPV6, "true");
        assertThat(detectIp(mockNetworkInterface("eth0", mockIp4Address("192.0.2.10"))), is("192.0.2.10"));
    }
    
    @Test
    void assertGetIpFallbackToIpv6WithoutIpv4() throws IOException {
        assertThat(detectIp(mockNetworkInterface("eth0", mockIp6Address("2001:db8:0:0:0:0:0:1"))), is("2001:db8::1"));
        assertThat(ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedIpAddress"), is("2001:db8::1"));
    }
    
    @Test
    void assertGetIpFallbackToIpv6WhenIpv4IsNotReachable() throws IOException {
        InetAddress ipv4Address = mockIp4Address("192.0.2.10");
        when(ipv4Address.isReachable(100)).thenReturn(false);
        assertThat(detectIp(mockNetworkInterface("eth0", ipv4Address, mockIp6Address("2001:db8:0:0:0:0:0:1"))), is("2001:db8::1"));
    }
    
    @Test
    void assertGetIpPreferIpv6OverLinkLocalIpv4() throws IOException {
        InetAddress linkLocalAddress = mockLinkLocalIp4Address();
        InetAddress ipv6Address = mockIp6Address("2001:db8:0:0:0:0:0:1");
        assertThat(detectIp(mockNetworkInterface("eth0", linkLocalAddress, ipv6Address)), is("2001:db8::1"));
        assertThat(detectIp(mockNetworkInterface("eth0", linkLocalAddress), mockNetworkInterface("eth1", ipv6Address)), is("2001:db8::1"));
    }
    
    @Test
    void assertGetIpPreferRoutableIpv4OverLinkLocalIpv4() throws IOException {
        InetAddress linkLocalAddress = mockLinkLocalIp4Address();
        InetAddress ipv4Address = mockIp4Address("192.0.2.10");
        assertThat(detectIp(mockNetworkInterface("eth0", ipv4Address), mockNetworkInterface("eth1", linkLocalAddress)), is("192.0.2.10"));
        assertThat(detectIp(mockNetworkInterface("eth0", linkLocalAddress, ipv4Address)), is("192.0.2.10"));
    }
    
    @Test
    void assertGetIpFallbackToLinkLocalIpv4WithoutOtherAddress() throws IOException {
        InetAddress linkLocalAddress = mockLinkLocalIp4Address();
        assertThat(detectIp(mockNetworkInterface("eth0", linkLocalAddress)), is("169.254.10.20"));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IPV6, "true");
        assertThat(detectIp(mockNetworkInterface("eth0", linkLocalAddress)), is("169.254.10.20"));
    }
    
    @Test
    void assertGetIpWithUniqueLocalIpv6Address() throws IOException {
        assertThat(detectIp(mockNetworkInterface("eth0", mockIp6Address("fd12:3456:789a:0:0:0:0:1"))), is("fd12:3456:789a::1"));
    }
    
    @ParameterizedTest
    @CsvSource({"fe80:0:0:0:0:0:0:1%eth0, isLinkLocalAddress", "0:0:0:0:0:0:0:1, isLoopbackAddress", "0:0:0:0:0:0:0:0, isAnyLocalAddress", "ff02:0:0:0:0:0:0:1%eth0, isMulticastAddress"})
    void assertGetIpIgnoreUnusableIpv6Address(final String hostAddress, final String unusableType) throws IOException {
        InetAddress unusableAddress = mockIp6Address(hostAddress);
        mockUnusableAddress(unusableAddress, unusableType);
        NetworkInterface networkInterface = mockNetworkInterface("eth0", unusableAddress, mockIp6Address("2001:db8:0:0:0:0:0:2"));
        assertThat(detectIp(networkInterface), is("2001:db8::2"));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IPV6, "true");
        assertThat(detectIp(networkInterface), is("2001:db8::2"));
        HostException actual = assertThrows(HostException.class, () -> detectIp(mockNetworkInterface("eth0", unusableAddress)));
        assertThat(actual.getMessage(), is("ip is null"));
        assertNull(ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedIpAddress"));
    }
    
    @Test
    void assertGetIpIgnoreUnreachableIpv6Address() throws IOException {
        InetAddress unreachableAddress = mockIp6Address("2001:db8:0:0:0:0:0:1");
        when(unreachableAddress.isReachable(100)).thenReturn(false);
        assertThat(detectIp(mockNetworkInterface("eth0", unreachableAddress, mockIp6Address("2001:db8:0:0:0:0:0:2"))), is("2001:db8::2"));
        assertThrows(HostException.class, () -> detectIp(mockNetworkInterface("eth0", unreachableAddress)));
    }
    
    @Test
    void assertGetIpWithoutAvailableAddress() throws IOException {
        InetAddress loopbackAddress = mockIp4Address("127.0.0.1");
        when(loopbackAddress.isLoopbackAddress()).thenReturn(true);
        HostException actual = assertThrows(HostException.class, () -> detectIp(mockNetworkInterface("lo0", loopbackAddress)));
        assertThat(actual.getMessage(), is("ip is null"));
        assertThrows(HostException.class, () -> detectIp());
        assertNull(ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedIpAddress"));
    }
    
    @ParameterizedTest
    @CsvSource({"2001:db8:0:0:0:0:0:1%eth0, 2001:db8::1", "2001:db8:0:0:0:0:0:1%3, 2001:db8::1", "2001:DB8:0:0:1:0:0:1, 2001:db8::1:0:0:1", "FD00:0:0:0:0:0:0:0, fd00::",
            "2001:0:0:1:0:0:0:1, 2001:0:0:1::1"})
    void assertGetIpWithCanonicalIpv6Text(final String hostAddress, final String expected) throws IOException {
        assertThat(detectIp(mockNetworkInterface("eth0", mockIp6Address(hostAddress))), is(expected));
    }
    
    @Test
    void assertGetIpWithPreferredNetworkIpOnIpv6() throws IOException {
        NetworkInterface networkInterface = mockNetworkInterface("eth0", mockIp6Address("2001:db8:0:0:0:0:0:1"), mockIp6Address("fd00:0:0:0:0:0:0:1"), mockIp4Address("192.0.2.10"));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "fd00:");
        assertThat(detectIp(networkInterface), is("fd00::1"));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "2001:db8:.*");
        assertThat(detectIp(networkInterface), is("2001:db8::1"));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IPV6, "true");
        assertThat(detectIp(networkInterface), is("2001:db8::1"));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "192.0.2.");
        assertThat(detectIp(networkInterface), is("192.0.2.10"));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "198.51.100.");
        assertThrows(HostException.class, () -> detectIp(networkInterface));
    }
    
    @Test
    void assertGetIpWithPreferredNetworkInterfaceOnIpv6() throws IOException {
        NetworkInterface networkInterface1 = mockNetworkInterface("eth0", mockIp6Address("2001:db8:0:0:0:0:0:1"));
        NetworkInterface networkInterface2 = mockNetworkInterface("eth1", mockIp6Address("2001:db8:0:0:0:0:0:2"));
        assertThat(detectIp(networkInterface1, networkInterface2), is("2001:db8::2"));
        System.setProperty(IpUtils.PREFERRED_NETWORK_INTERFACE, "eth0");
        assertThat(detectIp(networkInterface1, networkInterface2), is("2001:db8::1"));
    }
    
    @Test
    void assertPreferredNetworkAddressWithIpv6() throws ReflectiveOperationException {
        Method declaredMethod = IpUtils.class.getDeclaredMethod("isPreferredAddress", InetAddress.class);
        declaredMethod.setAccessible(true);
        InetAddress inetAddress = mock(Inet6Address.class);
        when(inetAddress.getHostAddress()).thenReturn("2001:db8:0:0:0:0:0:1%eth0");
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "2001:db8::1");
        assertTrue((boolean) declaredMethod.invoke("isPreferredAddress", inetAddress));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "2001:db8::");
        assertTrue((boolean) declaredMethod.invoke("isPreferredAddress", inetAddress));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "2001:db8:.*:1");
        assertTrue((boolean) declaredMethod.invoke("isPreferredAddress", inetAddress));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "2001:db8:0:");
        assertFalse((boolean) declaredMethod.invoke("isPreferredAddress", inetAddress));
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "fd00:");
        assertFalse((boolean) declaredMethod.invoke("isPreferredAddress", inetAddress));
    }
    
    @Test
    void assertGetIpWithoutInstanceIp() {
        EnvironmentUtils.setEnvironmentVariableReader(name -> null);
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", null);
        String expected = IpUtils.getIp();
        assertTrue(InetAddresses.isInetAddress(expected));
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", null);
        System.setProperty(IpUtils.INSTANCE_IP, " ");
        EnvironmentUtils.setEnvironmentVariableReader(name -> "");
        assertThat(IpUtils.getIp(), is(expected));
    }
    
    @Test
    void assertPreferredNetworkInterface() throws ReflectiveOperationException {
        System.setProperty(IpUtils.PREFERRED_NETWORK_INTERFACE, "eth0");
        Method declaredMethod = IpUtils.class.getDeclaredMethod("isPreferredNetworkInterface", NetworkInterface.class);
        declaredMethod.setAccessible(true);
        NetworkInterface mockNetworkInterface = mock(NetworkInterface.class);
        when(mockNetworkInterface.getDisplayName()).thenReturn("eth0");
        boolean result = (boolean) declaredMethod.invoke("isPreferredNetworkInterface", mockNetworkInterface);
        assertTrue(result);
        System.clearProperty(IpUtils.PREFERRED_NETWORK_INTERFACE);
    }
    
    @Test
    void assertPreferredNetworkAddress() throws ReflectiveOperationException {
        Method declaredMethod = IpUtils.class.getDeclaredMethod("isPreferredAddress", InetAddress.class);
        declaredMethod.setAccessible(true);
        InetAddress inetAddress = mock(InetAddress.class);
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "192.168");
        when(inetAddress.getHostAddress()).thenReturn("192.168.0.100");
        assertTrue((boolean) declaredMethod.invoke("isPreferredAddress", inetAddress));
        when(inetAddress.getHostAddress()).thenReturn("10.10.0.100");
        assertFalse((boolean) declaredMethod.invoke("isPreferredAddress", inetAddress));
        System.clearProperty(IpUtils.PREFERRED_NETWORK_IP);
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "10.10.*");
        when(inetAddress.getHostAddress()).thenReturn("10.10.0.100");
        assertTrue((boolean) declaredMethod.invoke("isPreferredAddress", inetAddress));
        when(inetAddress.getHostAddress()).thenReturn("10.0.0.100");
        assertFalse((boolean) declaredMethod.invoke("isPreferredAddress", inetAddress));
        System.clearProperty(IpUtils.PREFERRED_NETWORK_IP);
    }
    
    @Test
    void assertGetFirstNetworkInterface() throws IOException, ReflectiveOperationException {
        InetAddress address1 = mock(Inet4Address.class);
        when(address1.isLoopbackAddress()).thenReturn(false);
        when(address1.isAnyLocalAddress()).thenReturn(false);
        when(address1.isReachable(100)).thenReturn(true);
        when(address1.getHostAddress()).thenReturn("10.10.0.1");
        Vector<InetAddress> addresses1 = new Vector<>();
        addresses1.add(address1);
        InetAddress address2 = mock(Inet4Address.class);
        when(address2.isLoopbackAddress()).thenReturn(false);
        when(address2.isAnyLocalAddress()).thenReturn(false);
        when(address2.isReachable(100)).thenReturn(true);
        when(address2.getHostAddress()).thenReturn("192.168.99.100");
        Vector<InetAddress> addresses2 = new Vector<>();
        addresses2.add(address2);
        NetworkInterface networkInterface1 = mock(NetworkInterface.class);
        NetworkInterface networkInterface2 = mock(NetworkInterface.class);
        when(networkInterface1.getInetAddresses()).thenReturn(addresses1.elements());
        when(networkInterface2.getInetAddresses()).thenReturn(addresses2.elements());
        when(networkInterface1.getDisplayName()).thenReturn("eth1");
        when(networkInterface2.getDisplayName()).thenReturn("eth2");
        Method declaredMethod = IpUtils.class.getDeclaredMethod("getFirstNetworkInterface", List.class, boolean.class, boolean.class);
        declaredMethod.setAccessible(true);
        List<NetworkInterface> validNetworkInterfaces = Arrays.asList(networkInterface1, networkInterface2);
        assertThat(declaredMethod.invoke("getFirstNetworkInterface", validNetworkInterfaces, false, false), is(networkInterface2));
        System.setProperty(IpUtils.PREFERRED_NETWORK_INTERFACE, "eth1");
        assertThat(declaredMethod.invoke("getFirstNetworkInterface", validNetworkInterfaces, false, false), is(networkInterface1));
        System.clearProperty(IpUtils.PREFERRED_NETWORK_INTERFACE);
        System.setProperty(IpUtils.PREFERRED_NETWORK_IP, "10.10.*");
        assertThat(declaredMethod.invoke("getFirstNetworkInterface", validNetworkInterfaces, false, false), is(networkInterface1));
        System.clearProperty(IpUtils.PREFERRED_NETWORK_IP);
    }
    
    @ParameterizedTest
    @CsvSource({"2001:DB8:0:0:0:0:0:1,2001:db8::1", "2001:db8::1,2001:db8::1", "192.168.0.1,192.168.0.1", "localhost,localhost", "not:an:address,not:an:address",
            "2001:DB8:0:0:0:0:0:1%nonexistent0,2001:db8::1", "[2001:DB8::1],2001:db8::1"})
    void assertToCanonicalIp(final String ip, final String expected) {
        assertThat(IpUtils.toCanonicalIp(ip), is(expected));
    }
    
    @Test
    void assertGetHostName() {
        assertNotNull(IpUtils.getHostName());
        assertThat(ReflectionUtils.getStaticFieldValue(IpUtils.class, "cachedHostName"), is(IpUtils.getHostName()));
    }
    
    private String detectIp(final NetworkInterface... networkInterfaces) {
        ReflectionUtils.setStaticFieldValue(IpUtils.class, "cachedIpAddress", null);
        EnvironmentUtils.setEnvironmentVariableReader(name -> null);
        try (MockedStatic<NetworkInterface> mockedStatic = mockStatic(NetworkInterface.class)) {
            mockedStatic.when(NetworkInterface::getNetworkInterfaces).thenAnswer(invocation -> Collections.enumeration(Arrays.asList(networkInterfaces)));
            return IpUtils.getIp();
        }
    }
    
    private NetworkInterface mockNetworkInterface(final String displayName, final InetAddress... addresses) throws IOException {
        NetworkInterface result = mock(NetworkInterface.class);
        when(result.getDisplayName()).thenReturn(displayName);
        when(result.isUp()).thenReturn(true);
        when(result.getInetAddresses()).thenAnswer(invocation -> Collections.enumeration(Arrays.asList(addresses)));
        return result;
    }
    
    private InetAddress mockIp4Address(final String hostAddress) throws IOException {
        InetAddress result = mock(Inet4Address.class);
        when(result.getHostAddress()).thenReturn(hostAddress);
        when(result.isReachable(100)).thenReturn(true);
        return result;
    }
    
    private InetAddress mockLinkLocalIp4Address() throws IOException {
        InetAddress result = mockIp4Address("169.254.10.20");
        when(result.isLinkLocalAddress()).thenReturn(true);
        return result;
    }
    
    private InetAddress mockIp6Address(final String hostAddress) throws IOException {
        InetAddress result = mock(Inet6Address.class);
        when(result.getHostAddress()).thenReturn(hostAddress);
        when(result.isReachable(100)).thenReturn(true);
        return result;
    }
    
    private void mockUnusableAddress(final InetAddress inetAddress, final String unusableType) {
        switch (unusableType) {
            case "isLinkLocalAddress":
                when(inetAddress.isLinkLocalAddress()).thenReturn(true);
                break;
            case "isLoopbackAddress":
                when(inetAddress.isLoopbackAddress()).thenReturn(true);
                break;
            case "isAnyLocalAddress":
                when(inetAddress.isAnyLocalAddress()).thenReturn(true);
                break;
            default:
                when(inetAddress.isMulticastAddress()).thenReturn(true);
                break;
        }
    }
}
