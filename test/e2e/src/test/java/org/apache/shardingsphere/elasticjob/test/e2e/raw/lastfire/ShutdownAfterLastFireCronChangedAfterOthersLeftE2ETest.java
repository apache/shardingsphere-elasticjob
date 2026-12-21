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
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.quartz.CronTrigger;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerKey;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ShutdownAfterLastFireCronChangedAfterOthersLeftE2ETest extends BaseLastFireE2ETest {
    
    private static final String OTHER_SERVER_IP = "10.0.0.2";
    
    private static final String OTHER_INSTANCE_ID = OTHER_SERVER_IP + "@-@finished";
    
    ShutdownAfterLastFireCronChangedAfterOthersLeftE2ETest() {
        super(new BlockingFirstExecutionJob());
    }
    
    @Override
    protected JobConfiguration getJobConfiguration(final String jobName) {
        return JobConfiguration.newBuilder(jobName, 2).cron(OneShotCron.NEVER_FIRING).shutdownAfterLastFire(true).overwrite(true).build();
    }
    
    @Test
    void assertExecuteItemsOfFinishedInstanceUnderNewCron() throws InterruptedException {
        registerOtherInstance();
        setOneShotFireTime(5);
        BlockingFirstExecutionJob job = (BlockingFirstExecutionJob) getElasticJob();
        assertTrue(job.awaitFirstExecutionStarted());
        final int otherItem = 1 - job.getExecutedItems().get(0);
        finishAndLeaveOtherInstance();
        // The removal is waited to be read back before the CRON expression changes, because the listener of the change reads the instances.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> null == getRegistryCenter().get(getJobPath("instances/" + OTHER_INSTANCE_ID)));
        changeCron("0/1 * * * * ?");
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> "0/1 * * * * ?".equals(getScheduledCron()));
        job.releaseFirstExecution();
        Awaitility.await().atMost(20L, TimeUnit.SECONDS).until(() -> job.getExecutedItems().size() >= 5);
        assertTrue(job.getExecutedItems().contains(otherItem), "Item " + otherItem + " is never executed under the new CRON expression: " + job.getExecutedItems());
    }
    
    private String getScheduledCron() throws SchedulerException {
        Scheduler scheduler = (Scheduler) ReflectionUtils.getFieldValue(JobRegistry.getInstance().getJobScheduleController(getJobName()), "scheduler");
        return ((CronTrigger) scheduler.getTrigger(TriggerKey.triggerKey(getJobName()))).getCronExpression();
    }
    
    private void registerOtherInstance() {
        getRegistryCenter().persist(getJobPath("servers/" + OTHER_SERVER_IP), "ENABLED");
        getRegistryCenter().persist(getJobPath("instances/" + OTHER_INSTANCE_ID), "jobInstanceId: " + OTHER_INSTANCE_ID + "\nserverIp: " + OTHER_SERVER_IP + "\n");
    }
    
    // The same as what the other instance does when it is shut down after executing the last fire.
    private void finishAndLeaveOtherInstance() {
        getRegistryCenter().persist(getJobPath("leader/sharding/finished/" + OTHER_INSTANCE_ID), getOneShotCron());
        getRegistryCenter().remove(getJobPath("instances/" + OTHER_INSTANCE_ID));
    }
    
    private void changeCron(final String cron) {
        String configPath = getJobPath("config");
        JobConfigurationPOJO jobConfig = YamlEngine.unmarshal(getRegistryCenter().get(configPath), JobConfigurationPOJO.class);
        jobConfig.setCron(cron);
        getRegistryCenter().update(configPath, YamlEngine.marshal(jobConfig));
    }
    
    private String getJobPath(final String node) {
        return "/" + getJobName() + "/" + node;
    }
}
