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
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.quartz.CronTrigger;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerKey;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShutdownAfterLastFireCronChangedE2ETest extends BaseE2ETest {
    
    private static final String NEW_CRON = "0/1 * * * * ?";
    
    ShutdownAfterLastFireCronChangedE2ETest() {
        super(TestType.SCHEDULE, new BlockingFirstExecutionJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        // The cron is computed before the job scheduler is created and the job is scheduled in setUp, which takes time on a slow machine,
        // so the only fire time has to be far enough away, otherwise the trigger will never fire by the time it is scheduled.
        return JobConfiguration.newBuilder(jobName, 1).cron(OneShotCron.createFiringAfterSeconds(10)).shutdownAfterLastFire(true).overwrite(true).build();
    }
    
    @Test
    void assertKeepRunningWhenCronIsChangedDuringLastFire() throws InterruptedException {
        BlockingFirstExecutionJob job = (BlockingFirstExecutionJob) getElasticJob();
        assertTrue(job.awaitFirstExecutionStarted());
        changeCron();
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> NEW_CRON.equals(getScheduledCron()));
        job.releaseFirstExecution();
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> job.getExecutedItems().size() >= 3);
        assertFalse(JobRegistry.getInstance().isShutdown(getJobName()));
    }
    
    private void changeCron() {
        String configPath = "/" + getJobName() + "/config";
        JobConfigurationPOJO jobConfig = YamlEngine.unmarshal(getRegistryCenter().get(configPath), JobConfigurationPOJO.class);
        jobConfig.setCron(NEW_CRON);
        getRegistryCenter().update(configPath, YamlEngine.marshal(jobConfig));
    }
    
    private String getScheduledCron() throws SchedulerException {
        Scheduler scheduler = (Scheduler) ReflectionUtils.getFieldValue(JobRegistry.getInstance().getJobScheduleController(getJobName()), "scheduler");
        return ((CronTrigger) scheduler.getTrigger(TriggerKey.triggerKey(getJobName()))).getCronExpression();
    }
}
