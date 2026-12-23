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

package org.apache.shardingsphere.elasticjob.api;

/**
 * Job dependency mode, which decides how the completed rounds of the upstream jobs gate a job which depends on them.
 */
public enum JobDependencyMode {
    
    /**
     * A round is ready once every sharding item of every upstream job has completed it.
     * The sharding items of the job run for a ready round once all of them are ready, and each of them runs once per round.
     */
    JOB,
    
    /**
     * A round of a sharding item is ready once the sharding item with the same index in every upstream job has completed it,
     * so each sharding item of the job runs as soon as its own upstream sharding items complete.
     * The upstream jobs and the job must have the same sharding total count.
     */
    ITEM
}
