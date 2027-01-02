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

package org.apache.shardingsphere.elasticjob.reg.jdbc;

import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JdbcSchemaTest {
    
    private final String url = "jdbc:h2:mem:" + UUID.randomUUID();
    
    @ParameterizedTest
    @ValueSource(strings = {"IGNORECASE=TRUE", "COLLATION=ENGLISH"})
    void assertRejectNonBinaryOrdering(final String setting) {
        try (JdbcRegistryCenter registry = new JdbcRegistryCenter(new JdbcConfiguration(url + ";" + setting, "job"))) {
            RegException failure = assertThrows(RegException.class, registry::init);
            assertTrue(failure.getCause().getMessage().contains("binary ordering"));
        }
    }
    
    @Test
    void assertRejectOracleModeBeforeStoringEmptyValues() {
        try (JdbcRegistryCenter registry = new JdbcRegistryCenter(new JdbcConfiguration(url + ";MODE=Oracle", "job"))) {
            RegException failure = assertThrows(RegException.class, registry::init);
            assertTrue(failure.getCause().getMessage().contains("Oracle"));
        }
    }
    
    @Test
    void assertConcurrentInitializationPublishesOneVersion() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try (
                Connection connection = DriverManager.getConnection(url);
                Statement statement = connection.createStatement()) {
            CountDownLatch start = new CountDownLatch(1);
            Future<Boolean> first = executor.submit(() -> initialize(start, "/first"));
            Future<Boolean> second = executor.submit(() -> initialize(start, "/second"));
            start.countDown();
            assertTrue(first.get(15L, TimeUnit.SECONDS));
            assertTrue(second.get(15L, TimeUnit.SECONDS));
            try (ResultSet versions = statement.executeQuery("SELECT version FROM elasticjob_reg_schema")) {
                assertTrue(versions.next());
                assertThat(versions.getInt(1), is(1));
                assertFalse(versions.next());
            }
        } finally {
            executor.shutdownNow();
        }
    }
    
    private boolean initialize(final CountDownLatch start, final String key) throws InterruptedException {
        start.await();
        try (JdbcRegistryCenter registry = new JdbcRegistryCenter(new JdbcConfiguration(url, "job"))) {
            registry.init();
            return registry.compareAndSet(key, null, "created");
        }
    }
    
    @Test
    void assertManualSchemaIsRequiredWhenCreationIsDisabled() throws SQLException {
        JdbcConfiguration configuration = new JdbcConfiguration(url, "job");
        configuration.setAutoCreateTables(false);
        try (
                Connection connection = DriverManager.getConnection(url);
                JdbcRegistryCenter registry = new JdbcRegistryCenter(configuration)) {
            assertThrows(RegException.class, registry::init);
            try (ResultSet tables = connection.getMetaData().getTables(null, "PUBLIC", "ELASTICJOB%", null)) {
                assertFalse(tables.next());
            }
            try (JdbcRegistryCenter initializer = new JdbcRegistryCenter(new JdbcConfiguration(url, "job"))) {
                initializer.init();
                initializer.persist("/key", "saved");
            }
            registry.init();
            assertThat(registry.get("/key"), is("saved"));
        }
    }
    
    @Test
    void assertManualSchemaRequiresExactlyOneVersion() throws SQLException {
        JdbcConfiguration configuration = new JdbcConfiguration(url, "job");
        configuration.setAutoCreateTables(false);
        try (
                Connection connection = DriverManager.getConnection(url);
                Statement statement = connection.createStatement();
                JdbcRegistryCenter registry = new JdbcRegistryCenter(configuration)) {
            statement.execute("CREATE TABLE elasticjob_reg_schema (id INT PRIMARY KEY, version INT NOT NULL)");
            assertThrows(RegException.class, registry::init);
            statement.execute("INSERT INTO elasticjob_reg_schema VALUES (1, 1), (2, 1)");
            assertThrows(RegException.class, registry::init);
        }
    }
    
    @Test
    void assertUnknownSchemaIsNeverOverwritten() throws SQLException {
        try (
                Connection connection = DriverManager.getConnection(url);
                Statement statement = connection.createStatement();
                JdbcRegistryCenter registry = new JdbcRegistryCenter(new JdbcConfiguration(url, "job"))) {
            statement.execute("CREATE TABLE elasticjob_reg_schema (id INT PRIMARY KEY, version INT NOT NULL)");
            statement.execute("INSERT INTO elasticjob_reg_schema VALUES (1, 2)");
            assertThrows(RegException.class, registry::init);
            try (ResultSet versions = statement.executeQuery("SELECT version FROM elasticjob_reg_schema")) {
                assertTrue(versions.next());
                assertThat(versions.getInt(1), is(2));
                assertFalse(versions.next());
            }
            try (ResultSet tables = connection.getMetaData().getTables(null, "PUBLIC", "ELASTICJOB_REG_NODE", null)) {
                assertFalse(tables.next());
            }
        }
    }
}
