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

package org.apache.shardingsphere.elasticjob.kernel.infra.exception;

import lombok.Getter;

import java.util.Locale;

/**
 * Job execution timeout exception.
 *
 * <p>
 * It is handed to the job error handler when a sharding item is still running after the execution timeout.
 * Its stack trace is the stack trace of the thread executing the sharding item at the moment the timeout elapsed, which shows where the job was stuck.
 * </p>
 */
@Getter
public final class JobExecutionTimeoutException extends RuntimeException {
    
    private static final long serialVersionUID = 4610383285215209353L;
    
    private final int shardingItem;
    
    private final long timeoutMillis;
    
    public JobExecutionTimeoutException(final String jobName, final int shardingItem, final long timeoutMillis) {
        super(String.format(Locale.ROOT, "Execution of sharding item %d of job '%s' timed out after %d milliseconds.", shardingItem, jobName, timeoutMillis));
        this.shardingItem = shardingItem;
        this.timeoutMillis = timeoutMillis;
    }
}
