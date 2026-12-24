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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Records of the job instances which executed a job, kept in the registry center so that the test and the job instances of other JVMs share them.
 *
 * <p>The records are never removed or decreased, so a test can use them to prove that a job instance did not execute the job at all.</p>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class E2EFixtureJobRecords {
    
    private static final String ROOT = "/e2e-job-records";
    
    /**
     * Record that a job instance has executed a sharding item.
     *
     * @param regCenter registry center
     * @param jobName job name
     * @param instanceName name of the job instance, which is chosen by the test
     * @param item sharding item
     * @param times how many times the job instance has executed the sharding item
     */
    public static void recordExecution(final CoordinatorRegistryCenter regCenter, final String jobName, final String instanceName, final int item, final int times) {
        regCenter.persist(String.join("/", ROOT, jobName, "executions", instanceName, String.valueOf(item)), String.valueOf(times));
        regCenter.persist(String.join("/", ROOT, jobName, "last-executors", String.valueOf(item)), instanceName);
    }
    
    /**
     * Record the ID of the job instance, which is known when the job instance is online.
     *
     * @param regCenter registry center
     * @param jobName job name
     * @param instanceName name of the job instance, which is chosen by the test
     * @param jobInstanceId job instance ID
     */
    public static void recordJobInstanceId(final CoordinatorRegistryCenter regCenter, final String jobName, final String instanceName, final String jobInstanceId) {
        regCenter.persist(String.join("/", ROOT, jobName, "job-instance-ids", instanceName), jobInstanceId);
    }
    
    /**
     * Get the ID of the job instance.
     *
     * @param regCenter registry center
     * @param jobName job name
     * @param instanceName name of the job instance, which is chosen by the test
     * @return job instance ID, or null if the job instance has not recorded it yet
     */
    public static String getJobInstanceId(final CoordinatorRegistryCenter regCenter, final String jobName, final String instanceName) {
        return regCenter.getDirectly(String.join("/", ROOT, jobName, "job-instance-ids", instanceName));
    }
    
    /**
     * Remove the records of every job, as the registry center is shared by the tests and the records are not part of any job.
     *
     * @param regCenter registry center
     */
    public static void clear(final CoordinatorRegistryCenter regCenter) {
        regCenter.remove(ROOT);
    }
    
    /**
     * Get how many times each job instance has executed the job.
     *
     * @param regCenter registry center
     * @param jobName job name
     * @return how many times each job instance has executed the job, which holds no job instance that has not executed it
     */
    public static Map<String, Integer> getExecutionTimes(final CoordinatorRegistryCenter regCenter, final String jobName) {
        Map<String, Integer> result = new HashMap<>();
        String executionsRoot = String.join("/", ROOT, jobName, "executions");
        for (String instanceName : regCenter.getChildrenKeys(executionsRoot)) {
            int times = 0;
            for (String item : regCenter.getChildrenKeys(executionsRoot + "/" + instanceName)) {
                String itemTimes = regCenter.getDirectly(executionsRoot + "/" + instanceName + "/" + item);
                times += null == itemTimes ? 0 : Integer.parseInt(itemTimes);
            }
            if (0 < times) {
                result.put(instanceName, times);
            }
        }
        return result;
    }
    
    /**
     * Get the job instances which have executed the job.
     *
     * @param regCenter registry center
     * @param jobName job name
     * @return names of the job instances which have executed the job
     */
    public static Set<String> getExecutedInstanceNames(final CoordinatorRegistryCenter regCenter, final String jobName) {
        return new TreeSet<>(getExecutionTimes(regCenter, jobName).keySet());
    }
    
    /**
     * Get the job instance which has executed each sharding item last.
     *
     * @param regCenter registry center
     * @param jobName job name
     * @return name of the job instance which has executed each sharding item last, which holds no sharding item that has not been executed
     */
    public static Map<Integer, String> getLastExecutors(final CoordinatorRegistryCenter regCenter, final String jobName) {
        Map<Integer, String> result = new TreeMap<>();
        String lastExecutorsRoot = String.join("/", ROOT, jobName, "last-executors");
        for (String item : regCenter.getChildrenKeys(lastExecutorsRoot)) {
            String instanceName = regCenter.getDirectly(lastExecutorsRoot + "/" + item);
            if (null != instanceName) {
                result.put(Integer.parseInt(item), instanceName);
            }
        }
        return result;
    }
}
