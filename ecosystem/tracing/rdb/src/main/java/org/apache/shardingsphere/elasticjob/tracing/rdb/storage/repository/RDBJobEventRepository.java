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

package org.apache.shardingsphere.elasticjob.tracing.rdb.storage.repository;

import com.google.common.base.Strings;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobExecutionEvent;
import org.apache.shardingsphere.elasticjob.spi.tracing.event.JobStatusTraceEvent;
import org.apache.shardingsphere.elasticjob.kernel.tracing.exception.TracingStorageUnavailableException;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.sql.RDBStorageSQLMapper;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.sql.SQLPropertiesFactory;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.TracingStorageDatabaseType;
import org.apache.shardingsphere.elasticjob.tracing.rdb.storage.type.impl.DefaultTracingStorageDatabaseType;
import org.apache.shardingsphere.infra.spi.ShardingSphereServiceLoader;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * RDB job event repository.
 */
@Slf4j
public final class RDBJobEventRepository {
    
    // An ASCII character, because it takes one byte and exists in every encoding of a database.
    private static final char NUL_REPLACEMENT = '?';
    
    private static final String TABLE_JOB_EXECUTION_LOG = "JOB_EXECUTION_LOG";
    
    private static final String TABLE_JOB_STATUS_TRACE_LOG = "JOB_STATUS_TRACE_LOG";
    
    private static final String TASK_ID_STATE_INDEX = "TASK_ID_STATE_INDEX";
    
    private static final String JOB_STATUS_TRACE_LOG_ID_COLUMN = "ID";
    
    private static final int JOB_EXECUTION_EVENT_LOCK_COUNT = 64;
    
    private static final int STATUS_ID_UNIQUE_MIGRATION_ATTEMPTS = 5;
    
    // SQL states of H2, MySQL, PostgreSQL, SQL Server and DB2 for a table which does not exist. Oracle shares its SQL state with other errors.
    private static final Collection<String> UNDEFINED_TABLE_SQL_STATES = Arrays.asList("42S02", "42S03", "42S04", "42P01", "S0002", "42704");
    
    private static final int ORACLE_UNDEFINED_TABLE_ERROR_CODE = 942;
    
    private static final Map<DataSource, RDBJobEventRepository> STORAGE_MAP = new ConcurrentHashMap<>();
    
    private final DataSource dataSource;
    
    private final TracingStorageDatabaseType tracingStorageDatabaseType;
    
    private final boolean textLengthInBytes;
    
    private final RDBStorageSQLMapper sqlMapper;
    
    private final Object[] jobExecutionEventLocks = Stream.generate(Object::new).limit(JOB_EXECUTION_EVENT_LOCK_COUNT).toArray();
    
    private final Cache<String, Boolean> completedBeforeStartIds = CacheBuilder.newBuilder().maximumSize(10000L).expireAfterWrite(10L, TimeUnit.MINUTES).build();
    
    private RDBJobEventRepository(final DataSource dataSource) throws SQLException {
        this.dataSource = dataSource;
        try (Connection connection = dataSource.getConnection()) {
            tracingStorageDatabaseType = getTracingStorageDatabaseType(connection);
            textLengthInBytes = tracingStorageDatabaseType.isTextLengthInBytes(connection);
        }
        sqlMapper = new RDBStorageSQLMapper(SQLPropertiesFactory.getProperties(tracingStorageDatabaseType));
        initTablesAndIndexes();
    }
    
    /**
     * The same data source always return the same RDB job event repository instance.
     *
     * @param dataSource dataSource
     * @return RDBJobEventStorage instance
     * @throws SQLException SQLException
     */
    public static RDBJobEventRepository getInstance(final DataSource dataSource) throws SQLException {
        return getInstance(() -> STORAGE_MAP.computeIfAbsent(dataSource, ds -> {
            try {
                return new RDBJobEventRepository(ds);
            } catch (final SQLException ex) {
                throw new TracingStorageUnavailableException(ex);
            }
        }));
    }
    
    private static RDBJobEventRepository getInstance(final Supplier<RDBJobEventRepository> supplier) throws SQLException {
        try {
            return supplier.get();
        } catch (final TracingStorageUnavailableException ex) {
            if (ex.getCause() instanceof SQLException) {
                throw new SQLException(ex.getCause());
            }
            throw ex;
        }
    }
    
    private TracingStorageDatabaseType getTracingStorageDatabaseType(final Connection connection) throws SQLException {
        String databaseProductName = connection.getMetaData().getDatabaseProductName();
        Collection<TracingStorageDatabaseType> databaseTypes = ShardingSphereServiceLoader.getServiceInstances(TracingStorageDatabaseType.class);
        // A type registered for the exact product name takes precedence over a type matching a family of product names.
        for (TracingStorageDatabaseType each : databaseTypes) {
            if (each.getDatabaseProductName().equals(databaseProductName)) {
                return each;
            }
        }
        for (TracingStorageDatabaseType each : databaseTypes) {
            if (each.matches(databaseProductName)) {
                return each;
            }
        }
        return new DefaultTracingStorageDatabaseType();
    }
    
    private Connection getConnection() throws SQLException {
        Connection result = dataSource.getConnection();
        // Nothing here commits, so a connection without auto commit would have its statements rolled back when it is closed.
        if (!result.getAutoCommit()) {
            result.setAutoCommit(true);
        }
        return result;
    }
    
    private void initTablesAndIndexes() throws SQLException {
        try (Connection connection = getConnection()) {
            createJobExecutionTableAndIndexIfNeeded(connection);
            createJobStatusTraceTableAndIndexIfNeeded(connection);
        }
    }
    
    private void createJobExecutionTableAndIndexIfNeeded(final Connection connection) throws SQLException {
        if (existsJobExecutionTable(connection)) {
            return;
        }
        createUnlessExists(() -> createJobExecutionTable(connection), () -> existsJobExecutionTable(connection));
    }
    
    private void createJobStatusTraceTableAndIndexIfNeeded(final Connection connection) throws SQLException {
        // The index is created together with the table, so it is left to the instance which creates the table.
        if (!existsJobStatusTraceTable(connection) && createUnlessExists(() -> createJobStatusTraceTable(connection), () -> existsJobStatusTraceTable(connection))) {
            createTaskIdIndexIfNeeded(connection);
        }
        createJobStatusTraceLogIdUniqueIndexIfNeeded(connection);
    }
    
    // Another job instance may create the same table or index between the check and the statement, which lets the statement fail.
    private boolean createUnlessExists(final Creation creation, final ExistenceCheck existenceCheck) throws SQLException {
        try {
            creation.run();
            return true;
        } catch (final SQLException ex) {
            try {
                if (existenceCheck.exists()) {
                    return false;
                }
            } catch (final SQLException checkFailure) {
                ex.addSuppressed(checkFailure);
            }
            throw ex;
        }
    }
    
    private boolean existsJobExecutionTable(final Connection connection) throws SQLException {
        return existsTable(connection, TABLE_JOB_EXECUTION_LOG) || existsTable(connection, TABLE_JOB_EXECUTION_LOG.toLowerCase(Locale.ROOT));
    }
    
    private boolean existsJobStatusTraceTable(final Connection connection) throws SQLException {
        return existsTable(connection, TABLE_JOB_STATUS_TRACE_LOG) || existsTable(connection, TABLE_JOB_STATUS_TRACE_LOG.toLowerCase(Locale.ROOT));
    }
    
    private boolean existsTable(final Connection connection, final String tableName) throws SQLException {
        DatabaseMetaData dbMetaData = connection.getMetaData();
        try (ResultSet resultSet = dbMetaData.getTables(connection.getCatalog(), null, tableName, new String[]{"TABLE"})) {
            if (!resultSet.next()) {
                return false;
            }
        }
        // The metadata covers every schema, but the statements use the unqualified name, which may not reach the table which was found.
        return !isUndefinedTable(connection, tableName);
    }
    
    // Any other failure, such as a missing privilege, says that there is a table.
    private boolean isUndefinedTable(final Connection connection, final String tableName) {
        try (
                Statement statement = connection.createStatement();
                ResultSet ignored = statement.executeQuery("SELECT 1 FROM " + tableName + " WHERE 1 = 0")) {
            return false;
        } catch (final SQLException ex) {
            return UNDEFINED_TABLE_SQL_STATES.contains(ex.getSQLState()) || ORACLE_UNDEFINED_TABLE_ERROR_CODE == ex.getErrorCode();
        }
    }
    
    private void createTaskIdIndexIfNeeded(final Connection connection) throws SQLException {
        if (existsTaskIdIndex(connection)) {
            return;
        }
        createUnlessExists(() -> createTaskIdAndStateIndex(connection), () -> existsTaskIdIndex(connection));
    }
    
    private boolean existsTaskIdIndex(final Connection connection) throws SQLException {
        return existsIndex(connection, TABLE_JOB_STATUS_TRACE_LOG, TASK_ID_STATE_INDEX)
                || existsIndex(connection, TABLE_JOB_STATUS_TRACE_LOG.toLowerCase(Locale.ROOT), TASK_ID_STATE_INDEX.toLowerCase(Locale.ROOT));
    }
    
    private boolean existsIndex(final Connection connection, final String tableName, final String indexName) throws SQLException {
        DatabaseMetaData dbMetaData = connection.getMetaData();
        try (ResultSet resultSet = dbMetaData.getIndexInfo(connection.getCatalog(), null, tableName, false, false)) {
            while (resultSet.next()) {
                if (indexName.equals(resultSet.getString("INDEX_NAME")) && isInCurrentSchema(connection, resultSet)) {
                    return true;
                }
            }
        }
        return false;
    }
    
    private boolean existsUniqueIndex(final Connection connection, final String tableName, final String columnName) throws SQLException {
        DatabaseMetaData dbMetaData = connection.getMetaData();
        try (ResultSet resultSet = dbMetaData.getIndexInfo(connection.getCatalog(), null, tableName, false, false)) {
            while (resultSet.next()) {
                if (columnName.equalsIgnoreCase(resultSet.getString("COLUMN_NAME")) && !resultSet.getBoolean("NON_UNIQUE") && isInCurrentSchema(connection, resultSet)) {
                    return true;
                }
            }
        }
        return false;
    }
    
    private boolean isInCurrentSchema(final Connection connection, final ResultSet resultSet) throws SQLException {
        String schema = findSchema(connection);
        String actualSchema = resultSet.getString("TABLE_SCHEM");
        // MySQL Connector/J has no schema by default, its catalog has narrowed the metadata already.
        // With `databaseTerm=SCHEMA`, it returns the database name as written in the URL, whose case may differ from the one in the metadata.
        return null == schema || null == actualSchema || schema.equalsIgnoreCase(actualSchema);
    }
    
    private String findSchema(final Connection connection) throws SQLException {
        try {
            return connection.getSchema();
        } catch (final AbstractMethodError | SQLFeatureNotSupportedException ignored) {
            // Drivers older than JDBC 4.1, such as jTDS, do not implement it.
            return null;
        }
    }
    
    private boolean existsJobStatusTraceLogIdUniqueIndex(final Connection connection) throws SQLException {
        return existsUniqueIndex(connection, TABLE_JOB_STATUS_TRACE_LOG, JOB_STATUS_TRACE_LOG_ID_COLUMN)
                || existsUniqueIndex(connection, TABLE_JOB_STATUS_TRACE_LOG.toLowerCase(Locale.ROOT), JOB_STATUS_TRACE_LOG_ID_COLUMN);
    }
    
    private void createJobStatusTraceLogIdUniqueIndexIfNeeded(final Connection connection) {
        String createUniqueIndexSql = sqlMapper.getCreateIndexForJobStatusTraceLogId();
        if (null == createUniqueIndexSql) {
            return;
        }
        try {
            migrateJobStatusTraceLogIdUniqueIndex(connection, createUniqueIndexSql);
        } catch (final SQLException ex) {
            log.warn("Failed to add the unique constraint on {}.id, continuing with the existing table.", TABLE_JOB_STATUS_TRACE_LOG, ex);
        }
    }
    
    private void migrateJobStatusTraceLogIdUniqueIndex(final Connection connection, final String createUniqueIndexSql) throws SQLException {
        SQLException lastFailure = null;
        for (int i = 0; i < STATUS_ID_UNIQUE_MIGRATION_ATTEMPTS; i++) {
            try {
                if (existsJobStatusTraceLogIdUniqueIndex(connection)) {
                    return;
                }
                deduplicateJobStatusTraceEvents(connection);
                try (PreparedStatement preparedStatement = connection.prepareStatement(createUniqueIndexSql)) {
                    preparedStatement.execute();
                    return;
                }
            } catch (final SQLException ex) {
                if (!isTransientStatusIdUniqueMigrationConflict(ex)) {
                    throw ex;
                }
                lastFailure = ex;
            }
            if (i < STATUS_ID_UNIQUE_MIGRATION_ATTEMPTS - 1) {
                waitForStatusIdUniqueMigrationRetry(i);
            }
        }
        try {
            if (existsJobStatusTraceLogIdUniqueIndex(connection)) {
                return;
            }
        } catch (final SQLException checkFailure) {
            lastFailure.addSuppressed(checkFailure);
        }
        throw lastFailure;
    }
    
    private boolean isTransientStatusIdUniqueMigrationConflict(final SQLException ex) {
        return tracingStorageDatabaseType.isDuplicateRecord(ex) || isStatusIdUniqueMigrationConflict(ex) || isConcurrentSchemaChange(ex);
    }
    
    private boolean isStatusIdUniqueMigrationConflict(final SQLException ex) {
        String message = null == ex.getMessage() ? "" : ex.getMessage().toLowerCase(java.util.Locale.ROOT);
        return message.contains("job_status_trace_log_id_unique") || message.contains("object already exists")
                && message.contains("job_status_trace_log");
    }
    
    private boolean isConcurrentSchemaChange(final SQLException ex) {
        String message = null == ex.getMessage() ? "" : ex.getMessage().toLowerCase(java.util.Locale.ROOT);
        return message.contains("concurrentmodificationexception");
    }
    
    private void waitForStatusIdUniqueMigrationRetry(final int attempt) throws SQLException {
        try {
            TimeUnit.MILLISECONDS.sleep(100L * (attempt + 1));
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SQLException("Interrupted while retrying status event ID unique index migration", ex);
        }
    }
    
    private void deduplicateJobStatusTraceEvents(final Connection connection) throws SQLException {
        if (!existsColumn(connection, "AUTO_ID") && !existsColumn(connection, "auto_id")) {
            return;
        }
        List<String> duplicateIds = new ArrayList<>();
        try (
                PreparedStatement preparedStatement = connection.prepareStatement("SELECT id FROM JOB_STATUS_TRACE_LOG GROUP BY id HAVING COUNT(*) > 1");
                ResultSet resultSet = preparedStatement.executeQuery()) {
            while (resultSet.next()) {
                duplicateIds.add(resultSet.getString(1));
            }
        }
        for (String each : duplicateIds) {
            List<Long> duplicateAutoIds = new ArrayList<>();
            try (PreparedStatement preparedStatement = connection.prepareStatement("SELECT auto_id FROM JOB_STATUS_TRACE_LOG WHERE id = ? ORDER BY auto_id")) {
                preparedStatement.setString(1, each);
                try (ResultSet resultSet = preparedStatement.executeQuery()) {
                    while (resultSet.next()) {
                        duplicateAutoIds.add(resultSet.getLong(1));
                    }
                }
            }
            for (int i = 1; i < duplicateAutoIds.size(); i++) {
                try (PreparedStatement preparedStatement = connection.prepareStatement("DELETE FROM JOB_STATUS_TRACE_LOG WHERE auto_id = ?")) {
                    preparedStatement.setLong(1, duplicateAutoIds.get(i));
                    preparedStatement.executeUpdate();
                }
            }
        }
    }
    
    private boolean existsColumn(final Connection connection, final String columnName) throws SQLException {
        DatabaseMetaData dbMetaData = connection.getMetaData();
        try (ResultSet resultSet = dbMetaData.getColumns(connection.getCatalog(), null, TABLE_JOB_STATUS_TRACE_LOG, columnName)) {
            if (resultSet.next()) {
                return true;
            }
        }
        try (ResultSet resultSet = dbMetaData.getColumns(connection.getCatalog(), null, TABLE_JOB_STATUS_TRACE_LOG.toLowerCase(Locale.ROOT), columnName)) {
            return resultSet.next();
        }
    }
    
    private void createJobExecutionTable(final Connection connection) throws SQLException {
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getCreateTableForJobExecutionLog())) {
            preparedStatement.execute();
        }
    }
    
    private void createJobStatusTraceTable(final Connection connection) throws SQLException {
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getCreateTableForJobStatusTraceLog())) {
            preparedStatement.execute();
        }
    }
    
    private void createTaskIdAndStateIndex(final Connection connection) throws SQLException {
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getCreateIndexForTaskIdStateIndex())) {
            preparedStatement.execute();
        }
    }
    
    /**
     * Add job execution event.
     * 
     * <p>
     * The start and complete events of the same job execution may arrive concurrently and out of order, so they are serialized by job execution ID.
     * If the complete event arrives first, it inserts the whole record, and the start event arriving later is skipped.
     * </p>
     * 
     * @param event job execution event
     * @return add success or not
     */
    public boolean addJobExecutionEvent(final JobExecutionEvent event) {
        synchronized (getJobExecutionEventLock(event.getId())) {
            return null == event.getCompleteTime() ? addJobExecutionStartEvent(event) : addJobExecutionCompleteEvent(event);
        }
    }
    
    private Object getJobExecutionEventLock(final String jobExecutionId) {
        return jobExecutionEventLocks[Math.floorMod(jobExecutionId.hashCode(), jobExecutionEventLocks.length)];
    }
    
    private boolean addJobExecutionStartEvent(final JobExecutionEvent event) {
        if (null != completedBeforeStartIds.asMap().remove(event.getId())) {
            return true;
        }
        try (
                Connection connection = getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getInsertForJobExecutionLog())) {
            preparedStatement.setString(1, event.getId());
            setText(preparedStatement, 2, event.getJobName());
            setText(preparedStatement, 3, event.getTaskId());
            setText(preparedStatement, 4, event.getHostname());
            preparedStatement.setString(5, event.getIp());
            preparedStatement.setInt(6, event.getShardingItem());
            preparedStatement.setString(7, event.getSource().toString());
            preparedStatement.setBoolean(8, event.isSuccess());
            preparedStatement.setTimestamp(9, new Timestamp(event.getStartTime().getTime()));
            preparedStatement.execute();
            return true;
        } catch (final SQLException ex) {
            if (tracingStorageDatabaseType.isDuplicateRecord(ex)) {
                return true;
            }
            // TODO log failure directly to output log, consider to be configurable in the future
            log.error(ex.getMessage());
            return false;
        }
    }
    
    private boolean addJobExecutionCompleteEvent(final JobExecutionEvent event) {
        try (Connection connection = getConnection()) {
            if (updateJobExecutionCompleteEvent(connection, event)) {
                return true;
            }
            if (insertJobExecutionCompleteEventIfAbsent(connection, event)) {
                completedBeforeStartIds.put(event.getId(), true);
                return true;
            }
            return updateJobExecutionCompleteEvent(connection, event);
        } catch (final SQLException ex) {
            // TODO log failure directly to output log, consider to be configurable in the future
            log.error(ex.getMessage());
            return false;
        }
    }
    
    private boolean updateJobExecutionCompleteEvent(final Connection connection, final JobExecutionEvent event) throws SQLException {
        return event.isSuccess() ? updateJobExecutionEventWhenSuccess(connection, event) : updateJobExecutionEventWhenFailure(connection, event);
    }
    
    private boolean updateJobExecutionEventWhenSuccess(final Connection connection, final JobExecutionEvent event) throws SQLException {
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getUpdateForJobExecutionLog())) {
            preparedStatement.setBoolean(1, event.isSuccess());
            preparedStatement.setTimestamp(2, new Timestamp(event.getCompleteTime().getTime()));
            preparedStatement.setString(3, event.getId());
            return preparedStatement.executeUpdate() > 0;
        }
    }
    
    private boolean updateJobExecutionEventWhenFailure(final Connection connection, final JobExecutionEvent event) throws SQLException {
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getUpdateForJobExecutionLogForFailure())) {
            preparedStatement.setBoolean(1, event.isSuccess());
            preparedStatement.setTimestamp(2, new Timestamp(event.getCompleteTime().getTime()));
            setText(preparedStatement, 3, toStorableText(event.getFailureCause()));
            preparedStatement.setString(4, event.getId());
            return preparedStatement.executeUpdate() > 0;
        }
    }
    
    private boolean insertJobExecutionCompleteEventIfAbsent(final Connection connection, final JobExecutionEvent event) throws SQLException {
        try {
            if (event.isSuccess()) {
                insertJobExecutionEventWhenSuccess(connection, event);
            } else {
                insertJobExecutionEventWhenFailure(connection, event);
            }
            return true;
        } catch (final SQLException ex) {
            if (tracingStorageDatabaseType.isDuplicateRecord(ex)) {
                return false;
            }
            throw ex;
        }
    }
    
    private void insertJobExecutionEventWhenSuccess(final Connection connection, final JobExecutionEvent event) throws SQLException {
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getInsertForJobExecutionLogForComplete())) {
            preparedStatement.setString(1, event.getId());
            setText(preparedStatement, 2, event.getJobName());
            setText(preparedStatement, 3, event.getTaskId());
            setText(preparedStatement, 4, event.getHostname());
            preparedStatement.setString(5, event.getIp());
            preparedStatement.setInt(6, event.getShardingItem());
            preparedStatement.setString(7, event.getSource().toString());
            preparedStatement.setBoolean(8, event.isSuccess());
            preparedStatement.setTimestamp(9, new Timestamp(event.getStartTime().getTime()));
            preparedStatement.setTimestamp(10, new Timestamp(event.getCompleteTime().getTime()));
            preparedStatement.execute();
        }
    }
    
    private void insertJobExecutionEventWhenFailure(final Connection connection, final JobExecutionEvent event) throws SQLException {
        try (PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getInsertForJobExecutionLogForFailure())) {
            preparedStatement.setString(1, event.getId());
            setText(preparedStatement, 2, event.getJobName());
            setText(preparedStatement, 3, event.getTaskId());
            setText(preparedStatement, 4, event.getHostname());
            preparedStatement.setString(5, event.getIp());
            preparedStatement.setInt(6, event.getShardingItem());
            preparedStatement.setString(7, event.getSource().toString());
            setText(preparedStatement, 8, toStorableText(event.getFailureCause()));
            preparedStatement.setBoolean(9, event.isSuccess());
            preparedStatement.setTimestamp(10, new Timestamp(event.getStartTime().getTime()));
            preparedStatement.execute();
        }
        // The insert statement of a failure has no complete time, set it afterwards to keep the SQL files of other database types working.
        updateJobExecutionEventWhenFailure(connection, event);
    }
    
    /**
     * Add job status trace event.
     * 
     * @param event job status trace event
     * @return add success or not
     */
    public boolean addJobStatusTraceEvent(final JobStatusTraceEvent event) {
        boolean result = false;
        try (
                Connection connection = getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getInsertForJobStatusTraceLog())) {
            preparedStatement.setString(1, event.getId());
            setText(preparedStatement, 2, event.getJobName());
            setText(preparedStatement, 3, getOriginalTaskId(event));
            setText(preparedStatement, 4, event.getTaskId());
            preparedStatement.setString(5, event.getSlaveId());
            preparedStatement.setString(6, event.getExecutionType().name());
            preparedStatement.setString(7, getShardingItems(event));
            preparedStatement.setString(8, event.getState().toString());
            setText(preparedStatement, 9, toStorableText(event.getMessage()));
            preparedStatement.setTimestamp(10, new Timestamp(event.getCreationTime().getTime()));
            preparedStatement.execute();
            result = true;
        } catch (final SQLException ex) {
            if (tracingStorageDatabaseType.isDuplicateRecord(ex)) {
                return true;
            }
            // TODO log failure directly to output log, consider to be configurable in the future
            log.error(ex.getMessage());
        }
        return result;
    }
    
    private String getOriginalTaskId(final JobStatusTraceEvent event) {
        // The original task of a task without a previous one is itself. Never persist an empty string, because Oracle regards it as NULL, which a NOT NULL column rejects.
        return Strings.isNullOrEmpty(event.getOriginalTaskId()) ? event.getTaskId() : event.getOriginalTaskId();
    }
    
    private String getShardingItems(final JobStatusTraceEvent event) {
        // An instance without any sharding item has an empty string here, which Oracle regards as NULL as well.
        return Strings.isNullOrEmpty(event.getShardingItems()) ? "[]" : event.getShardingItems();
    }
    
    // Only for the columns which may hold any character. The others hold ASCII, and an ID bound as a national character string would have to be converted.
    private void setText(final PreparedStatement preparedStatement, final int parameterIndex, final String value) throws SQLException {
        if (tracingStorageDatabaseType.isNationalCharacterStringRequired()) {
            try {
                preparedStatement.setNString(parameterIndex, value);
                return;
                // CHECKSTYLE:OFF
            } catch (final AbstractMethodError | SQLException | RuntimeException ignored) {
                // CHECKSTYLE:ON
                // Drivers older than JDBC 4.0, such as jTDS, do not implement it, and a connection pool or a proxy around them may wrap the error in an exception.
                // A failure for another reason, such as a closed connection, is thrown by setString again.
            }
        }
        preparedStatement.setString(parameterIndex, value);
    }
    
    private String toStorableText(final String str) {
        return truncateString(null == str || tracingStorageDatabaseType.isNulCharacterSupported() ? str : str.replace('\0', NUL_REPLACEMENT));
    }
    
    private String truncateString(final String str) {
        if (Strings.isNullOrEmpty(str)) {
            return str;
        }
        if (textLengthInBytes) {
            return truncateByUtf8Bytes(str, 4000);
        }
        return str.length() > 4000 ? str.substring(0, 4000) : str;
    }
    
    private String truncateByUtf8Bytes(final String str, final int maxBytes) {
        int bytes = 0;
        int index = 0;
        while (index < str.length()) {
            int codePoint = str.codePointAt(index);
            bytes += codePoint < 0x80 ? 1 : codePoint < 0x800 ? 2 : codePoint < 0x10000 ? 3 : 4;
            if (bytes > maxBytes) {
                return str.substring(0, index);
            }
            index += Character.charCount(codePoint);
        }
        return str;
    }
    
    private interface Creation {
        
        void run() throws SQLException;
    }
    
    private interface ExistenceCheck {
        
        boolean exists() throws SQLException;
    }
}
