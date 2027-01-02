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

package org.apache.shardingsphere.elasticjob.infra.exception;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ElasticJobPreconditionsTest {
    
    @Test
    void assertCheckStateToThrowsException() {
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkState(false, SQLException::new));
    }
    
    @Test
    void assertCheckStateToNotThrowException() {
        assertDoesNotThrow(() -> ElasticJobPreconditions.checkState(true, SQLException::new));
    }
    
    @Test
    void assertCheckNotNullToThrowsException() {
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkNotNull(null, SQLException::new));
    }
    
    @Test
    void assertCheckNotNullToNotThrowException() {
        assertDoesNotThrow(() -> ElasticJobPreconditions.checkNotNull(new Object(), SQLException::new));
    }
    
    @Test
    void assertCheckNotEmptyWithStringToThrowsException() {
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkNotEmpty((String) null, SQLException::new));
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkNotEmpty("", SQLException::new));
    }
    
    @Test
    void assertCheckNotEmptyWithStringToNotThrowException() {
        assertDoesNotThrow(() -> ElasticJobPreconditions.checkNotEmpty("foo", SQLException::new));
    }
    
    @Test
    void assertCheckNotEmptyWithCollectionToThrowsException() {
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkNotEmpty(Collections.emptyList(), SQLException::new));
    }
    
    @Test
    void assertCheckNotEmptyWithCollectionToNotThrowException() {
        assertDoesNotThrow(() -> ElasticJobPreconditions.checkNotEmpty(Collections.singleton("foo"), SQLException::new));
    }
    
    @Test
    void assertCheckNotEmptyWithMapToThrowsException() {
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkNotEmpty(Collections.emptyMap(), SQLException::new));
    }
    
    @Test
    void assertCheckNotEmptyWithMapToNotThrowException() {
        assertDoesNotThrow(() -> ElasticJobPreconditions.checkNotEmpty(Collections.singletonMap("key", "value"), SQLException::new));
    }
    
    @Test
    void assertCheckMustEmptyWithCollectionToThrowsException() {
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkMustEmpty(Collections.singleton("foo"), SQLException::new));
    }
    
    @Test
    void assertCheckMustEmptyWithCollectionToNotThrowException() {
        assertDoesNotThrow(() -> ElasticJobPreconditions.checkMustEmpty(Collections.emptyList(), SQLException::new));
    }
    
    @Test
    void assertCheckMustEmptyWithMapToThrowsException() {
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkMustEmpty(Collections.singletonMap("key", "value"), SQLException::new));
    }
    
    @Test
    void assertCheckMustEmptyWithMapToNotThrowException() {
        assertDoesNotThrow(() -> ElasticJobPreconditions.checkMustEmpty(Collections.emptyMap(), SQLException::new));
    }
    
    @Test
    void assertCheckContainsToNotThrowException() {
        assertDoesNotThrow(() -> ElasticJobPreconditions.checkContains(Collections.singleton("foo"), "foo", SQLException::new));
    }
    
    @Test
    void assertCheckContainsToThrowsException() {
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkContains(Collections.singleton("foo"), "bar", SQLException::new));
    }
    
    @Test
    void assertCheckNotContainsToNotThrowException() {
        assertDoesNotThrow(() -> ElasticJobPreconditions.checkNotContains(Collections.singleton("foo"), "bar", SQLException::new));
    }
    
    @Test
    void assertCheckNotContainsToThrowsException() {
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkNotContains(Collections.singleton("foo"), "foo", SQLException::new));
    }
    
    @Test
    void assertCheckContainsKeyToNotThrowException() {
        assertDoesNotThrow(() -> ElasticJobPreconditions.checkContainsKey(Collections.singletonMap("foo", "value"), "foo", SQLException::new));
    }
    
    @Test
    void assertCheckContainsKeyToThrowsException() {
        assertThrows(SQLException.class, () -> ElasticJobPreconditions.checkContainsKey(Collections.singletonMap("foo", "value"), "bar", SQLException::new));
    }
}
