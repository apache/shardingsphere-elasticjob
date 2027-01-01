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

package org.apache.shardingsphere.elasticjob.bootstrap;

/**
 * Job bootstrap.
 */
public interface JobBootstrap {
    
    /**
     * Shutdown job.
     */
    void shutdown();
    
    /**
     * Wait until the executions of the job have ended and their tracing events are written, so that the storage of the events, such as a data source, can be closed.
     *
     * <p>
     * It is to be called after {@link #shutdown()}. It returns at once if the job is not traced, or if it is called by an execution of the job.
     * </p>
     *
     * @param maxWaitMillis max time to wait
     */
    default void awaitTracingEvents(final long maxWaitMillis) {
    }
    
    /**
     * Remove job.
     *
     * <p>
     * Disable the job on all its servers, so that no instance takes new items of it, shutdown the job of this instance like {@link #shutdown()},
     * wait for the running items of the job to finish, shutdown the other instances, and then remove all the data of the job from the registry center,
     * including its configuration.
     * </p>
     *
     * <p>
     * It waits for the running items at most {@code maxWaitMillis} of the job configuration, and then removes the data anyway.
     * The items of the other instances are only waited for if {@code monitorExecution} is enabled. The job may call this method from its own execution.
     * An instance which is slow to shut down may write the data of the job again, so a few nodes of the job may be left in the registry center.
     * Once the job is removed, calling this method again does nothing.
     * </p>
     *
     * <p>
     * The registry center has to be open and available, otherwise this method throws an exception and the data of the job may be left, call it again.
     * </p>
     */
    void remove();
}
