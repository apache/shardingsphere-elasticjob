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

package org.apache.shardingsphere.elasticjob.kernel.internal.dependency;

import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;

/**
 * Dependency node.
 *
 * <p>
 * A job keeps the completed rounds of its sharding items, which its downstream jobs read, and the rounds its sharding items have consumed.
 * It also keeps the downstream jobs it notifies, and the trigger which its upstream jobs write to notify it.
 * </p>
 */
public final class DependencyNode {
    
    private static final String ROOT = "dependency";
    
    private static final String COMPLETED = ROOT + "/completed/%s";
    
    private static final String CONSUMED = ROOT + "/consumed/%s";
    
    private static final String GENERATION = ROOT + "/generation";
    
    private static final String DOWNSTREAMS = ROOT + "/downstreams";
    
    private static final String DOWNSTREAM = DOWNSTREAMS + "/%s";
    
    private static final String TRIGGER = ROOT + "/trigger";
    
    private final JobNodePath jobNodePath;
    
    public DependencyNode(final String jobName) {
        jobNodePath = new JobNodePath(jobName);
    }
    
    /**
     * Is trigger path.
     *
     * @param path path
     * @return is trigger path or not
     */
    public boolean isTriggerPath(final String path) {
        return path.equals(jobNodePath.getFullPath(TRIGGER));
    }
    
    /**
     * Get the node of the completed round of a sharding item.
     *
     * @param item sharding item
     * @return node of the completed round
     */
    public static String getCompletedNode(final int item) {
        return String.format(COMPLETED, item);
    }
    
    /**
     * Get the node of the round which a sharding item has consumed.
     *
     * @param item sharding item
     * @return node of the consumed round
     */
    public static String getConsumedNode(final int item) {
        return String.format(CONSUMED, item);
    }
    
    /**
     * Get the node of the generation of the consumed rounds, which is renewed when an upstream job is set up again or added.
     *
     * @return node of the generation
     */
    public static String getGenerationNode() {
        return GENERATION;
    }
    
    /**
     * Get the node of the downstream jobs.
     *
     * @return node of the downstream jobs
     */
    public static String getDownstreamsNode() {
        return DOWNSTREAMS;
    }
    
    /**
     * Get the node of a downstream job.
     *
     * @param downstreamJobName name of the downstream job
     * @return node of the downstream job
     */
    public static String getDownstreamNode(final String downstreamJobName) {
        return String.format(DOWNSTREAM, downstreamJobName);
    }
    
    /**
     * Get the trigger node, which an upstream job writes to notify a downstream job.
     *
     * @return trigger node
     */
    public static String getTriggerNode() {
        return TRIGGER;
    }
}
