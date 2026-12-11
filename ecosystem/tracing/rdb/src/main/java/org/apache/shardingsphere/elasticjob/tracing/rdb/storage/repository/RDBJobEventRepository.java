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
import java.sql.Timestamp;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * RDB job event repository.
 */
@Slf4j
public final class RDBJobEventRepository {
    
    private static final String TABLE_JOB_EXECUTION_LOG = "JOB_EXECUTION_LOG";
    
    private static final String TABLE_JOB_STATUS_TRACE_LOG = "JOB_STATUS_TRACE_LOG";
    
    private static final String TASK_ID_STATE_INDEX = "TASK_ID_STATE_INDEX";
    
    private static final int JOB_EXECUTION_EVENT_LOCK_COUNT = 64;
    
    private static final Map<DataSource, RDBJobEventRepository> STORAGE_MAP = new ConcurrentHashMap<>();
    
    private final DataSource dataSource;
    
    private final TracingStorageDatabaseType tracingStorageDatabaseType;
    
    private final RDBStorageSQLMapper sqlMapper;
    
    private final Object[] jobExecutionEventLocks = Stream.generate(Object::new).limit(JOB_EXECUTION_EVENT_LOCK_COUNT).toArray();
    
    private final Cache<String, Boolean> completedBeforeStartIds = CacheBuilder.newBuilder().maximumSize(10000L).expireAfterWrite(10L, TimeUnit.MINUTES).build();
    
    private RDBJobEventRepository(final DataSource dataSource) throws SQLException {
        this.dataSource = dataSource;
        tracingStorageDatabaseType = getTracingStorageDatabaseType(dataSource);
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
    
    private TracingStorageDatabaseType getTracingStorageDatabaseType(final DataSource dataSource) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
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
        }
        return new DefaultTracingStorageDatabaseType();
    }
    
    private void initTablesAndIndexes() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            createJobExecutionTableAndIndexIfNeeded(connection);
            createJobStatusTraceTableAndIndexIfNeeded(connection);
        }
    }
    
    private void createJobExecutionTableAndIndexIfNeeded(final Connection connection) throws SQLException {
        if (existsTable(connection, TABLE_JOB_EXECUTION_LOG) || existsTable(connection, TABLE_JOB_EXECUTION_LOG.toLowerCase())) {
            return;
        }
        createJobExecutionTable(connection);
    }
    
    private void createJobStatusTraceTableAndIndexIfNeeded(final Connection connection) throws SQLException {
        if (existsTable(connection, TABLE_JOB_STATUS_TRACE_LOG) || existsTable(connection, TABLE_JOB_STATUS_TRACE_LOG.toLowerCase())) {
            return;
        }
        createJobStatusTraceTable(connection);
        createTaskIdIndexIfNeeded(connection);
    }
    
    private boolean existsTable(final Connection connection, final String tableName) throws SQLException {
        DatabaseMetaData dbMetaData = connection.getMetaData();
        try (ResultSet resultSet = dbMetaData.getTables(connection.getCatalog(), null, tableName, new String[]{"TABLE"})) {
            return resultSet.next();
        }
    }
    
    private void createTaskIdIndexIfNeeded(final Connection connection) throws SQLException {
        if (existsIndex(connection, TABLE_JOB_STATUS_TRACE_LOG, TASK_ID_STATE_INDEX) || existsIndex(connection, TABLE_JOB_STATUS_TRACE_LOG.toLowerCase(), TASK_ID_STATE_INDEX.toLowerCase())) {
            return;
        }
        createTaskIdAndStateIndex(connection);
    }
    
    private boolean existsIndex(final Connection connection, final String tableName, final String indexName) throws SQLException {
        DatabaseMetaData dbMetaData = connection.getMetaData();
        try (ResultSet resultSet = dbMetaData.getIndexInfo(connection.getCatalog(), null, tableName, false, false)) {
            while (resultSet.next()) {
                if (indexName.equals(resultSet.getString("INDEX_NAME"))) {
                    return true;
                }
            }
        }
        return false;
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
                Connection connection = dataSource.getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getInsertForJobExecutionLog())) {
            preparedStatement.setString(1, event.getId());
            preparedStatement.setString(2, event.getJobName());
            preparedStatement.setString(3, event.getTaskId());
            preparedStatement.setString(4, event.getHostname());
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
        try (Connection connection = dataSource.getConnection()) {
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
            preparedStatement.setString(3, truncateString(event.getFailureCause()));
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
            preparedStatement.setString(2, event.getJobName());
            preparedStatement.setString(3, event.getTaskId());
            preparedStatement.setString(4, event.getHostname());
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
            preparedStatement.setString(2, event.getJobName());
            preparedStatement.setString(3, event.getTaskId());
            preparedStatement.setString(4, event.getHostname());
            preparedStatement.setString(5, event.getIp());
            preparedStatement.setInt(6, event.getShardingItem());
            preparedStatement.setString(7, event.getSource().toString());
            preparedStatement.setString(8, truncateString(event.getFailureCause()));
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
                Connection connection = dataSource.getConnection();
                PreparedStatement preparedStatement = connection.prepareStatement(sqlMapper.getInsertForJobStatusTraceLog())) {
            preparedStatement.setString(1, UUID.randomUUID().toString());
            preparedStatement.setString(2, event.getJobName());
            preparedStatement.setString(3, getOriginalTaskId(event));
            preparedStatement.setString(4, event.getTaskId());
            preparedStatement.setString(5, event.getSlaveId());
            preparedStatement.setString(6, event.getExecutionType().name());
            preparedStatement.setString(7, getShardingItems(event));
            preparedStatement.setString(8, event.getState().toString());
            preparedStatement.setString(9, truncateString(event.getMessage()));
            preparedStatement.setTimestamp(10, new Timestamp(event.getCreationTime().getTime()));
            preparedStatement.execute();
            result = true;
        } catch (final SQLException ex) {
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
    
    private String truncateString(final String str) {
        if (Strings.isNullOrEmpty(str)) {
            return str;
        }
        if (tracingStorageDatabaseType.isTextLengthInBytes()) {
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
}
