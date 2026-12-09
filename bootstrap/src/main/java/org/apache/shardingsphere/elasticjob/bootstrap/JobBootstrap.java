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
     * Remove job.
     *
     * <p>
     * Shutdown the job of this instance like {@link #shutdown()}, and then remove all the data of the job from the registry center, including its configuration.
     * The other instances of the job shut down by themselves after a delay.
     * An instance which is slow to shut down may write the data of the job again, so a few nodes of the job may be left in the registry center.
     * </p>
     */
    void remove();
}
