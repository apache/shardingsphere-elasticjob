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

package org.apache.shardingsphere.elasticjob.test.natived.it.zookeeper;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.natived.commons.job.simple.JavaSimpleJob;
import org.apache.shardingsphere.elasticjob.test.natived.commons.tracing.TracingAssertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledInNativeImage;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import javax.security.auth.login.AppConfigurationEntry;
import javax.security.auth.login.Configuration;
import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Verifies that the ZooKeeper registry center authenticates with DIGEST-MD5 SASL under GraalVM Native Image.
 *
 * <p>The ZooKeeper server runs in a container and requires every client to authenticate with SASL, so a client without valid credentials cannot do anything.
 * The server must not run in the process of the test: it sets Java system properties which the ZooKeeper client reads as well.</p>
 *
 * <p>ZooKeeper 3.9.4 and later disable DIGEST-MD5 in the client unless the system property {@code zookeeper.fips-mode} is {@code false}.</p>
 */
@EnabledInNativeImage
class ZookeeperSaslJavaTest {
    
    private static final String SERVER_JAAS_PATH = "/tmp/jaas-server.conf";
    
    private static final String USERNAME = "bob";
    
    private static final String PASSWORD = "bobsecret";
    
    private static GenericContainer<?> zookeeperContainer;
    
    private static String serverLists;
    
    private static TracingConfiguration<DataSource> tracingConfig;
    
    private static DataSource tracingDataSource;
    
    @BeforeAll
    static void beforeAll() {
        zookeeperContainer = new GenericContainer<>(DockerImageName.parse("zookeeper:3.9.5"))
                .withExposedPorts(2181)
                .withEnv("JVMFLAGS", "-Djava.security.auth.login.config=" + SERVER_JAAS_PATH)
                .withEnv("ZOO_CFG_EXTRA", "authProvider.1=org.apache.zookeeper.server.auth.SASLAuthenticationProvider sessionRequireClientSASLAuth=true")
                .withCommand("sh", "-c", "printf '%s\\n' 'Server {' '    org.apache.zookeeper.server.auth.DigestLoginModule required' '    user_" + USERNAME + "=\"" + PASSWORD + "\";' '};' > "
                        + SERVER_JAAS_PATH + " && exec /docker-entrypoint.sh zkServer.sh start-foreground")
                .waitingFor(Wait.forLogMessage(".*Using checkIntervalMs.*", 1).withStartupTimeout(Duration.ofMinutes(2)));
        zookeeperContainer.start();
        serverLists = "127.0.0.1:" + zookeeperContainer.getMappedPort(2181);
        System.setProperty("zookeeper.fips-mode", "false");
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.h2.Driver");
        config.setJdbcUrl("jdbc:h2:mem:job_event_storage");
        config.setUsername("sa");
        config.setPassword("");
        tracingDataSource = new HikariDataSource(config);
        tracingConfig = new TracingConfiguration<>("RDB", tracingDataSource);
    }
    
    @AfterAll
    static void afterAll() {
        System.clearProperty("zookeeper.fips-mode");
        if (null != zookeeperContainer) {
            zookeeperContainer.stop();
        }
    }
    
    /**
     * The JAAS configuration is process wide and is cached by the JDK, so every test starts and ends without any.
     */
    @BeforeEach
    @AfterEach
    void resetJaasConfiguration() {
        Configuration.setConfiguration(null);
        System.clearProperty("java.security.auth.login.config");
    }
    
    @Test
    void assertDigestMd5WithConfigurationInCode() {
        Configuration.setConfiguration(new DigestConfiguration(USERNAME, PASSWORD));
        assertPersistAndGet("elasticjob-test-native-sasl-digest-md5-code");
    }
    
    @Test
    void assertDigestMd5WithJaasFile() throws IOException {
        Path jaasFile = Files.createTempFile("elasticjob-test-native-sasl-client", ".conf");
        try {
            Files.write(jaasFile, String.format("Client {%n    org.apache.zookeeper.server.auth.DigestLoginModule required%n    username=\"%s\"%n    password=\"%s\";%n};%n", USERNAME, PASSWORD)
                    .getBytes(StandardCharsets.UTF_8));
            System.setProperty("java.security.auth.login.config", jaasFile.toString());
            assertPersistAndGet("elasticjob-test-native-sasl-digest-md5-file");
        } finally {
            Files.deleteIfExists(jaasFile);
        }
    }
    
    @Test
    void assertWrongPasswordIsRejected() {
        Configuration.setConfiguration(new DigestConfiguration(USERNAME, "wrong" + PASSWORD));
        assertAuthenticationFails("elasticjob-test-native-sasl-wrong-password");
    }
    
    @Test
    void assertMissingCredentialsAreRejected() {
        assertAuthenticationFails("elasticjob-test-native-sasl-no-credentials");
    }
    
    @Test
    void assertJobRunsWithDigestMd5() {
        Configuration.setConfiguration(new DigestConfiguration(USERNAME, PASSWORD));
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(serverLists, "elasticjob-test-native-sasl-digest-md5-job"));
        regCenter.init();
        try {
            ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(regCenter, new JavaSimpleJob(),
                    JobConfiguration.newBuilder("testZookeeperSaslSimpleJob", 3)
                            .cron("0/5 * * * * ?")
                            .shardingItemParameters("0=Norddorf,1=Bordeaux,2=Somerset")
                            .addExtraConfigurations(tracingConfig)
                            .build());
            assertDoesNotThrow(jobBootstrap::schedule);
            try {
                TracingAssertions.awaitSuccessfulExecution(tracingDataSource, "testZookeeperSaslSimpleJob");
            } finally {
                jobBootstrap.shutdown();
            }
        } finally {
            regCenter.close();
        }
    }
    
    private void assertPersistAndGet(final String namespace) {
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(serverLists, namespace));
        try {
            regCenter.init();
            regCenter.persist("/sasl/persist", "persisted");
            regCenter.persistEphemeral("/sasl/ephemeral", "ephemeral");
            assertThat(regCenter.getDirectly("/sasl/persist"), is("persisted"));
            assertThat(regCenter.getDirectly("/sasl/ephemeral"), is("ephemeral"));
        } finally {
            regCenter.close();
        }
    }
    
    private void assertAuthenticationFails(final String namespace) {
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(serverLists, namespace));
        try {
            assertThrows(RegException.class, () -> {
                regCenter.init();
                regCenter.persist("/sasl/persist", "persisted");
            });
        } finally {
            regCenter.close();
        }
        assertNothingPersisted(namespace);
    }
    
    private void assertNothingPersisted(final String namespace) {
        Configuration.setConfiguration(new DigestConfiguration(USERNAME, PASSWORD));
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(serverLists, namespace));
        try {
            regCenter.init();
            assertFalse(regCenter.isExisted("/sasl/persist"));
        } finally {
            regCenter.close();
        }
    }
    
    private static final class DigestConfiguration extends Configuration {
        
        private final String username;
        
        private final String password;
        
        private DigestConfiguration(final String username, final String password) {
            this.username = username;
            this.password = password;
        }
        
        @Override
        public AppConfigurationEntry[] getAppConfigurationEntry(final String name) {
            Map<String, String> options = new HashMap<>(2, 1F);
            options.put("username", username);
            options.put("password", password);
            return new AppConfigurationEntry[]{
                    new AppConfigurationEntry("org.apache.zookeeper.server.auth.DigestLoginModule", AppConfigurationEntry.LoginModuleControlFlag.REQUIRED, options)};
        }
    }
}
