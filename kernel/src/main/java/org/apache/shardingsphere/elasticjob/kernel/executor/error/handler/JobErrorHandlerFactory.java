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

import com.google.common.base.Preconditions;
import com.google.common.base.Splitter;
import com.google.common.base.Strings;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandlerPropertiesValidator;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/**
 * Job error handler factory.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JobErrorHandlerFactory {
    
    private static final char TYPE_SEPARATOR = ',';
    
    /**
     * Parse job error handler types.
     *
     * <p>
     * Multiple types are separated by commas. Spaces around the types and empty types are ignored.
     * A type that is configured more than once, ignoring case, is rejected with {@link IllegalArgumentException}.
     * </p>
     *
     * @param jobErrorHandlerType job error handler type, multiple types are separated by commas
     * @return job error handler types in the declared order, empty if no type is configured
     */
    public static List<String> parseTypes(final String jobErrorHandlerType) {
        List<String> result = Splitter.on(TYPE_SEPARATOR).trimResults().omitEmptyStrings().splitToList(Strings.nullToEmpty(jobErrorHandlerType));
        Set<String> existedTypes = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String each : result) {
            // Not a JobConfigurationException, which a job treats as its configuration being removed and silently skips the execution.
            Preconditions.checkArgument(existedTypes.add(each), "Job error handler type `%s` is configured more than once in `%s`.", each, jobErrorHandlerType);
        }
        return result;
    }
    
    /**
     * Create job error handler.
     *
     * <p>
     * The default job error handler is created if no type is specified, and the job error handler of the type is returned directly if only one type is specified.
     * Otherwise, the job error handlers are combined into {@link CompositeJobErrorHandler} in the declared order.
     * </p>
     *
     * @param types job error handler types, see {@link #parseTypes(String)}
     * @param props job properties
     * @return job error handler
     */
    public static JobErrorHandler newInstance(final List<String> types, final Properties props) {
        if (types.isEmpty()) {
            return TypedSPILoader.getService(JobErrorHandler.class, null, props);
        }
        if (1 == types.size()) {
            return TypedSPILoader.getService(JobErrorHandler.class, types.get(0), props);
        }
        List<JobErrorHandler> handlers = new ArrayList<>(types.size());
        try {
            for (String each : types) {
                handlers.add(TypedSPILoader.getService(JobErrorHandler.class, each, props));
            }
            // CHECKSTYLE:OFF
        } catch (final Throwable ex) {
            // CHECKSTYLE:ON
            new CompositeJobErrorHandler(handlers).close();
            throw ex;
        }
        return new CompositeJobErrorHandler(handlers);
    }
    
    /**
     * Validate job properties by the validator of each job error handler type.
     *
     * <p>
     * The type that has no validator is skipped.
     * </p>
     *
     * @param jobErrorHandlerType job error handler type, multiple types are separated by commas
     * @param props job properties
     */
    public static void validateProperties(final String jobErrorHandlerType, final Properties props) {
        for (String each : parseTypes(jobErrorHandlerType)) {
            TypedSPILoader.findService(JobErrorHandlerPropertiesValidator.class, each, props).ifPresent(validator -> validator.validate(props));
        }
    }
}
