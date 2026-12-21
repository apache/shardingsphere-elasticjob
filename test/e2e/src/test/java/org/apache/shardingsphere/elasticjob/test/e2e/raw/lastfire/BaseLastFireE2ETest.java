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

import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.JobConfigurationPOJO;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.awaitility.Awaitility;
import org.quartz.CronScheduleBuilder;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

/**
 * Base class of the tests of jobs which are shut down after their last fire.
 *
 * <p>
 * The job is scheduled with a CRON expression which never fires. Each test sets its only fire time with {@link #setOneShotFireTime(int)}
 * once the preconditions which do not depend on the fire time are in place, and before it waits for the fire.
 * The fire time of a one-shot CRON expression is an absolute time, which may pass while the test is still setting up on a slow machine.
 * So the fire time is computed right before the scheduler takes it, and it is computed again if the scheduler does not take it.
 * </p>
 */
abstract class BaseLastFireE2ETest extends BaseE2ETest {
    
    private static final int MAX_FIRE_TIME_REJECTIONS = 10;
    
    private String oneShotCron;
    
    protected BaseLastFireE2ETest(final ElasticJob elasticJob) {
        super(TestType.SCHEDULE, elasticJob);
    }
    
    /**
     * Get the CRON expression of the fire time set by the test.
     *
     * @return CRON expression
     */
    protected final String getOneShotCron() {
        return oneShotCron;
    }
    
    /**
     * Create the CRON expression whose first fire time is the given one.
     *
     * @param firstFireTime first fire time
     * @return CRON expression, or null if the fire times cannot be created from this second on
     */
    protected String createOneShotCron(final LocalDateTime firstFireTime) {
        return OneShotCron.createFiringAt(firstFireTime);
    }
    
    /**
     * Set the fire time of the job, which is the only one of its CRON expression, to the given seconds from now.
     *
     * @param firingAfterSeconds seconds from now to the first fire time
     * @throws InterruptedException if interrupted while waiting for the next second
     */
    protected final void setOneShotFireTime(final int firingAfterSeconds) throws InterruptedException {
        Scheduler scheduler = (Scheduler) ReflectionUtils.getFieldValue(JobRegistry.getInstance().getJobScheduleController(getJobName()), "scheduler");
        int rejections = 0;
        while (rejections < MAX_FIRE_TIME_REJECTIONS) {
            LocalDateTime firstFireTime = LocalDateTime.now().plusSeconds(firingAfterSeconds).withNano(0);
            String cron = createOneShotCron(firstFireTime);
            if (null == cron) {
                Thread.sleep(1000L);
                continue;
            }
            if (setFireTime(scheduler, cron, firstFireTime)) {
                oneShotCron = cron;
                writeCronToConfig(cron);
                return;
            }
            rejections++;
        }
        throw new IllegalStateException(String.format("The scheduler rejected the fire time of job '%s' %d times", getJobName(), MAX_FIRE_TIME_REJECTIONS));
    }
    
    private boolean setFireTime(final Scheduler scheduler, final String cron, final LocalDateTime firstFireTime) {
        TriggerKey triggerKey = TriggerKey.triggerKey(getJobName());
        // The same time zone and misfire handling as the CRON trigger of the job scheduler, so that the job configuration matches the trigger.
        Trigger trigger = TriggerBuilder.newTrigger().withIdentity(triggerKey).withSchedule(
                CronScheduleBuilder.cronSchedule(cron).inTimeZone(TimeZone.getDefault()).withMisfireHandlingInstructionDoNothing()).build();
        try {
            Date actualFirstFireTime = scheduler.rescheduleJob(triggerKey, trigger);
            // The scheduler takes the first fire time after now, which is a later one when the given one has passed.
            return null != actualFirstFireTime && firstFireTime.equals(LocalDateTime.ofInstant(actualFirstFireTime.toInstant(), ZoneId.systemDefault()));
        } catch (final SchedulerException ex) {
            // The scheduler rejects a CRON expression with no fire time left, and the trigger stays as it was.
            return false;
        }
    }
    
    // The job configuration holds the same CRON expression as the trigger, so that a reschedule from the configuration keeps the fire time.
    private void writeCronToConfig(final String cron) {
        String configPath = "/" + getJobName() + "/config";
        JobConfigurationPOJO jobConfig = YamlEngine.unmarshal(getRegistryCenter().get(configPath), JobConfigurationPOJO.class);
        jobConfig.setCron(cron);
        getRegistryCenter().update(configPath, YamlEngine.marshal(jobConfig));
        // A read of a watched path is served from a cache which the watch updates later, so a read right after the update may still return the value before it.
        // The update is waited for to be read back, so that a later read-modify-write of the configuration does not write the NEVER_FIRING expression back.
        Awaitility.await().atMost(10L, TimeUnit.SECONDS).until(() -> cron.equals(YamlEngine.unmarshal(getRegistryCenter().get(configPath), JobConfigurationPOJO.class).getCron()));
    }
}
