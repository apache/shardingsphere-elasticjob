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

package org.apache.shardingsphere.elasticjob.kernel.internal.context;

import com.google.common.base.Preconditions;
import com.google.common.base.Splitter;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.apache.shardingsphere.elasticjob.spi.executor.ExecutionType;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Task runtime context.
 */
@Getter
@EqualsAndHashCode(of = "id")
@ToString(of = "id")
public final class TaskContext {
    
    private static final String DELIMITER = "@-@";
    
    private static final String UNASSIGNED_SLAVE_ID = "unassigned-slave";
    
    private String id;
    
    private final MetaInfo metaInfo;
    
    private final ExecutionType type;
    
    private String slaveId;
    
    @Setter
    private boolean idle;
    
    public TaskContext(final String jobName, final List<Integer> shardingItem, final ExecutionType type) {
        this(jobName, shardingItem, type, UNASSIGNED_SLAVE_ID);
    }
    
    public TaskContext(final String jobName, final List<Integer> shardingItem, final ExecutionType type, final String slaveId) {
        metaInfo = new MetaInfo(jobName, shardingItem);
        this.type = type;
        this.slaveId = slaveId;
        id = String.join(DELIMITER, metaInfo.toString(), type.toString(), slaveId, UUID.randomUUID().toString());
    }
    
    private TaskContext(final String id, final MetaInfo metaInfo, final ExecutionType type, final String slaveId) {
        this.id = id;
        this.metaInfo = metaInfo;
        this.type = type;
        this.slaveId = slaveId;
    }
    
    /**
     * Get task context via task ID.
     *
     * @param id task ID
     * @return task context
     */
    public static TaskContext from(final String id) {
        String[] result = id.split(DELIMITER);
        Preconditions.checkState(5 == result.length);
        return new TaskContext(id, MetaInfo.from(result[0] + DELIMITER + result[1]), ExecutionType.valueOf(result[2]), result[3]);
    }
    
    /**
     * Get unassigned task ID before job execute.
     *
     * @param id task ID
     * @return unassigned task ID before job execute
     */
    public static String getIdForUnassignedSlave(final String id) {
        return id.replaceAll(TaskContext.from(id).getSlaveId(), UNASSIGNED_SLAVE_ID);
    }
    
    /**
     * Set job server ID.
     *
     * @param slaveId job server ID
     */
    public void setSlaveId(final String slaveId) {
        id = id.replaceAll(this.slaveId, slaveId);
        this.slaveId = slaveId;
    }
    
    /**
     * Get task name.
     *
     * @return task name
     */
    public String getTaskName() {
        return String.join(DELIMITER, metaInfo.toString(), type.toString(), slaveId);
    }
    
    /**
     * Get executor ID.
     *
     * @param appName application name
     * @return executor ID
     */
    public String getExecutorId(final String appName) {
        return String.join(DELIMITER, appName, slaveId);
    }
    
    /**
     * Task meta data.
     */
    @RequiredArgsConstructor
    @Getter
    @EqualsAndHashCode
    public static class MetaInfo {
        
        private static final String SHARDING_ITEMS_DELIMITER = ",";
        
        private static final String SHARDING_ITEMS_RANGE_DELIMITER = "-";
        
        private final String jobName;
        
        private final List<Integer> shardingItems;
        
        /**
         * Get task meta data info via string.
         *
         * @param value task meta data info string
         * @return task meta data info
         */
        public static MetaInfo from(final String value) {
            String[] result = value.split(DELIMITER);
            Preconditions.checkState(1 == result.length || 2 == result.length || 5 == result.length);
            return new MetaInfo(result[0], 1 == result.length || "".equals(result[1])
                    ? Collections.emptyList()
                    : parseShardingItems(result[1]));
        }
        
        private static List<Integer> parseShardingItems(final String value) {
            List<Integer> result = new ArrayList<>();
            for (String each : Splitter.on(SHARDING_ITEMS_DELIMITER).split(value)) {
                // Search from the second character, so that a leading minus sign is not taken as the range delimiter.
                int rangeDelimiterIndex = each.indexOf(SHARDING_ITEMS_RANGE_DELIMITER, 1);
                if (rangeDelimiterIndex < 0) {
                    result.add(Integer.parseInt(each));
                } else {
                    int first = Integer.parseInt(each.substring(0, rangeDelimiterIndex));
                    int last = Integer.parseInt(each.substring(rangeDelimiterIndex + 1));
                    Preconditions.checkState(first <= last, "Invalid sharding items range '%s'.", each);
                    IntStream.rangeClosed(first, last).forEach(result::add);
                }
            }
            return result;
        }
        
        /**
         * Format sharding items in compact form.
         * Sharding items are sorted and deduplicated, and each run of at least three consecutive items is written as a range,
         * for example {@code [0, 1, 2, 3, 5, 7, 8, 9]} is formatted as {@code 0-3,5,7-9}.
         *
         * @param shardingItems sharding items
         * @return sharding items in compact form
         */
        public static String formatShardingItems(final Collection<Integer> shardingItems) {
            List<Integer> sortedShardingItems = shardingItems.stream().distinct().sorted().collect(Collectors.toList());
            List<String> result = new ArrayList<>(sortedShardingItems.size());
            int index = 0;
            while (index < sortedShardingItems.size()) {
                int first = sortedShardingItems.get(index);
                int last = first;
                while (index + 1 < sortedShardingItems.size() && last + 1 == sortedShardingItems.get(index + 1)) {
                    index++;
                    last = sortedShardingItems.get(index);
                }
                result.add(formatConsecutiveShardingItems(first, last));
                index++;
            }
            return String.join(SHARDING_ITEMS_DELIMITER, result);
        }
        
        private static String formatConsecutiveShardingItems(final int first, final int last) {
            if (last - first > 1) {
                return first + SHARDING_ITEMS_RANGE_DELIMITER + last;
            }
            return first == last ? String.valueOf(first) : first + SHARDING_ITEMS_DELIMITER + last;
        }
        
        @Override
        public final String toString() {
            return String.join(DELIMITER, jobName, formatShardingItems(shardingItems));
        }
    }
}
