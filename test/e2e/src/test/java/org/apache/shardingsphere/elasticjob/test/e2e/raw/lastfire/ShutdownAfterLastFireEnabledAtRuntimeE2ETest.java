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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.lastfire;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureJobImpl;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class ShutdownAfterLastFireEnabledAtRuntimeE2ETest extends BaseLastFireE2ETest {
    
    ShutdownAfterLastFireEnabledAtRuntimeE2ETest() {
        super(new E2EFixtureJobImpl());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 1).cron(OneShotCron.NEVER_FIRING).overwrite(true).build();
    }
    
    @Test
    void assertJobIsShutdownAfterLastFireOnceEnabledInRegistryCenter() throws InterruptedException {
        String configPath = "/" + getJobName() + "/config";
        // The fire time is set first, so that the configuration read below holds its CRON expression. A configuration written with the NEVER_FIRING
        // expression would reschedule the job to it, and the job would never fire.
        setOneShotFireTime(8);
        JobConfigurationPOJO jobConfig = YamlEngine.unmarshal(getRegistryCenter().get(configPath), JobConfigurationPOJO.class);
        assertNull(jobConfig.getShutdownAfterLastFire());
        jobConfig.setShutdownAfterLastFire(true);
        getRegistryCenter().update(configPath, YamlEngine.marshal(jobConfig));
        assertFalse(JobRegistry.getInstance().isShutdown(getJobName()));
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(getJobName()));
    }
}
