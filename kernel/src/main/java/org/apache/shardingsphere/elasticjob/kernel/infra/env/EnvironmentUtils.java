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

package org.apache.shardingsphere.elasticjob.kernel.infra.env;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.Optional;
import java.util.function.Function;

/**
 * Environment utility.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class EnvironmentUtils {
    
    private static volatile Function<String, String> environmentVariableReader = System::getenv;
    
    /**
     * Find setting from system property first, and then from environment variable.
     *
     * @param systemPropertyName system property name
     * @param environmentVariableName environment variable name
     * @return trimmed value of the system property if it is not blank, otherwise trimmed value of the environment variable if it is not blank
     */
    public static Optional<String> findSetting(final String systemPropertyName, final String environmentVariableName) {
        Optional<String> result = trimToOptional(System.getProperty(systemPropertyName));
        return result.isPresent() ? result : trimToOptional(environmentVariableReader.apply(environmentVariableName));
    }
    
    private static Optional<String> trimToOptional(final String value) {
        return Optional.ofNullable(value).map(String::trim).filter(each -> !each.isEmpty());
    }
    
    /**
     * Set environment variable reader, only for tests.
     *
     * @param environmentVariableReader environment variable reader
     */
    static void setEnvironmentVariableReader(final Function<String, String> environmentVariableReader) {
        EnvironmentUtils.environmentVariableReader = environmentVariableReader;
    }
}
