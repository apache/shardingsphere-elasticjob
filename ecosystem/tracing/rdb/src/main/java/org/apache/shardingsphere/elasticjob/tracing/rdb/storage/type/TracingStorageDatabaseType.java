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

package org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type;

import org.apache.shardingsphere.infra.spi.annotation.SingletonSPI;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPI;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Tracing storage database type.
 */
@SingletonSPI
public interface TracingStorageDatabaseType extends TypedSPI {
    
    /**
     * Get database product name.
     * 
     * @return database product name
     */
    default String getDatabaseProductName() {
        return getType();
    }
    
    /**
     * Judge whether the database product name reported by JDBC driver belongs to this type.
     *
     * @param databaseProductName database product name reported by JDBC driver
     * @return belongs to this type or not
     */
    default boolean matches(final String databaseProductName) {
        return getDatabaseProductName().equals(databaseProductName);
    }
    
    /**
     * Judge whether the length of a character column is counted in bytes instead of characters by default.
     *
     * @return length counted in bytes or not
     */
    default boolean isTextLengthInBytes() {
        return false;
    }
    
    /**
     * Judge whether the length of a character column is counted in bytes for the connected database.
     *
     * @param connection database connection
     * @return length counted in bytes or not
     * @throws SQLException SQL exception
     */
    default boolean isTextLengthInBytes(final Connection connection) throws SQLException {
        return isTextLengthInBytes();
    }
    
    /**
     * Judge whether a character column can store the NUL character.
     *
     * @return NUL character can be stored or not
     */
    default boolean isNulCharacterSupported() {
        return true;
    }
    
    /**
     * Judge whether the text which may hold any character has to be bound as a national character string,
     * as a JDBC driver may otherwise convert it to the code page of the database before sending it.
     *
     * @return bound as a national character string or not
     */
    default boolean isNationalCharacterStringRequired() {
        return false;
    }
    
    /**
     * Get duplicate record error code.
     * 
     * @return duplicate record error code
     */
    int getDuplicateRecordErrorCode();
    
    /**
     * Judge whether the SQL exception is caused by a duplicate record.
     *
     * <p>
     * The default implementation compares the vendor error code of the SQL exception with {@link #getDuplicateRecordErrorCode()}.
     * Override it if duplicate records can not be identified by a single vendor error code, such as when the JDBC driver does not report vendor error codes.
     * </p>
     *
     * @param ex SQL exception
     * @return is duplicate record or not
     */
    default boolean isDuplicateRecord(final SQLException ex) {
        return getDuplicateRecordErrorCode() == ex.getErrorCode();
    }
    
    @Override
    String getType();
}
