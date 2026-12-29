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

import lombok.Getter;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.spi.executor.error.handler.JobErrorHandler;

import java.io.Closeable;
import java.util.List;
import java.util.Properties;

/**
 * Job error handler reloader.
 */
public final class JobErrorHandlerReloader implements Closeable {
    
    private List<String> types;
    
    private Properties props;
    
    @Getter
    private JobErrorHandler jobErrorHandler;
    
    public JobErrorHandlerReloader(final JobConfiguration jobConfig) {
        init(JobErrorHandlerFactory.parseTypes(jobConfig.getJobErrorHandlerType()), jobConfig.getProps());
    }
    
    /**
     * Reload if necessary.
     *
     * @param jobConfig job configuration
     */
    public synchronized void reloadIfNecessary(final JobConfiguration jobConfig) {
        List<String> newTypes = JobErrorHandlerFactory.parseTypes(jobConfig.getJobErrorHandlerType());
        if (types.equals(newTypes) && props.equals(jobConfig.getProps())) {
            return;
        }
        JobErrorHandler oldJobErrorHandler = jobErrorHandler;
        init(newTypes, jobConfig.getProps());
        oldJobErrorHandler.close();
    }
    
    /**
     * Create the job error handler again, after it has been closed.
     *
     * @param jobConfig job configuration
     */
    public synchronized void reopen(final JobConfiguration jobConfig) {
        init(JobErrorHandlerFactory.parseTypes(jobConfig.getJobErrorHandlerType()), jobConfig.getProps());
    }
    
    private void init(final List<String> newTypes, final Properties newProps) {
        jobErrorHandler = JobErrorHandlerFactory.newInstance(newTypes, newProps);
        types = newTypes;
        props = newProps;
    }
    
    @Override
    public void close() {
        jobErrorHandler.close();
    }
}
