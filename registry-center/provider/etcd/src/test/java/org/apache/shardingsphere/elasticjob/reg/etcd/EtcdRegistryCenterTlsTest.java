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

package org.apache.shardingsphere.elasticjob.reg.etcd;

import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test of the TLS connection of {@link EtcdRegistryCenter} against a real etcd.
 */
@EnabledIf("isLinuxContainerAvailable")
class EtcdRegistryCenterTlsTest {
    
    private static final char[] PASSWORD = "changeit".toCharArray();
    
    private static final String[] TRUST_STORE_PROPERTIES = {"javax.net.ssl.trustStore", "javax.net.ssl.trustStorePassword", "javax.net.ssl.trustStoreType"};
    
    private static final Map<String, String> ORIGINAL_PROPERTIES = new HashMap<>();
    
    @TempDir
    private static Path directory;
    
    private static GenericContainer<?> tlsEtcd;
    
    private static GenericContainer<?> plainEtcd;
    
    private final List<EtcdRegistryCenter> registryCenters = new ArrayList<>();
    
    static boolean isLinuxContainerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable() && "linux".equalsIgnoreCase(DockerClientFactory.instance().getInfo().getOsType());
    }
    
    @BeforeAll
    static void startEtcd() throws IOException, InterruptedException, GeneralSecurityException {
        KeyStore keyStore = generateKeyStore();
        Certificate certificate = keyStore.getCertificate("etcd");
        trust(certificate);
        tlsEtcd = createEtcd("https://0.0.0.0:2379", "--cert-file", "/server.crt", "--key-file", "/server.key")
                .withCopyToContainer(Transferable.of(toPem("CERTIFICATE", certificate.getEncoded())), "/server.crt")
                .withCopyToContainer(Transferable.of(toPem("PRIVATE KEY", keyStore.getKey("etcd", PASSWORD).getEncoded())), "/server.key");
        tlsEtcd.start();
        plainEtcd = createEtcd("http://0.0.0.0:2379");
        plainEtcd.start();
    }
    
    @AfterAll
    static void stopEtcd() {
        if (null != tlsEtcd) {
            tlsEtcd.stop();
        }
        if (null != plainEtcd) {
            plainEtcd.stop();
        }
        for (Entry<String, String> entry : ORIGINAL_PROPERTIES.entrySet()) {
            if (null == entry.getValue()) {
                System.clearProperty(entry.getKey());
            } else {
                System.setProperty(entry.getKey(), entry.getValue());
            }
        }
    }
    
    @AfterEach
    void tearDown() {
        registryCenters.forEach(EtcdRegistryCenter::close);
        registryCenters.clear();
    }
    
    @Test
    void assertConnectWithTlsIfSslIsEnabled() {
        assertPersist(createRegistryCenter(serverLists("http", tlsEtcd, "127.0.0.1") + "," + serverLists("http", tlsEtcd, "localhost"), true));
    }
    
    @Test
    void assertConnectWithTlsIfServerListUsesHttps() {
        assertPersist(createRegistryCenter(serverLists("https", tlsEtcd, "127.0.0.1"), false));
    }
    
    @Test
    void assertNotConnectInClearTextIfSslIsEnabled() {
        assertThrows(RegException.class, () -> createRegistryCenter(serverLists("http", plainEtcd, "127.0.0.1"), true));
    }
    
    @Test
    void assertConnectInClearTextByDefault() {
        assertPersist(createRegistryCenter(serverLists("http", plainEtcd, "127.0.0.1"), false));
    }
    
    private void assertPersist(final EtcdRegistryCenter registryCenter) {
        registryCenter.persist("/job/config", "value");
        assertThat(registryCenter.getDirectly("/job/config"), is("value"));
    }
    
    private EtcdRegistryCenter createRegistryCenter(final String serverLists, final boolean ssl) {
        EtcdConfiguration config = new EtcdConfiguration(serverLists, "tls");
        config.setSsl(ssl);
        config.setConnectionTimeoutMilliseconds(3000L);
        EtcdRegistryCenter result = new EtcdRegistryCenter(config);
        result.init();
        registryCenters.add(result);
        return result;
    }
    
    private static String serverLists(final String scheme, final GenericContainer<?> etcd, final String host) {
        return scheme + "://" + host + ":" + etcd.getMappedPort(2379);
    }
    
    private static GenericContainer<?> createEtcd(final String clientUrl, final String... options) {
        List<String> command = new ArrayList<>();
        command.add("etcd");
        command.add("--advertise-client-urls");
        command.add(clientUrl);
        command.add("--listen-client-urls");
        command.add(clientUrl);
        for (String each : options) {
            command.add(each);
        }
        return new GenericContainer<>(DockerImageName.parse("quay.io/coreos/etcd:v3.5.18"))
                .withExposedPorts(2379)
                .withCommand(command.toArray(new String[0]))
                .waitingFor(Wait.forLogMessage(".*ready to serve client requests.*", 1));
    }
    
    private static KeyStore generateKeyStore() throws IOException, InterruptedException, GeneralSecurityException {
        Path file = directory.resolve("server.p12");
        Process process = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair", "-alias", "etcd",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "1", "-dname", "CN=etcd", "-ext", "SAN=ip:127.0.0.1,dns:localhost",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", new String(PASSWORD), "-keypass", new String(PASSWORD)).inheritIO().start();
        assertTrue(process.waitFor(30L, TimeUnit.SECONDS));
        assertThat(process.exitValue(), is(0));
        KeyStore result = KeyStore.getInstance("PKCS12");
        try (InputStream inputStream = Files.newInputStream(file)) {
            result.load(inputStream, PASSWORD);
        }
        return result;
    }
    
    private static void trust(final Certificate certificate) throws IOException, GeneralSecurityException {
        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        trustStore.setCertificateEntry("etcd", certificate);
        Path file = directory.resolve("trust.p12");
        try (OutputStream outputStream = Files.newOutputStream(file)) {
            trustStore.store(outputStream, PASSWORD);
        }
        for (String each : TRUST_STORE_PROPERTIES) {
            ORIGINAL_PROPERTIES.put(each, System.getProperty(each));
        }
        System.setProperty(TRUST_STORE_PROPERTIES[0], file.toString());
        System.setProperty(TRUST_STORE_PROPERTIES[1], new String(PASSWORD));
        System.setProperty(TRUST_STORE_PROPERTIES[2], "PKCS12");
    }
    
    private static byte[] toPem(final String type, final byte[] content) {
        String encoded = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(content);
        return ("-----BEGIN " + type + "-----\n" + encoded + "\n-----END " + type + "-----\n").getBytes(StandardCharsets.US_ASCII);
    }
}
