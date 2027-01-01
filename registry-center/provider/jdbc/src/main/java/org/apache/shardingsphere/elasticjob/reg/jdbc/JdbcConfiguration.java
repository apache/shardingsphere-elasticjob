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

import com.google.common.base.Preconditions;
import com.zaxxer.hikari.HikariConfig;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

/**
 * JDBC registry center configuration.
 */
@Getter
@Setter
@RequiredArgsConstructor
public final class JdbcConfiguration {
    
    private final String serverLists;
    
    private final String namespace;
    
    private String username;
    
    private String password;
    
    private long sessionTimeoutMilliseconds = 30000L;
    
    private long pollIntervalMilliseconds = 1000L;
    
    private int maximumPoolSize = 8;
    
    private boolean autoCreateTables = true;
    
    HikariConfig toPoolConfig() {
        Preconditions.checkArgument(null != serverLists && serverLists.startsWith("jdbc:h2:"), "Only H2 is supported by the JDBC registry center so far.");
        Preconditions.checkArgument(!"jdbc:h2:mem:".equals(serverLists) && !serverLists.startsWith("jdbc:h2:mem:;"), "A pooled in-memory H2 database must have a name.");
        Preconditions.checkArgument(null != namespace && !namespace.isEmpty() && namespace.length() <= 64, "Namespace must contain 1 to 64 characters.");
        Preconditions.checkArgument(sessionTimeoutMilliseconds >= 3000L, "Session timeout must be at least 3000 milliseconds.");
        Preconditions.checkArgument(pollIntervalMilliseconds >= 100L && pollIntervalMilliseconds <= 5000L, "Poll interval must be between 100 and 5000 milliseconds.");
        Preconditions.checkArgument(maximumPoolSize >= 2, "Maximum pool size must be at least 2.");
        HikariConfig result = new HikariConfig();
        result.setJdbcUrl(serverLists);
        result.setUsername(username);
        result.setPassword(password);
        result.setMinimumIdle(2);
        result.setMaximumPoolSize(maximumPoolSize);
        result.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        result.setConnectionInitSql("SET LOCK_TIMEOUT " + Math.min(Integer.MAX_VALUE, sessionTimeoutMilliseconds / 3L));
        return result;
    }
}
