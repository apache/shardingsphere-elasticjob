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

package org.apache.shardingsphere.elasticjob.kernel.executor.error.handler;

import com.google.common.base.Throwables;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Composite job error handler.
 *
 * <p>
 * Invoke the job error handlers one by one in the declared order. A handler that fails, including the one that throws on purpose,
 * does not prevent the following handlers from being invoked. After all of them have been invoked, the first failure is thrown
 * and the other failures are added to it as suppressed exceptions.
 * </p>
 *
 * <p>
 * It is created by {@link JobErrorHandlerFactory} when more than one type is configured, and is not registered as a SPI.
 * </p>
 */
@Slf4j
public final class CompositeJobErrorHandler implements JobErrorHandler {
    
    @Getter
    private final List<JobErrorHandler> handlers;
    
    public CompositeJobErrorHandler(final List<JobErrorHandler> handlers) {
        this.handlers = Collections.unmodifiableList(new ArrayList<>(handlers));
    }
    
    @Override
    public void handleException(final String jobName, final Throwable cause) {
        Throwable firstFailure = null;
        for (JobErrorHandler each : handlers) {
            try {
                each.handleException(jobName, cause);
                // CHECKSTYLE:OFF
            } catch (final Throwable ex) {
                // CHECKSTYLE:ON
                if (null == firstFailure) {
                    firstFailure = ex;
                } else if (firstFailure != ex) {
                    firstFailure.addSuppressed(ex);
                }
            }
        }
        if (null != firstFailure) {
            Throwables.throwIfUnchecked(firstFailure);
            throw new JobSystemException(firstFailure);
        }
    }
    
    @Override
    public String getType() {
        return handlers.stream().map(JobErrorHandler::getType).collect(Collectors.joining(","));
    }
    
    @Override
    public void close() {
        for (JobErrorHandler each : handlers) {
            try {
                each.close();
                // CHECKSTYLE:OFF
            } catch (final Throwable ex) {
                // CHECKSTYLE:ON
                log.error("Failed to close job error handler `{}`.", each.getType(), ex);
            }
        }
    }
}
