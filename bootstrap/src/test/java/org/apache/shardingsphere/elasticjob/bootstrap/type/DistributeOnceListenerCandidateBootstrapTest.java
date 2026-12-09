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

package org.apache.shardingsphere.elasticjob.bootstrap.type;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.JobBootstrap;
import org.apache.shardingsphere.elasticjob.bootstrap.type.fixture.CountingSimpleJob;
import org.apache.shardingsphere.elasticjob.bootstrap.type.fixture.RecordingDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.util.EmbedTestingServer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;

/**
 * Verifies that a distribute once listener passed in to the bootstrap is given the guarantee service, and works with the jobs it serves.
 *
 * <p>
 * It runs with ZooKeeper because the guarantee nodes of a distribute once listener need the parent nodes that are created implicitly by ZooKeeper.
 * </p>
 */
class DistributeOnceListenerCandidateBootstrapTest {
    
    private static final EmbedTestingServer EMBED_TESTING_SERVER = new EmbedTestingServer();
    
    private static ZookeeperRegistryCenter regCenter;
    
    private final Queue<JobBootstrap> bootstraps = new ConcurrentLinkedQueue<>();
    
    private final List<String> records = new CopyOnWriteArrayList<>();
    
    @BeforeAll
    static void init() {
        EMBED_TESTING_SERVER.start();
        regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration(EMBED_TESTING_SERVER.getConnectionString(), DistributeOnceListenerCandidateBootstrapTest.class.getSimpleName()));
        regCenter.init();
    }
    
    @AfterAll
    static void tearDownAll() {
        regCenter.close();
    }
    
    @AfterEach
    void tearDown() {
        bootstraps.forEach(JobBootstrap::shutdown);
    }
    
    @Test
    void assertCandidateIsCalledOnceAtLastStartedAndLastCompleted() {
        OneOffJobBootstrap bootstrap = register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration("distribute_once_job", 1),
                Collections.singletonList(new RecordingDistributeOnceElasticJobListener("distributeListener", records))));
        bootstrap.execute();
        awaitRecord("distributeListener:last-completed:distribute_once_job");
        assertThat(records, contains("distributeListener:last-started:distribute_once_job", "distributeListener:last-completed:distribute_once_job"));
    }
    
    @Test
    void assertCandidatesOfEachJobAreCalledForTheirOwnJob() {
        for (String each : new String[]{"distribute_once_job_a", "distribute_once_job_b"}) {
            RecordingDistributeOnceElasticJobListener candidate = new RecordingDistributeOnceElasticJobListener("distributeListener", records);
            register(new OneOffJobBootstrap(regCenter, new CountingSimpleJob(), createJobConfiguration(each, 1), Collections.singletonList(candidate))).execute();
        }
        awaitRecord("distributeListener:last-completed:distribute_once_job_a");
        awaitRecord("distributeListener:last-completed:distribute_once_job_b");
        assertThat(records.stream().filter(each -> each.contains("last-started")).count(), is(2L));
    }
    
    private <T extends JobBootstrap> T register(final T bootstrap) {
        bootstraps.add(bootstrap);
        return bootstrap;
    }
    
    private JobConfiguration createJobConfiguration(final String jobName, final int shardingTotalCount) {
        return JobConfiguration.newBuilder(jobName, shardingTotalCount).overwrite(true).jobListenerTypes("distributeListener").build();
    }
    
    private void awaitRecord(final String expected) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> records.contains(expected));
    }
}
