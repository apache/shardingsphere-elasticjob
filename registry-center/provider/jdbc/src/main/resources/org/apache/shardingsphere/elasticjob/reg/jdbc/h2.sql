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

CREATE TABLE IF NOT EXISTS elasticjob_reg_schema (
    id INT PRIMARY KEY CHECK (id = 1),
    version INT NOT NULL
);

CREATE TABLE IF NOT EXISTS elasticjob_reg_seq (
    namespace VARCHAR(64) PRIMARY KEY,
    last_seq BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS elasticjob_reg_session (
    session_id VARCHAR(64) PRIMARY KEY,
    namespace VARCHAR(64) NOT NULL,
    heartbeat_seq BIGINT NOT NULL,
    lock_seq BIGINT NOT NULL DEFAULT 0,
    consumed_seq BIGINT NOT NULL,
    heartbeat_at TIMESTAMP(3) NOT NULL
);

CREATE TABLE IF NOT EXISTS elasticjob_reg_node (
    namespace VARCHAR(64) NOT NULL,
    path VARCHAR(255) NOT NULL,
    node_value CLOB NOT NULL,
    version BIGINT NOT NULL,
    lock_seq BIGINT NOT NULL DEFAULT 0,
    owner_session VARCHAR(64),
    PRIMARY KEY (namespace, path)
);

CREATE TABLE IF NOT EXISTS elasticjob_reg_lock (
    namespace VARCHAR(64) NOT NULL,
    lock_key VARCHAR(255) NOT NULL,
    owner_session VARCHAR(64) NOT NULL,
    PRIMARY KEY (namespace, lock_key)
);

CREATE TABLE IF NOT EXISTS elasticjob_reg_event (
    namespace VARCHAR(64) NOT NULL,
    seq BIGINT NOT NULL,
    path VARCHAR(255) NOT NULL,
    event_type VARCHAR(16) NOT NULL,
    node_value CLOB NOT NULL,
    session_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (namespace, seq)
);

CREATE TABLE IF NOT EXISTS elasticjob_reg_sequence (
    namespace VARCHAR(64) NOT NULL,
    parent_path VARCHAR(255) NOT NULL,
    next_value BIGINT NOT NULL,
    PRIMARY KEY (namespace, parent_path)
);
