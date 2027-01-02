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

import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.sameInstance;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

class JdbcRegistryCenterTest {
    
    private final String url = "jdbc:h2:mem:" + UUID.randomUUID();
    
    private final JdbcRegistryCenter registry = new JdbcRegistryCenter(new JdbcConfiguration(url, "Prod"));
    
    @BeforeEach
    void setUp() {
        registry.init();
    }
    
    @AfterEach
    void tearDown() {
        registry.close();
    }
    
    @Test
    void assertPersistentNodesAreSharedWithinOneNamespace() {
        assertTrue(registry.isExisted("/"));
        assertFalse(registry.isExisted("/job"));
        assertNull(registry.get("/job"));
        registry.persist("/job", "");
        try (
                JdbcRegistryCenter peer = new JdbcRegistryCenter(new JdbcConfiguration(url, "Prod"));
                JdbcRegistryCenter other = new JdbcRegistryCenter(new JdbcConfiguration(url, "prod"))) {
            peer.init();
            other.init();
            assertThat(peer.getDirectly("/job"), is(""));
            assertNull(other.get("/job"));
            other.persist("/job", "other");
            peer.update("/job", "changed");
            peer.close();
            assertThat(registry.get("/job"), is("changed"));
            registry.remove("/");
            assertNull(registry.get("/job"));
            assertThat(other.get("/job"), is("other"));
        }
    }
    
    @Test
    void assertChildrenAndRecursiveRemovalUseLiteralPathBoundaries() {
        registry.persist("/job_1%/a/config", "1");
        registry.persist("/job_1%/a/other", "2");
        registry.persist("/job_1%/b", "3");
        registry.persist("/job_1%", "parent");
        registry.persist("/jobX1x/a", "4");
        registry.persist("/job_1%0/a", "5");
        assertThat(registry.getChildrenKeys("/job_1%"), is(Arrays.asList("b", "a")));
        assertThat(registry.getNumChildren("/job_1%/"), is(2));
        registry.remove("/job_1%");
        assertFalse(registry.isExisted("/job_1%"));
        assertThat(registry.getNumChildren("/job_1%"), is(0));
        assertThat(registry.get("/jobX1x/a"), is("4"));
        assertThat(registry.get("/job_1%0/a"), is("5"));
    }
    
    @Test
    void assertPathsAndValuesArePreserved() {
        String longest = "/" + String.join("", Collections.nCopies(254, "x"));
        String large = String.join("", Collections.nCopies(10000, "job 'value'"));
        registry.persist(longest, large);
        assertThrows(IllegalArgumentException.class, () -> registry.persist(longest + "x", "other"));
        assertThat(registry.get(longest), is(large));
        assertTrue(registry.compareAndSet(longest, large, "new"));
        registry.persist("/Job", "upper");
        registry.persist("/job", "lower");
        registry.persist("/job ", "space");
        assertThat(registry.get("/Job"), is("upper"));
        assertThat(registry.get("/job"), is("lower"));
        assertThat(registry.get("/job "), is("space"));
    }
    
    @Test
    void assertRepeatedInitializationPreservesNodesAndRootAliases() {
        registry.persist("/job/", "");
        registry.persist("/job/child", "value");
        registry.persist("/job//extra", "");
        registry.init();
        assertTrue(registry.isExisted(""));
        assertTrue(registry.isExisted("/job/child"));
        assertThat(registry.getChildrenKeys("/job/"), is(Collections.singletonList("child")));
        registry.remove("/job/");
        assertFalse(registry.isExisted("/job/child"));
        registry.persist("/other", "value");
        registry.remove("");
        assertFalse(registry.isExisted("/other"));
    }
    
    @Test
    void assertPoolInitializationFailureIsTranslated() {
        JdbcConfiguration config = new JdbcConfiguration(url, "Prod");
        config.setPassword("wrong");
        try (JdbcRegistryCenter peer = new JdbcRegistryCenter(config)) {
            assertThrows(RegException.class, peer::init);
            config.setPassword("");
            peer.init();
            assertTrue(peer.isExisted("/"));
        }
    }
    
    @Test
    void assertInitWithMissingDriver() {
        SQLException failure = new SQLException("No suitable driver");
        try (
                MockedStatic<DriverManager> drivers = mockStatic(DriverManager.class);
                JdbcRegistryCenter peer = new JdbcRegistryCenter(new JdbcConfiguration(url, "Prod"))) {
            drivers.when(() -> DriverManager.getDriver(url)).thenThrow(failure);
            RegException actual = assertThrows(RegException.class, peer::init);
            assertThat(actual.getCause(), sameInstance(failure));
        }
    }
    
    @Test
    void assertGetWithConcurrentClose() throws Exception {
        registry.persist("/key", "value");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            CountDownLatch started = new CountDownLatch(1);
            Future<String> actual = executor.submit(() -> {
                assertThat(registry.get("/key"), is("value"));
                started.countDown();
                String actualValue;
                do {
                    actualValue = registry.get("/key");
                } while ("value".equals(actualValue));
                return actualValue;
            });
            assertTrue(started.await(5L, TimeUnit.SECONDS));
            registry.close();
            assertNull(actual.get(5L, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }
    
    @Test
    void assertClosedRegistryCannotReadOrChangeNodes() {
        registry.persist("/key", "value");
        registry.close();
        assertNull(registry.get("/key"));
        assertNull(registry.getDirectly("/key"));
        assertFalse(registry.isExisted("/key"));
        assertFalse(registry.isExisted("/"));
        assertTrue(registry.getChildrenKeys("/").isEmpty());
        assertThat(registry.getNumChildren("/"), is(0));
        registry.remove("/key");
        assertFalse(registry.compareAndSet("/key", "value", "new"));
        assertFalse(registry.compareAndSet("/key", null, "new"));
        assertFalse(registry.removeIfEquals("/key", "value"));
    }
    
    @Test
    void assertTransactionDeletesOnlyTheRequestedSubtreeAndCanRollBack() {
        registry.persist("/job", "");
        registry.persist("/job/a/b", "child");
        registry.persist("/job2", "sibling");
        TransactionOperation delete = TransactionOperation.opDelete("/job");
        assertThrows(JdbcConflictException.class, () -> registry.executeInTransaction(Arrays.asList(delete, TransactionOperation.opCheckExists("/job/a/b"))));
        assertThat(registry.get("/job"), is(""));
        assertThat(registry.get("/job/a/b"), is("child"));
        registry.executeInTransaction(Collections.singletonList(delete));
        assertFalse(registry.isExisted("/job"));
        assertFalse(registry.isExisted("/job/a/b"));
        assertThat(registry.get("/job2"), is("sibling"));
    }
    
    @Test
    void assertConstraintFailureIsNotTreatedAsAConditionalWriteConflict() throws SQLException {
        try (
                Connection connection = DriverManager.getConnection(url);
                Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE elasticjob_reg_node ADD CONSTRAINT reject_key CHECK (path <> '/invalid')");
            assertThrows(RegException.class, () -> registry.compareAndSet("/invalid", null, "value"));
            assertFalse(registry.isExisted("/invalid"));
        }
    }
    
    @Test
    void assertConditionalWrites() {
        assertFalse(registry.removeIfEquals("/key", "value"));
        assertTrue(registry.compareAndSet("/key", null, "value"));
        assertFalse(registry.compareAndSet("/key", null, "duplicate"));
        assertFalse(registry.compareAndSet("/key", "Value", "other"));
        assertTrue(registry.compareAndSet("/key", "value", "changed"));
        assertFalse(registry.removeIfEquals("/key", "value"));
        assertThat(registry.get("/key"), is("changed"));
        assertTrue(registry.removeIfEquals("/key", "changed"));
        assertNull(registry.get("/key"));
    }
    
    @Test
    void assertConcurrentWritersCannotBothReplaceTheSameValue() throws Exception {
        registry.persist("/key", "original");
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Boolean> actualFirst = executor.submit(() -> {
                start.await();
                return registry.compareAndSet("/key", "original", "first");
            });
            Future<Boolean> actualSecond = executor.submit(() -> {
                start.await();
                return registry.compareAndSet("/key", "original", "second");
            });
            start.countDown();
            boolean actualFirstWon = actualFirst.get(10L, TimeUnit.SECONDS);
            assertThat(actualSecond.get(10L, TimeUnit.SECONDS), is(!actualFirstWon));
            assertThat(registry.get("/key"), is(actualFirstWon ? "first" : "second"));
        } finally {
            executor.shutdownNow();
        }
    }
    
    @Test
    void assertTransactionSeesItsEarlierWritesAndCommitsTogether() {
        registry.executeInTransaction(Arrays.asList(TransactionOperation.opCheckExists("/"),
                TransactionOperation.opAdd("/key", "one"), TransactionOperation.opCheckExists("/key"), TransactionOperation.opUpdate("/key", "two"),
                TransactionOperation.opAdd("/temp", ""), TransactionOperation.opDelete("/temp")));
        assertThat(registry.get("/key"), is("two"));
        assertFalse(registry.isExisted("/temp"));
    }
    
    @ParameterizedTest
    @MethodSource("conflicts")
    void assertConflictRollsBackAllEarlierChanges(final TransactionOperation conflict) {
        registry.persist("/existing", "original");
        registry.persist("/removed", "retained");
        assertThrows(JdbcConflictException.class,
                () -> registry.executeInTransaction(Arrays.asList(TransactionOperation.opAdd("/added", "new"), TransactionOperation.opUpdate("/existing", "updated"),
                        TransactionOperation.opDelete("/removed"), conflict)));
        assertNull(registry.get("/added"));
        assertThat(registry.get("/existing"), is("original"));
        assertThat(registry.get("/removed"), is("retained"));
    }
    
    private static Stream<TransactionOperation> conflicts() {
        return Stream.of(
                TransactionOperation.opCheckExists("/missing"),
                TransactionOperation.opAdd("/existing", "duplicate"),
                TransactionOperation.opUpdate("/missing", "new"),
                TransactionOperation.opDelete("/missing"));
    }
    
    @Test
    void assertRegistryClockReturnsEpochMilliseconds() {
        long before = System.currentTimeMillis();
        long actual = registry.getRegistryCenterTime("/clock");
        // The JVM and H2 may use clocks of different precision.
        assertTrue(actual >= before - 1000L && actual <= System.currentTimeMillis() + 1000L);
    }
}
