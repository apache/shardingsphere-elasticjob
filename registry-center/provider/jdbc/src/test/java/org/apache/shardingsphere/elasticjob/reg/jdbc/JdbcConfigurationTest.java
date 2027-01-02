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

import com.zaxxer.hikari.HikariConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collections;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JdbcConfigurationTest {
    
    private static final String URL = "jdbc:h2:mem:registry";
    
    @Test
    void assertDefaults() {
        JdbcConfiguration actualConfig = new JdbcConfiguration(URL, "test");
        assertThat(actualConfig.getSessionTimeoutMilliseconds(), is(30000L));
        assertThat(actualConfig.getPollIntervalMilliseconds(), is(1000L));
        assertTrue(actualConfig.isAutoCreateTables());
        HikariConfig actual = actualConfig.toPoolConfig();
        assertThat(actual.getJdbcUrl(), is(URL));
        assertThat(actual.getMinimumIdle(), is(2));
        assertThat(actual.getMaximumPoolSize(), is(8));
        assertThat(actual.getTransactionIsolation(), is("TRANSACTION_READ_COMMITTED"));
        assertThat(actual.getConnectionInitSql(), is("SET LOCK_TIMEOUT 10000"));
    }
    
    @Test
    void assertCustomSettings() {
        JdbcConfiguration config = new JdbcConfiguration(URL, String.join("", Collections.nCopies(64, "x")));
        config.setMaximumPoolSize(4);
        config.setSessionTimeoutMilliseconds(3000L);
        config.setPollIntervalMilliseconds(100L);
        config.setUsername("user");
        config.setPassword("password");
        HikariConfig actual = config.toPoolConfig();
        assertThat(actual.getMaximumPoolSize(), is(4));
        assertThat(actual.getUsername(), is("user"));
        assertThat(actual.getPassword(), is("password"));
        assertThat(actual.getConnectionInitSql(), is("SET LOCK_TIMEOUT 1000"));
    }
    
    @Test
    void assertRejectInvalidSettings() {
        assertThrows(IllegalArgumentException.class, () -> new JdbcConfiguration(null, "test").toPoolConfig());
        assertThrows(IllegalArgumentException.class, () -> new JdbcConfiguration(URL, null).toPoolConfig());
        assertThrows(IllegalArgumentException.class, () -> new JdbcConfiguration("jdbc:h2:mem:;MODE=MySQL", "test").toPoolConfig());
        assertThrows(IllegalArgumentException.class, () -> new JdbcConfiguration(URL, "").toPoolConfig());
        assertThrows(IllegalArgumentException.class, () -> new JdbcConfiguration(URL, String.join("", Collections.nCopies(65, "x"))).toPoolConfig());
        assertThrows(IllegalArgumentException.class, () -> new JdbcConfiguration("jdbc:h2:mem:", "test").toPoolConfig());
        assertThrows(IllegalArgumentException.class, () -> new JdbcConfiguration("invalid", "test").toPoolConfig());
        JdbcConfiguration config = new JdbcConfiguration(URL, "test");
        config.setMaximumPoolSize(1);
        assertThrows(IllegalArgumentException.class, config::toPoolConfig);
        config.setMaximumPoolSize(2);
        config.setSessionTimeoutMilliseconds(2999L);
        assertThrows(IllegalArgumentException.class, config::toPoolConfig);
    }
    
    @ParameterizedTest
    @ValueSource(longs = {0L, 99L, 5001L})
    void assertRejectInvalidPollInterval(final long interval) {
        JdbcConfiguration config = new JdbcConfiguration(URL, "test");
        config.setPollIntervalMilliseconds(interval);
        assertThrows(IllegalArgumentException.class, config::toPoolConfig);
    }
}
