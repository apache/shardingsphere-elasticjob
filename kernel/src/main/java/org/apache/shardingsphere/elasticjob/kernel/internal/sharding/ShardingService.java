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

package org.apache.shardingsphere.elasticjob.kernel.internal.sharding;

import com.google.common.base.Splitter;
import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.BlockUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.BoundedWaitGuard;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.WaitTimeoutNotifier;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.strategy.JobShardingStrategy;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.election.LeaderService;
import org.apache.shardingsphere.elasticjob.kernel.internal.failover.FailoverNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceNode;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.InstanceService;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Sharding service.
 */
@Slf4j
public final class ShardingService {
    
    // ZooKeeper limits the size of a transaction. An even number keeps the instance node and the fence marker of a sharding item in one transaction.
    private static final int SHARDING_RESULT_TRANSACTION_SIZE = 2000;
    
    private static final int MAX_FENCING_TOKEN_CAS_ATTEMPTS = 100;
    
    // How many times the leader server shards for one call, so that job servers or a job configuration which keep changing do not keep it sharding. The sharding flag is kept for the next fire then.
    private static final int MAX_SHARDING_ROUNDS = 3;
    
    private static final long FAILED_SHARDING_RETRY_WAIT_MILLISECONDS = 1000L;
    
    private static final int MAX_DEFERRED_RECORD_CAS_ATTEMPTS = 100;
    
    // A deferred fire time is added at every fire while the leader server is busy, so the record is bounded to stay well below the default registry center node size.
    // The earliest entries are kept for a queued fire, and the latest entries for the current and next fires. Entries between them are summarized as ranges, so that a
    // queued fire which was trimmed from the middle still keeps the previous sharding result.
    private static final int MAX_DEFERRED_FIRE_TIMES = 64;
    
    private static final String COMMITTED_SHARDING_RESULT_PREFIX = "committed:";
    
    private static final String DEFERRED_FIRE_TIME_SEPARATOR = ",";
    
    private static final char DEFERRED_FIRE_TIME_RANGE_SEPARATOR = '~';
    
    private final String jobName;
    
    private final JobNodeStorage jobNodeStorage;
    
    private final LeaderService leaderService;
    
    private final ConfigurationService configService;
    
    private final InstanceService instanceService;
    
    private final InstanceNode instanceNode;
    
    private final ServerService serverService;
    
    private final ExecutionService executionService;
    
    private final JobNodePath jobNodePath;
    
    // The label of the job which this sharding service has logged as not owned by any job instance, so that it logs it once for each label instead of at every trigger.
    // It only decides whether to log, the sharding info is cleared whenever no job instance has the label.
    private volatile String noEligibleJobInstanceLabel;
    
    // The tolerance of the fire times of this job, which the trigger of the run may give, or which is read from the configuration when a fire time is compared.
    // FireTimeTolerance.UNRESOLVED means that it is not resolved for this call yet.
    private volatile long sameFireTimeToleranceMilliseconds = FireTimeTolerance.UNRESOLVED;
    
    // The deferred record which was in the registry center when this leader server started to shard. A deferral which has been written since keeps the previous result
    // for this fire, whatever its fire time, as another job instance may have fired again and overwritten a record for this fire.
    private String deferredShardingRecordAtStart;
    
    public ShardingService(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.jobName = jobName;
        jobNodeStorage = new JobNodeStorage(regCenter, jobName);
        leaderService = new LeaderService(regCenter, jobName);
        configService = new ConfigurationService(regCenter, jobName);
        instanceService = new InstanceService(regCenter, jobName);
        instanceNode = new InstanceNode(jobName);
        serverService = new ServerService(regCenter, jobName);
        executionService = new ExecutionService(regCenter, jobName);
        jobNodePath = new JobNodePath(jobName);
    }
    
    /**
     * Set resharding flag.
     */
    public void setReshardingFlag() {
        if (!leaderService.isLeaderUntilBlock()) {
            return;
        }
        jobNodeStorage.createJobNodeIfNeeded(ShardingNode.NECESSARY);
    }
    
    /**
     * Set resharding flag, even if the current server is not the leader.
     */
    public void setReshardingFlagDirectly() {
        jobNodeStorage.createJobNodeIfNeeded(ShardingNode.NECESSARY);
    }
    
    /**
     * Set finished flag of the local instance, which has executed the last fire of the CRON expression.
     *
     * <p>
     * Other instances do not reshard when the local instance leaves, so that those which fire later do not execute its sharding items again.
     * </p>
     *
     * @param cron CRON expression whose last fire is executed
     */
    public void setFinishedFlag(final String cron) {
        setFinishedFlag(JobRegistry.getInstance().getJobInstance(jobName).getJobInstanceId(), cron);
    }
    
    /**
     * Set the finished flag of a job instance, also after the job registry has no job instance of the job any more.
     *
     * @param jobInstanceId job instance ID
     * @param cron CRON expression whose last fire has been executed
     */
    public void setFinishedFlag(final String jobInstanceId, final String cron) {
        // Do not create the job again if it has been removed.
        if (jobNodeStorage.isJobRootNodeExisted()) {
            jobNodeStorage.fillJobNode(ShardingNode.getFinishedNode(jobInstanceId), cron);
        }
    }
    
    /**
     * Judge whether the instance has executed the last fire of the current CRON expression.
     *
     * @param jobInstanceId job instance ID
     * @return whether the instance has the finished flag of the current CRON expression
     */
    public boolean isFinished(final String jobInstanceId) {
        String finishedNode = ShardingNode.getFinishedNode(jobInstanceId);
        if (!jobNodeStorage.isJobNodeExisted(finishedNode)) {
            return false;
        }
        String cron = jobNodeStorage.getJobNodeDataDirectly(finishedNode);
        try {
            return null != cron && cron.equalsIgnoreCase(configService.load(true).getCron());
        } catch (final JobConfigurationException ignored) {
            // The job configuration is being removed together with the flag.
            return false;
        }
    }
    
    /**
     * Judge whether an instance which has left without resharding is no longer finished, because the CRON expression has changed since.
     *
     * @return whether the sharding items of such an instance have to be assigned again
     */
    public boolean hasObsoleteFinishedInstance() {
        List<String> onlineInstances = jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT);
        return jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.FINISHED_ROOT).stream().anyMatch(each -> !onlineInstances.contains(each) && !isFinished(each));
    }
    
    /**
     * Judge is need resharding or not.
     * 
     * @return is need resharding or not
     */
    public boolean isNeedSharding() {
        return jobNodeStorage.isJobNodeExisted(ShardingNode.NECESSARY);
    }
    
    /**
     * Sharding if necessary.
     * 
     * <p>
     * Sharding if current job server is leader server;
     * Do not sharding if no available job server. 
     * </p>
     * 
     * <p>
     * A job server which is not the leader server waits for the leader server to complete the sharding.
     * If it is elected as the leader server while it waits, for example because the previous one has gone, it does the sharding by itself.
     * It gives up without sharding if it waits longer than the max wait time of the job configuration, if it is interrupted, or if the job configuration has been removed.
     * A leader server does not shard either if there is no job configuration, because it has been removed or because the registry center returned no data.
     * A job server which cannot run the job, or any job server while no available job server can run it, has no sharding to wait for.
     * </p>
     * 
     * <p>
     * If the sharding strategy cannot be found or throws an exception, the previous sharding result is kept and the sharding flag stays, so that the leader server tries again
     * at its next fire. The job servers which are waiting give it a short time to do so, and then go on with the previous sharding result.
     * A job server which has gone on with the previous sharding result records the scheduled fire time, so the leader server keeps the previous result for that fire too,
     * and another job server which fires late for the same fire goes on with it at once. The leader server tries the sharding strategy again at its next fire.
     * Before the leader server writes a new sharding result, it atomically claims the result for that fire in the same record. A job server which gives up waiting at the same time
     * then sees the claim, waits for the new result instead of going on with the previous one, and both do not run the same sharding item.
     * A job server which gives up waiting because of the max wait time records the deferred fire only if the sharding strategy has failed,
     * so that a healthy but slow sharding still reassigns the items.
     * </p>
     *
     * <p>
     * A job with a label is only sharded to the available job servers which have the label.
     * If there is none, the leader server does not wait for the sharding items which are still running,
     * the sharding items are not assigned to any job server, and the sharding flag is kept for the next job server with the label.
     * </p>
     * 
     * <p>
     * The sharding result removes the sharding flag, also the one which a change has asked for while the leader server sharded.
     * So the leader server shards again at once if the available job servers which can run the job, the sharding total count or the label of the job have changed since,
     * as the job servers which wait for the sharding to complete would otherwise wait for the next fire of the job.
     * The job servers which are waiting keep waiting until the leader server is done, so they do not run a sharding result which is outdated.
     * A job with static sharding does not shard again because of the job servers, and neither does a job server which has finished the last fire of the CRON expression and leaves.
     * The leader server also shards again at once if the fences or the instance nodes it has written are not as it wrote them when it is done, because a failover has claimed
     * a sharding item, the rotation has moved it, or a leader server which has lost the election while it sharded has written next to it.
     * The leader server shards at most three times in a row, and leaves the sharding flag for the next fire if the job still has not settled.
     * The job servers which are waiting then keep waiting for the sharding of the next fire, as they do whenever the sharding flag exists, but at most for the max wait time of the job configuration.
     * </p>
     *
     * <p>
     * The sharding does not cancel a failover. A sharding item which waits for its failover stays flagged, and one which a job server is failing over keeps its fence, so that
     * the failover runs on. The job server which the sharding assigns such an item to skips it while it is being failed over.
     * </p>
     */
    public void shardingIfNecessary() {
        shardingIfNecessary(System.currentTimeMillis());
    }
    
    /**
     * Sharding if necessary for the scheduled fire time.
     *
     * @param scheduledFireTime scheduled fire time in milliseconds
     */
    public void shardingIfNecessary(final long scheduledFireTime) {
        shardingIfNecessary(scheduledFireTime, FireTimeTolerance.UNRESOLVED);
    }
    
    /**
     * Sharding if necessary for the scheduled fire time, with the tolerance which the trigger of the run gives.
     *
     * @param scheduledFireTime scheduled fire time in milliseconds
     * @param sameFireTimeToleranceMilliseconds tolerance of the fire times of the job instances in milliseconds, or {@link FireTimeTolerance#UNRESOLVED}
     */
    public void shardingIfNecessary(final long scheduledFireTime, final long sameFireTimeToleranceMilliseconds) {
        this.sameFireTimeToleranceMilliseconds = sameFireTimeToleranceMilliseconds;
        List<JobInstance> availableJobInstances;
        while (true) {
            availableJobInstances = instanceService.getAvailableJobInstances();
            if (!isNeedSharding() || availableJobInstances.isEmpty()) {
                return;
            }
            if (leaderService.isLeaderUntilBlock()) {
                break;
            }
            if (!isShardedToLocalJobInstance(availableJobInstances) || isDeferredForFire(scheduledFireTime) || !blockUntilShardingCompleted(scheduledFireTime)) {
                return;
            }
        }
        shardAsLeader(availableJobInstances, scheduledFireTime);
    }
    
    // The sharding result removes the sharding flag, also the one which a job instance has set by going online or offline,
    // or which a change of the sharding total count or of the label has set, while the leader was sharding.
    // So the leader checks whether what the sharding is based on has changed since, and shards again at once if so, otherwise the change would be lost until the next one.
    // It checks as well that the fences and the instance nodes which it has written are still as it wrote them. Another leader which has not noticed that it has lost the election may
    // have written a sharding result at the same time, which removes the sharding flag too, and nothing else would make the job sharded again then. A failover which has claimed
    // a sharding item has replaced its fence.
    // The job instances which wait for the sharding to complete wait for the sharding flag too, so setting it again and leaving the sharding to the next fire would make them wait for it.
    // The processing flag is kept until the leader knows that the sharding result is up to date, or has sharded three times, so that they do not run a sharding result which is outdated in between.
    // After the third time the sharding flag, which is set again, keeps them waiting.
    private void shardAsLeader(final List<JobInstance> availableJobInstances, final long scheduledFireTime) {
        List<JobInstance> jobInstances = availableJobInstances;
        boolean processingToRemove = false;
        try {
            clearStaleShardingRecords(scheduledFireTime);
            for (int round = 1; round <= MAX_SHARDING_ROUNDS; round++) {
                if (isDeferredForSharding(scheduledFireTime)) {
                    keepPreviousShardingResultForDeferredFire(scheduledFireTime);
                    return;
                }
                if (round > 1) {
                    jobInstances = instanceService.getAvailableJobInstances();
                    if (jobInstances.isEmpty() || !leaderService.isLeaderUntilBlock()) {
                        return;
                    }
                }
                JobConfiguration jobConfig = loadJobConfigurationIfExisted();
                if (null == jobConfig) {
                    return;
                }
                if (!getEligibleJobInstances(jobInstances, jobConfig.getLabel()).isEmpty()) {
                    waitingOtherShardingItemCompleted();
                    // The job configuration, which includes the label, may have changed while waiting.
                    jobConfig = loadJobConfigurationIfExisted();
                    if (null == jobConfig) {
                        return;
                    }
                }
                List<JobInstance> eligibleJobInstances = getEligibleJobInstances(jobInstances, jobConfig.getLabel());
                if (eligibleJobInstances.isEmpty()) {
                    processingToRemove = true;
                    jobNodeStorage.fillEphemeralJobNode(ShardingNode.PROCESSING, "");
                    clearShardingInfoWithoutEligibleJobInstance(jobConfig);
                    return;
                }
                noEligibleJobInstanceLabel = null;
                log.debug("Job '{}' sharding begin.", jobName);
                // The processing flag is removed even if the registry center fails after it has applied the change which fills it.
                processingToRemove = true;
                jobNodeStorage.fillEphemeralJobNode(ShardingNode.PROCESSING, "");
                if (isDeferredForSharding(scheduledFireTime)) {
                    keepPreviousShardingResultForDeferredFire(scheduledFireTime);
                    return;
                }
                Map<Integer, String> fences = writeShardingResult(jobConfig, eligibleJobInstances, scheduledFireTime);
                if (null == fences) {
                    return;
                }
                removeObsoleteFinishedFlags(jobInstances);
                log.debug("Job '{}' sharding complete.", jobName);
                String reasonToShardAgain = getReasonToShardAgain(jobInstances, jobConfig, fences);
                if (null == reasonToShardAgain) {
                    return;
                }
                setReshardingFlagDirectly();
                logShardingAgain(round, reasonToShardAgain);
            }
        } finally {
            if (processingToRemove) {
                jobNodeStorage.removeJobNodeIfExisted(ShardingNode.PROCESSING);
            }
        }
    }
    
    // The record names the scheduled fire times for which job instances have gone on with the previous sharding result. A later deferral adds its fire time, so a queued
    // fire which an instance has already deferred for keeps its entry. The record stays readable for the job instances whose fire time matches one of the entries within the
    // tolerance. A leader server drops the entries which are older than its fire time by more than the tolerance, so a record which is further off than the tolerance is
    // stale, and the leader server tries the sharding strategy again. The deferred record which is there when the sharding starts is remembered, so that a deferral
    // written while the sharding runs is not taken for a stale record, whatever its fire time.
    // A committed record names the fire for which the leader server has started to write a new sharding result, so that no job instance defers for that fire meanwhile.
    private void clearStaleShardingRecords(final long scheduledFireTime) {
        String deferred = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.DEFERRED);
        deferredShardingRecordAtStart = removeOlderDeferredFireTimes(deferred, scheduledFireTime);
    }
    
    // Keeps the deferred fire times which can match this or a later fire, and removes a committed record or a record with no such fire time left.
    // Returns the record which is kept as the record at the start of the sharding, or null if another job instance has just written or removed it.
    private String removeOlderDeferredFireTimes(final String deferred, final long scheduledFireTime) {
        if (null == deferred) {
            return null;
        }
        if (isCommittedShardingResult(deferred)) {
            if (isRecordedForFire(deferred, scheduledFireTime)) {
                return deferred;
            }
            jobNodeStorage.removeJobNodeIfEquals(ShardingNode.DEFERRED, deferred);
            return null;
        }
        List<DeferredFireTimeEntry> fireTimes = parseRecordedFireTimes(deferred);
        if (null == fireTimes) {
            jobNodeStorage.removeJobNodeIfEquals(ShardingNode.DEFERRED, deferred);
            return null;
        }
        long oldestFireTime = scheduledFireTime - getSameFireTimeToleranceMilliseconds();
        List<DeferredFireTimeEntry> remainingFireTimes = new ArrayList<>(fireTimes.size());
        for (DeferredFireTimeEntry each : fireTimes) {
            if (each.end < oldestFireTime) {
                continue;
            }
            remainingFireTimes.add(new DeferredFireTimeEntry(Math.max(each.start, oldestFireTime), each.end));
        }
        if (remainingFireTimes.isEmpty()) {
            jobNodeStorage.removeJobNodeIfEquals(ShardingNode.DEFERRED, deferred);
            return null;
        }
        String result = formatDeferredFireTimes(boundDeferredFireTimes(remainingFireTimes));
        if (result.equals(deferred)) {
            return deferred;
        }
        return jobNodeStorage.compareAndSetJobNode(ShardingNode.DEFERRED, deferred, result, false) ? result : null;
    }
    
    private long getSameFireTimeToleranceMilliseconds() {
        long result = sameFireTimeToleranceMilliseconds;
        if (result >= 0L) {
            return result;
        }
        result = FireTimeTolerance.fromJobConfiguration(loadJobConfigurationIfExisted());
        sameFireTimeToleranceMilliseconds = result;
        return result;
    }
    
    private boolean isRecordedForFire(final String recordedFireTime, final long scheduledFireTime) {
        List<DeferredFireTimeEntry> fireTimes = parseRecordedFireTimes(recordedFireTime);
        if (null == fireTimes) {
            return false;
        }
        long tolerance = getSameFireTimeToleranceMilliseconds();
        return fireTimes.stream().anyMatch(each -> isSameFireTime(each, scheduledFireTime, tolerance));
    }
    
    private boolean isSameFireTime(final DeferredFireTimeEntry recordedFireTime, final long scheduledFireTime, final long tolerance) {
        return recordedFireTime.start <= scheduledFireTime && scheduledFireTime <= recordedFireTime.end
                || isSameFireTime(recordedFireTime.start, scheduledFireTime, tolerance) || isSameFireTime(recordedFireTime.end, scheduledFireTime, tolerance);
    }
    
    private boolean isSameFireTime(final long recordedFireTime, final long scheduledFireTime, final long tolerance) {
        long difference = recordedFireTime >= scheduledFireTime ? recordedFireTime - scheduledFireTime : scheduledFireTime - recordedFireTime;
        return difference <= tolerance;
    }
    
    private List<DeferredFireTimeEntry> parseRecordedFireTimes(final String recordedValue) {
        if (null == recordedValue || recordedValue.isEmpty()) {
            return null;
        }
        String fireTimes = recordedValue.startsWith(COMMITTED_SHARDING_RESULT_PREFIX) ? recordedValue.substring(COMMITTED_SHARDING_RESULT_PREFIX.length()) : recordedValue;
        List<String> values = Splitter.on(DEFERRED_FIRE_TIME_SEPARATOR).splitToList(fireTimes);
        List<DeferredFireTimeEntry> result = new ArrayList<>(values.size());
        try {
            for (String each : values) {
                int rangeSeparatorIndex = each.indexOf(DEFERRED_FIRE_TIME_RANGE_SEPARATOR);
                if (rangeSeparatorIndex < 0) {
                    long fireTime = Long.parseLong(each);
                    result.add(new DeferredFireTimeEntry(fireTime, fireTime));
                } else {
                    long start = Long.parseLong(each.substring(0, rangeSeparatorIndex));
                    long end = Long.parseLong(each.substring(rangeSeparatorIndex + 1));
                    if (start > end) {
                        return null;
                    }
                    result.add(new DeferredFireTimeEntry(start, end));
                }
            }
        } catch (final NumberFormatException ignored) {
            return null;
        }
        return result.isEmpty() ? null : result;
    }
    
    private String formatDeferredFireTimes(final List<DeferredFireTimeEntry> fireTimes) {
        return fireTimes.stream().map(each -> each.start == each.end ? String.valueOf(each.start) : each.start + String.valueOf(DEFERRED_FIRE_TIME_RANGE_SEPARATOR) + each.end)
                .collect(Collectors.joining(DEFERRED_FIRE_TIME_SEPARATOR));
    }
    
    private List<DeferredFireTimeEntry> boundDeferredFireTimes(final List<DeferredFireTimeEntry> fireTimes) {
        if (fireTimes.size() <= MAX_DEFERRED_FIRE_TIMES) {
            return fireTimes;
        }
        List<DeferredFireTimeEntry> sortedFireTimes = new ArrayList<>(fireTimes);
        sortedFireTimes.sort((first, second) -> first.start == second.start ? Long.compare(first.end, second.end) : Long.compare(first.start, second.start));
        int keptFirstCount = MAX_DEFERRED_FIRE_TIMES / 2 - 1;
        int keptLastCount = MAX_DEFERRED_FIRE_TIMES - keptFirstCount - 1;
        List<DeferredFireTimeEntry> result;
        do {
            long maxKeptGap = getMaxKeptGap(sortedFireTimes, keptFirstCount, keptLastCount);
            result = new ArrayList<>(MAX_DEFERRED_FIRE_TIMES);
            result.addAll(sortedFireTimes.subList(0, keptFirstCount));
            int lastStartIndex = sortedFireTimes.size() - keptLastCount;
            result.addAll(summarizeMiddleFireTimes(sortedFireTimes.subList(keptFirstCount, lastStartIndex), maxKeptGap));
            result.addAll(sortedFireTimes.subList(lastStartIndex, sortedFireTimes.size()));
            if (result.size() <= MAX_DEFERRED_FIRE_TIMES) {
                return result;
            }
            if (keptFirstCount > 1) {
                keptFirstCount--;
            } else if (keptLastCount > 1) {
                keptLastCount--;
            }
        } while (keptFirstCount > 1 || keptLastCount > 1);
        while (result.size() > MAX_DEFERRED_FIRE_TIMES) {
            result = mergeClosestFireTimeEntries(result);
        }
        return result;
    }
    
    private long getMaxKeptGap(final List<DeferredFireTimeEntry> fireTimes, final int keptFirstCount, final int keptLastCount) {
        long result = 0L;
        for (int i = 0; i < keptFirstCount - 1; i++) {
            result = Math.max(result, fireTimes.get(i + 1).start - fireTimes.get(i).end);
        }
        int lastStartIndex = fireTimes.size() - keptLastCount;
        for (int i = lastStartIndex; i < fireTimes.size() - 1; i++) {
            result = Math.max(result, fireTimes.get(i + 1).start - fireTimes.get(i).end);
        }
        return result;
    }
    
    private List<DeferredFireTimeEntry> summarizeMiddleFireTimes(final List<DeferredFireTimeEntry> fireTimes, final long maxGap) {
        if (fireTimes.isEmpty()) {
            return Collections.emptyList();
        }
        List<DeferredFireTimeEntry> result = new ArrayList<>();
        long start = fireTimes.get(0).start;
        long end = fireTimes.get(0).end;
        for (int i = 1; i < fireTimes.size(); i++) {
            DeferredFireTimeEntry each = fireTimes.get(i);
            if (each.start - end <= maxGap) {
                end = Math.max(end, each.end);
            } else {
                result.add(new DeferredFireTimeEntry(start, end));
                start = each.start;
                end = each.end;
            }
        }
        result.add(new DeferredFireTimeEntry(start, end));
        return result;
    }
    
    private List<DeferredFireTimeEntry> mergeClosestFireTimeEntries(final List<DeferredFireTimeEntry> fireTimes) {
        int mergeIndex = 0;
        long smallestGap = Long.MAX_VALUE;
        for (int i = 0; i < fireTimes.size() - 1; i++) {
            long gap = fireTimes.get(i + 1).start - fireTimes.get(i).end;
            if (gap < smallestGap) {
                smallestGap = gap;
                mergeIndex = i;
            }
        }
        List<DeferredFireTimeEntry> result = new ArrayList<>(fireTimes);
        DeferredFireTimeEntry first = fireTimes.get(mergeIndex);
        DeferredFireTimeEntry second = fireTimes.get(mergeIndex + 1);
        result.set(mergeIndex, new DeferredFireTimeEntry(first.start, Math.max(first.end, second.end)));
        result.remove(mergeIndex + 1);
        return result;
    }
    
    private boolean isDeferredForFire(final long scheduledFireTime) {
        String deferred = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.DEFERRED);
        return !isCommittedShardingResult(deferred) && isRecordedForFire(deferred, scheduledFireTime);
    }
    
    // The leader server also keeps the previous result when a deferred record has been written since it started this sharding, whatever its fire time.
    // Another job instance may fire again and overwrite the deferred record while the leader server waits for running sharding items.
    private boolean isDeferredForSharding(final long scheduledFireTime) {
        String deferred = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.DEFERRED);
        if (null == deferred || isCommittedShardingResult(deferred)) {
            return false;
        }
        return isRecordedForFire(deferred, scheduledFireTime) || !deferred.equals(deferredShardingRecordAtStart);
    }
    
    private boolean isCommittedShardingResult(final String value) {
        return null != value && value.startsWith(COMMITTED_SHARDING_RESULT_PREFIX);
    }
    
    private boolean isCommittedShardingResultForFire(final long scheduledFireTime) {
        String deferred = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.DEFERRED);
        return isCommittedShardingResult(deferred) && isRecordedForFire(deferred, scheduledFireTime);
    }
    
    private String getCommittedShardingResult(final long scheduledFireTime) {
        return COMMITTED_SHARDING_RESULT_PREFIX + scheduledFireTime;
    }
    
    // Returns false if the leader server has committed a new sharding result for this fire, or has already written it, so this job instance has to use the new result.
    private boolean recordDeferredSharding(final long scheduledFireTime) {
        for (int i = 0; i < MAX_DEFERRED_RECORD_CAS_ATTEMPTS; i++) {
            String current = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.DEFERRED);
            String newRecord = String.valueOf(scheduledFireTime);
            if (null != current) {
                // A committed record names the fire for which the leader server is writing a new sharding result. It must not be replaced by a deferral for another fire,
                // or an instance which fires for the committed fire could defer and run the previous result while the leader writes the new one.
                if (isCommittedShardingResult(current)) {
                    return false;
                }
                List<DeferredFireTimeEntry> recordedFireTimes = parseRecordedFireTimes(current);
                if (null != recordedFireTimes && isRecordedForFire(current, scheduledFireTime)) {
                    return jobNodeStorage.isJobNodeExisted(ShardingNode.NECESSARY);
                }
                if (null != recordedFireTimes) {
                    List<DeferredFireTimeEntry> newFireTimes = new ArrayList<>(recordedFireTimes);
                    newFireTimes.add(new DeferredFireTimeEntry(scheduledFireTime, scheduledFireTime));
                    newRecord = formatDeferredFireTimes(boundDeferredFireTimes(newFireTimes));
                }
            }
            if (jobNodeStorage.compareAndSetJobNode(ShardingNode.DEFERRED, current, newRecord, false)) {
                // The leader server removes the sharding flag in the same transaction which writes the new result. A deferred record written after that does not keep the previous result.
                if (!jobNodeStorage.isJobNodeExisted(ShardingNode.NECESSARY)) {
                    jobNodeStorage.removeJobNodeIfEquals(ShardingNode.DEFERRED, newRecord);
                    return false;
                }
                return true;
            }
        }
        log.warn("Job '{}' cannot record that it goes on with the previous sharding result for the fire of {}.", jobName, scheduledFireTime);
        return true;
    }
    
    // Atomically claims the new sharding result for this fire, so that a job instance which gives up waiting at the same time either sees the commit and uses the new result,
    // or records its deferral first and makes the leader keep the previous result.
    private boolean tryCommitShardingResult(final long scheduledFireTime) {
        for (int i = 0; i < MAX_DEFERRED_RECORD_CAS_ATTEMPTS; i++) {
            String current = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.DEFERRED);
            if (null != current) {
                if (isRecordedForFire(current, scheduledFireTime)) {
                    // A deferral from any job instance, including one which raced with this commit, wins: the leader keeps the previous result for this fire.
                    return isCommittedShardingResult(current);
                }
                if (!isCommittedShardingResult(current) && !current.equals(deferredShardingRecordAtStart)) {
                    // Another job instance has deferred since this sharding started, even for another fire time, so the leader keeps the previous result for this fire.
                    return false;
                }
                jobNodeStorage.removeJobNodeIfEquals(ShardingNode.DEFERRED, current);
                continue;
            }
            if (jobNodeStorage.compareAndSetJobNode(ShardingNode.DEFERRED, current, getCommittedShardingResult(scheduledFireTime), true)) {
                return true;
            }
        }
        log.warn("Job '{}' cannot commit its sharding result for the fire of {}.", jobName, scheduledFireTime);
        return false;
    }
    
    private void removeCommittedShardingResult(final long scheduledFireTime) {
        jobNodeStorage.removeJobNodeIfEquals(ShardingNode.DEFERRED, getCommittedShardingResult(scheduledFireTime));
    }
    
    private void keepPreviousShardingResultForDeferredFire(final long scheduledFireTime) {
        log.warn("Job '{}' keeps the previous sharding result for the fire of {}, as another job instance has already gone on with it. It is sharded at its next fire.",
                jobName, scheduledFireTime);
    }
    
    // Returns null if there is no job configuration, because it has been removed or because the registry center returned no data, as there is nothing to shard then.
    private JobConfiguration loadJobConfigurationIfExisted() {
        try {
            return configService.load(false);
        } catch (final JobConfigurationException ignored) {
            return null;
        }
    }
    
    // Returns the fences which the sharding has written, by sharding item, or null if the sharding result has not been written. The sharding flag is kept if the sharding strategy fails.
    // Otherwise it is set again then, as the sharding flag is also removed by the sharding result which another leader server writes in the meantime, and this sharding has not written
    // its result.
    private Map<Integer, String> writeShardingResult(final JobConfiguration jobConfig, final List<JobInstance> eligibleJobInstances, final long scheduledFireTime) {
        int shardingTotalCount = jobConfig.getShardingTotalCount();
        Map<JobInstance, List<Integer>> shardingResults;
        try {
            JobShardingStrategy jobShardingStrategy = TypedSPILoader.getService(JobShardingStrategy.class, jobConfig.getJobShardingStrategyType());
            shardingResults = jobShardingStrategy.sharding(eligibleJobInstances, jobName, shardingTotalCount);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.error("Job '{}' is not sharded, as its sharding strategy '{}' failed. The previous sharding result is kept.", jobName, jobConfig.getJobShardingStrategyType(), ex);
            jobNodeStorage.fillEphemeralJobNode(ShardingNode.FAILED, scheduledFireTime);
            return null;
        }
        if (!tryCommitShardingResult(scheduledFireTime)) {
            keepPreviousShardingResultForDeferredFire(scheduledFireTime);
            return null;
        }
        // The commit is removed also when writing the result throws, so that the job instances which wait do not keep waiting for a result which is not written.
        try {
            jobNodeStorage.removeJobNodeIfExisted(ShardingNode.FAILED);
            // With failover disabled nothing runs a failover, so a failover node which is left behind does not keep a fence.
            Set<Integer> failingOverItems = jobConfig.isFailover() ? getFailingOverItems(shardingTotalCount) : Collections.emptySet();
            Map<Integer, String> result = replaceFences(shardingTotalCount, shardingResults, failingOverItems);
            if (null == result) {
                setReshardingFlagDirectly();
                return null;
            }
            // The sharding assignment decides the sharding items again, so the server IP which the rotation of a single sharding job selected is removed. It is removed after the
            // fences are replaced: a rotation which has written it before has it removed here, and one which writes it later finds its fence replaced and removes it itself. It is
            // removed before the necessary flag is removed with the sharding result, so that an instance which sees no resharding reads no stale rotation.
            jobNodeStorage.removeJobNodeIfExisted(ShardingNode.NEXT_JOB_INSTANCE_IP);
            resetShardingInfo(shardingTotalCount);
            // The sharding flag is removed by the last transaction, so that no instance reads the sharding result before all of it is written.
            if (!Lists.partition(getShardingResultTransactionOperations(shardingResults, result), SHARDING_RESULT_TRANSACTION_SIZE).stream().allMatch(jobNodeStorage::executeInTransactionStrict)) {
                log.error("Job '{}' sharding transaction failed due to a registry center exception; clearing PROCESSING flag to avoid indefinite blocking of other instances.", jobName);
                setReshardingFlagDirectly();
                return null;
            }
            return result;
        } finally {
            removeCommittedShardingResult(scheduledFireTime);
        }
    }
    
    // A failover claim writes the fence of a flagged sharding item before its failover node, and removes the flag last. A sharding item whose fence a claim has written
    // since it was read keeps it, the same as a sharding item which is being failed over, rather than leaving the whole sharding to the next fire.
    private boolean isClaimedByFailover(final int item) {
        return jobNodeStorage.isJobNodeExisted(FailoverNode.getItemsNode(item)) || jobNodeStorage.isJobNodeExisted(FailoverNode.getExecutionFailoverNode(item));
    }
    
    // A sharding item which a job instance is failing over keeps its fence, as a new one would fence the execution of the failover.
    private Set<Integer> getFailingOverItems(final int shardingTotalCount) {
        return IntStream.range(0, shardingTotalCount).filter(each -> jobNodeStorage.isJobNodeExisted(FailoverNode.getExecutionFailoverNode(each))).boxed().collect(Collectors.toSet());
    }
    
    // Replaces the fences of the sharding items by the ones of the assignment, apart from the ones which are to be kept. A sharding item which no job instance has been assigned gets a
    // fence without a job instance, if its fence names one, so that the executions of that job instance are fenced. A fence is only written over the one which has been read, so an
    // assignment which a failover or the rotation or another leader server has made meanwhile is not written over, as its token can be larger than the one of this sharding. The
    // sharding is left to the next fire then. The fences are written before the instance nodes are added, so that a sharding item which has a job instance has its fence, and in the
    // order of the sharding items, so that two leader servers which shard at the same time compete for the first of them.
    // Returns the fences which have been written, by sharding item, or null if one of them has been written by others since it was read.
    private Map<Integer, String> replaceFences(final int shardingTotalCount, final Map<JobInstance, List<Integer>> shardingResults, final Set<Integer> keptItems) {
        Map<Integer, String> assignedJobInstanceIds = getAssignedJobInstanceIds(shardingResults);
        Map<Integer, String> currentFences = new HashMap<>(shardingTotalCount, 1);
        Map<Integer, String> newJobInstanceIds = new TreeMap<>();
        for (int i = 0; i < shardingTotalCount; i++) {
            if (keptItems.contains(i)) {
                continue;
            }
            String current = Strings.emptyToNull(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(i)));
            currentFences.put(i, current);
            String jobInstanceId = assignedJobInstanceIds.get(i);
            if (null != jobInstanceId) {
                newJobInstanceIds.put(i, jobInstanceId);
            } else if (null != current && !ItemFence.parse(current).getJobInstanceId().isEmpty()) {
                newJobInstanceIds.put(i, "");
            }
        }
        if (newJobInstanceIds.isEmpty()) {
            return Collections.emptyMap();
        }
        // The token is increased after the fences have been read, so that it is larger than the token of each of them.
        long fencingToken = increaseFencingToken();
        Map<Integer, String> result = new TreeMap<>();
        for (Entry<Integer, String> entry : newJobInstanceIds.entrySet()) {
            String fence = ItemFence.format(fencingToken, entry.getValue());
            if (jobNodeStorage.compareAndSetJobNode(ShardingNode.getFenceNode(entry.getKey()), currentFences.get(entry.getKey()), fence, false)) {
                result.put(entry.getKey(), fence);
            } else if (!isClaimedByFailover(entry.getKey())) {
                log.warn("Job '{}' is not sharded now, as the fence of sharding item '{}' has been written since it was read. It is sharded again at its next fire.", jobName, entry.getKey());
                return null;
            }
        }
        return result;
    }
    
    private Map<Integer, String> getAssignedJobInstanceIds(final Map<JobInstance, List<Integer>> shardingResults) {
        Map<Integer, String> result = new HashMap<>();
        for (Entry<JobInstance, List<Integer>> entry : shardingResults.entrySet()) {
            for (int each : entry.getValue()) {
                result.put(each, entry.getKey().getJobInstanceId());
            }
        }
        return result;
    }
    
    // Returns why the sharding is to be done again, or null if the sharding result stays.
    private String getReasonToShardAgain(final List<JobInstance> shardedJobInstances, final JobConfiguration shardedJobConfig, final Map<Integer, String> fences) {
        if (isOutdated(shardedJobInstances, shardedJobConfig)) {
            return "its job instances, its sharding total count or its label have changed";
        }
        return isOverwritten(fences) ? "the fences or the instance nodes of its sharding items have been written by another sharding, by a failover or by the rotation, or cannot be read" : null;
    }
    
    // The sharding result is written node by node, so a leader server which has lost the election while it sharded, and has not noticed it, may have written next to it, and a
    // failover may have claimed a sharding item. The instance node of a sharding item and its fence could name different job instances then, which no job instance would run
    // the sharding item for. Both are read after the instance nodes have been added, so that the last one who wrote a fence or an instance node is the one who finds out.
    private boolean isOverwritten(final Map<Integer, String> fences) {
        for (Entry<Integer, String> entry : fences.entrySet()) {
            if (!entry.getValue().equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(entry.getKey())))) {
                return true;
            }
            String jobInstanceId = Strings.nullToEmpty(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(entry.getKey())));
            if (!ItemFence.parse(entry.getValue()).getJobInstanceId().equals(jobInstanceId)) {
                return true;
            }
        }
        return false;
    }
    
    private void logShardingAgain(final int round, final String reason) {
        if (round < MAX_SHARDING_ROUNDS) {
            log.info("Job '{}' is sharded again, as {} while it was sharded.", jobName, reason);
        } else {
            log.warn("Job '{}' is not sharded again at once, as it has been sharded {} times in a row and {} while it was sharded the last time."
                    + " It is sharded again at its next fire.", jobName, MAX_SHARDING_ROUNDS, reason);
        }
    }
    
    private boolean isOutdated(final List<JobInstance> shardedJobInstances, final JobConfiguration shardedJobConfig) {
        JobConfiguration currentJobConfig = loadJobConfigurationIfExisted();
        // There is no job configuration, so there is nothing to reshard.
        if (null == currentJobConfig) {
            return false;
        }
        if (currentJobConfig.getShardingTotalCount() != shardedJobConfig.getShardingTotalCount()
                || !JobInstance.normalizeLabel(currentJobConfig.getLabel()).equals(JobInstance.normalizeLabel(shardedJobConfig.getLabel()))) {
            return true;
        }
        // The sharding result is kept if the job is sharded statically.
        if (shardedJobConfig.isStaticSharding()) {
            return false;
        }
        // A job instance which cannot run the job is not part of the sharding result. One which has finished the last fire of the CRON expression keeps its sharding items when it leaves.
        String jobLabel = shardedJobConfig.getLabel();
        Set<String> shardedJobInstanceIds = getEligibleJobInstanceIds(shardedJobInstances, jobLabel);
        Set<String> currentJobInstanceIds = getEligibleJobInstanceIds(instanceService.getAvailableJobInstances(), jobLabel);
        return !shardedJobInstanceIds.containsAll(currentJobInstanceIds) || shardedJobInstanceIds.stream().anyMatch(each -> !currentJobInstanceIds.contains(each) && !isFinished(each));
    }
    
    private Set<String> getEligibleJobInstanceIds(final List<JobInstance> jobInstances, final String jobLabel) {
        return getJobInstanceIds(getEligibleJobInstances(jobInstances, jobLabel));
    }
    
    private Set<String> getJobInstanceIds(final List<JobInstance> jobInstances) {
        return jobInstances.stream().map(JobInstance::getJobInstanceId).collect(Collectors.toSet());
    }
    
    private List<JobInstance> getEligibleJobInstances(final List<JobInstance> availableJobInstances, final String jobLabel) {
        return availableJobInstances.stream().filter(each -> each.isEligibleFor(jobLabel)).collect(Collectors.toList());
    }
    
    // A job instance which cannot run the job has no sharding item to wait for, and nothing is sharded while no available job instance can run it.
    private boolean isShardedToLocalJobInstance(final List<JobInstance> availableJobInstances) {
        try {
            String jobLabel = configService.load(true).getLabel();
            JobInstance localJobInstance = JobRegistry.getInstance().getJobInstance(jobName);
            // A job without a label does not depend on the local job instance, which is gone once the job is shut down.
            boolean localJobInstanceEligible = null == localJobInstance ? JobInstance.isBlankLabel(jobLabel) : localJobInstance.isEligibleFor(jobLabel);
            return localJobInstanceEligible && !getEligibleJobInstances(availableJobInstances, jobLabel).isEmpty();
        } catch (final JobConfigurationException ignored) {
            // The job configuration has been removed, so there is nothing to wait for.
            return false;
        }
    }
    
    // The sharding flag is kept, so that the first job instance which can run the job is assigned the sharding items, even if the job is sharded statically.
    // The sharding info is cleared every time, because another leader may have assigned the sharding items to job instances which have left since this one was the leader last.
    private void clearShardingInfoWithoutEligibleJobInstance(final JobConfiguration jobConfig) {
        int shardingTotalCount = jobConfig.getShardingTotalCount();
        // The fences which name a job instance are replaced by fences without one, also the ones of the items which are being failed over, as no available job instance can run the job.
        // The sharding flag is kept, so the next fire clears again if a fence has been written meanwhile.
        replaceFences(shardingTotalCount, Collections.emptyMap(), Collections.emptySet());
        resetShardingInfo(shardingTotalCount);
        String jobLabel = JobInstance.normalizeLabel(jobConfig.getLabel());
        if (!jobLabel.equals(noEligibleJobInstanceLabel)) {
            noEligibleJobInstanceLabel = jobLabel;
            log.warn("Job '{}' has the label '{}', but no available job instance has it. The job does not run until a job instance with the label is online.", jobName, jobLabel);
        }
    }
    
    // Returns true if the wait is over, because the sharding flags are gone or this job server is the leader server now, and false if the wait is given up,
    // also because the leader server has failed to shard.
    private boolean blockUntilShardingCompleted(final long scheduledFireTime) {
        JobConfiguration jobConfig = null;
        BoundedWaitGuard waitGuard = null;
        BoundedWaitGuard failedWaitGuard = null;
        BoundedWaitGuard committedWaitGuard = null;
        while (!jobNodeStorage.isShutDownWhileUnavailable() && !leaderService.isLeaderUntilBlock()
                && (jobNodeStorage.isJobNodeExisted(ShardingNode.NECESSARY) || jobNodeStorage.isJobNodeExisted(ShardingNode.PROCESSING))) {
            // Another job instance has already gone on with the previous sharding result for this fire, so this one goes on with it too.
            if (isDeferredForFire(scheduledFireTime)) {
                return false;
            }
            if (null == waitGuard) {
                try {
                    jobConfig = configService.load(true);
                } catch (final JobConfigurationException ex) {
                    return false;
                }
                waitGuard = BoundedWaitGuard.start(jobConfig.getMaxWaitMillis());
            }
            // The leader server which has failed to shard tries again at its next fire, which may be this one, so it is given a short time to start.
            // The failure is not limited to this fire, as another job instance may have a slightly different fire time, or the leader may have skipped a fire.
            boolean failed = jobNodeStorage.isJobNodeExisted(ShardingNode.FAILED);
            boolean processing = failed && jobNodeStorage.isJobNodeExisted(ShardingNode.PROCESSING);
            if (!failed || processing) {
                failedWaitGuard = null;
            } else if (null == failedWaitGuard) {
                failedWaitGuard = BoundedWaitGuard.start(FAILED_SHARDING_RETRY_WAIT_MILLISECONDS);
            } else if (failedWaitGuard.shouldGiveUp() && !failedWaitGuard.isInterrupted()) {
                if (recordDeferredSharding(scheduledFireTime)) {
                    log.warn("Job '{}' goes on with the previous sharding result, as the leader server has failed to shard.", jobName);
                    return false;
                }
                failedWaitGuard = null;
            }
            if (waitGuard.shouldGiveUp()) {
                if (waitGuard.isInterrupted()) {
                    WaitTimeoutNotifier.notifyTimeout(jobName, jobConfig, "sharding to complete (interrupted)");
                    return false;
                }
                // A job instance which stops waiting for a healthy sharding does not record a deferred fire, so that the leader server still assigns the sharding items again.
                // When the sharding strategy has failed, also while the leader server retries it, it tries to record the deferred fire, unless the leader server has committed the new result already.
                if (failed && recordDeferredSharding(scheduledFireTime)) {
                    WaitTimeoutNotifier.notifyTimeout(jobName, jobConfig, "sharding to complete");
                    return false;
                }
                // The leader server has committed a new result for this fire, so keep waiting for it instead of going on with the previous result.
                // The wait is bounded, as the leader server may have stopped after it committed the result.
                boolean committed = isCommittedShardingResultForFire(scheduledFireTime);
                if (committed && null == committedWaitGuard) {
                    committedWaitGuard = BoundedWaitGuard.start(Math.max(jobConfig.getMaxWaitMillis(), FAILED_SHARDING_RETRY_WAIT_MILLISECONDS));
                    log.debug("Job '{}' sleeps short time until the committed sharding result is written.", jobName);
                    BlockUtils.waitingShortTime();
                    continue;
                }
                if (committed && null != committedWaitGuard && !committedWaitGuard.shouldGiveUp()) {
                    log.debug("Job '{}' sleeps short time until the committed sharding result is written.", jobName);
                    BlockUtils.waitingShortTime();
                    continue;
                }
                if (committed) {
                    WaitTimeoutNotifier.notifyTimeout(jobName, jobConfig, "sharding to complete");
                    return false;
                }
                if (!jobNodeStorage.isJobNodeExisted(ShardingNode.NECESSARY) && !jobNodeStorage.isJobNodeExisted(ShardingNode.PROCESSING)) {
                    return true;
                }
                WaitTimeoutNotifier.notifyTimeout(jobName, jobConfig, "sharding to complete");
                return false;
            }
            log.debug("Job '{}' sleep short time until sharding completed.", jobName);
            BlockUtils.waitingShortTime();
        }
        return !jobNodeStorage.isShutDownWhileUnavailable();
    }
    
    private void waitingOtherShardingItemCompleted() {
        JobConfiguration jobConfig = null;
        BoundedWaitGuard waitGuard = null;
        while (executionService.hasRunningItems()) {
            if (null == waitGuard) {
                try {
                    jobConfig = configService.load(true);
                } catch (final JobConfigurationException ex) {
                    return;
                }
                waitGuard = BoundedWaitGuard.start(jobConfig.getMaxWaitMillis());
            }
            if (waitGuard.shouldGiveUp()) {
                WaitTimeoutNotifier.notifyTimeout(jobName, jobConfig, waitGuard.isInterrupted() ? "other job items to complete (interrupted)" : "other job items to complete");
                return;
            }
            log.debug("Job '{}' sleep short time until other job completed.", jobName);
            BlockUtils.waitingShortTime();
        }
    }
    
    private void resetShardingInfo(final int shardingTotalCount) {
        for (int i = 0; i < shardingTotalCount; i++) {
            jobNodeStorage.removeJobNodeIfExisted(ShardingNode.getInstanceNode(i));
            jobNodeStorage.createJobNodeIfNeeded(ShardingNode.ROOT + "/" + i);
        }
        int actualShardingTotalCount = jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.ROOT).size();
        if (actualShardingTotalCount > shardingTotalCount) {
            for (int i = shardingTotalCount; i < actualShardingTotalCount; i++) {
                // The failover flag of a sharding item which is removed goes too, as no job instance would run it.
                jobNodeStorage.removeJobNodeIfExisted(FailoverNode.getItemsNode(i));
                jobNodeStorage.removeJobNodeIfExisted(ShardingNode.ROOT + "/" + i);
            }
        }
    }
    
    // The sharding items of the instances which have left are assigned to others now.
    private void removeObsoleteFinishedFlags(final List<JobInstance> availableJobInstances) {
        Collection<String> availableJobInstanceIds = getJobInstanceIds(availableJobInstances);
        for (String each : jobNodeStorage.getJobNodeChildrenKeys(ShardingNode.FINISHED_ROOT)) {
            if (!availableJobInstanceIds.contains(each)) {
                jobNodeStorage.removeJobNodeIfExisted(ShardingNode.getFinishedNode(each));
            }
        }
    }
    
    private List<TransactionOperation> getShardingResultTransactionOperations(final Map<JobInstance, List<Integer>> shardingResults, final Map<Integer, String> fences) {
        List<TransactionOperation> result = new ArrayList<>(shardingResults.size() * 2 + 1);
        for (Entry<JobInstance, List<Integer>> entry : shardingResults.entrySet()) {
            for (int shardingItem : entry.getValue()) {
                String key = jobNodePath.getFullPath(ShardingNode.getInstanceNode(shardingItem));
                String value = new String(entry.getKey().getJobInstanceId().getBytes(), StandardCharsets.UTF_8);
                result.add(TransactionOperation.opAdd(key, value));
                // A sharding item beyond the sharding total count, which a sharding strategy may return, has no fence, and one which is being failed over keeps the one it has.
                String fence = fences.get(shardingItem);
                String fencingToken = null == fence ? "" : String.valueOf(ItemFence.parse(fence).getFencingToken());
                result.add(TransactionOperation.opAdd(jobNodePath.getFullPath(ShardingNode.getFenceMarkerNode(shardingItem)), fencingToken));
            }
        }
        result.add(TransactionOperation.opDelete(jobNodePath.getFullPath(ShardingNode.NECESSARY)));
        return result;
    }
    
    /**
     * Get sharding items.
     *
     * @param jobInstanceId job instance ID
     * @return sharding items
     */
    public List<Integer> getShardingItems(final String jobInstanceId) {
        String jobInstanceData = jobNodeStorage.getJobNodeData(instanceNode.getInstancePath(jobInstanceId));
        // The job instance is removed from the registry center when its job is shut down, so it has no sharding items then.
        JobInstance jobInstance = null == jobInstanceData ? null : YamlEngine.unmarshal(jobInstanceData, JobInstance.class);
        if (null == jobInstance || !serverService.isAvailableServer(jobInstance.getServerIp())) {
            return Collections.emptyList();
        }
        JobConfiguration jobConfig = configService.load(true);
        // The job may have got a label which the job instance does not have since it was sharded.
        if (!jobInstance.isEligibleFor(jobConfig.getLabel())) {
            return Collections.emptyList();
        }
        List<Integer> result = new LinkedList<>();
        int shardingTotalCount = jobConfig.getShardingTotalCount();
        for (int i = 0; i < shardingTotalCount; i++) {
            if (jobInstance.getJobInstanceId().equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(i)))) {
                result.add(i);
            }
        }
        return result;
    }
    
    /**
     * Judge whether the latest sharding has assigned a sharding item to a job instance.
     *
     * @param item sharding item
     * @param jobInstanceId job instance ID
     * @return whether the sharding item is assigned to the job instance
     */
    public boolean isAssignedTo(final int item, final String jobInstanceId) {
        return jobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(item)));
    }
    
    /**
     * Get crashed sharding items.
     *
     * @param jobInstanceId crashed job instance ID
     * @return crashed sharding items
     */
    public List<Integer> getCrashedShardingItems(final String jobInstanceId) {
        Optional<String> serverIp = JobInstance.parseServerIp(jobInstanceId);
        if (!serverIp.isPresent() || !serverService.isEnableServer(serverIp.get())) {
            return Collections.emptyList();
        }
        List<Integer> result = new LinkedList<>();
        int shardingTotalCount = configService.load(true).getShardingTotalCount();
        for (int i = 0; i < shardingTotalCount; i++) {
            if (isRunningItem(i) && jobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(i)))) {
                result.add(i);
            }
        }
        return result;
    }
    
    private boolean isRunningItem(final int item) {
        return jobNodeStorage.isJobNodeExisted(ShardingNode.getRunningNode(item));
    }
    
    /**
     * Increase the fencing token of the job, which gives the token of the next assignment of sharding items.
     *
     * <p>
     * It is increased whenever the sharding items are assigned again, by resharding, by failover, by the rotation of a job with a single sharding item and the
     * {@code SINGLE_SHARDING_BALANCE} sharding strategy, or by a job instance which takes a sharding item back or over. The assignment writes the token to the
     * fence of each sharding item it assigns, which is where the executions read their token from. A fence only gets larger tokens, as it is written only over
     * the one which has been read, with a token which is increased after reading it: resharding reads the fences, increases the token and replaces each of
     * them, also the one of a sharding item which it assigns to no job instance, failover reads the fence, increases the token and replaces it, the rotation
     * increases the token and replaces the fence which its run started with, and a job instance which takes a sharding item back or over reads the fence,
     * increases the token and replaces it. A fence is removed only with its sharding item, when the sharding total count is made smaller. So an execution
     * which reads the fence after the assignment is written carries a larger token than one which reads it before, wherever the increase falls in between.
     * </p>
     *
     * <p>
     * Sharding, failover and the rotation may run on different instances at the same time, so the token
     * is increased by a compare-and-set, which the registry center serializes across all job instances, and which fails for the increase which another
     * instance has made first. The increase is retried from the value it has now, and is given up after a bounded number of attempts, so that a
     * compare-and-set which never succeeds fails the sharding instead of blocking it.
     * </p>
     *
     * @return the new fencing token
     * @throws JobSystemException if the fencing token cannot be increased within the bounded number of attempts
     */
    public long increaseFencingToken() {
        for (int attempt = 0; attempt < MAX_FENCING_TOKEN_CAS_ATTEMPTS; attempt++) {
            String current = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCING_TOKEN);
            long result = null == current || current.isEmpty() ? 1L : Long.parseLong(current) + 1L;
            if (jobNodeStorage.compareAndSetJobNode(ShardingNode.FENCING_TOKEN, current, result, false)) {
                return result;
            }
        }
        throw new JobSystemException("Fencing token of job '%s' could not be increased after %d attempts.", jobName, MAX_FENCING_TOKEN_CAS_ATTEMPTS);
    }
    
    /**
     * Whether a version without fences has assigned the sharding item since its fence was written, as such a version leaves the fence as it is. Its sharding removes the fence
     * marker with the instance node, which it writes again without one, and its rotation writes the server IP of the next job instance only, while the rotation of this
     * version records the server IP before it writes it, along with the one which it replaces until it has written it.
     *
     * @param item sharding item
     * @return whether the fence does not tell which job instance has the sharding item
     */
    public boolean isFenceLeftBehind(final int item) {
        String markerNode = ShardingNode.getFenceMarkerNode(item);
        if (null == jobNodeStorage.getJobNodeDataDirectly(markerNode)) {
            // A sharding removes the marker before the instance node, and writes both before it removes the processing flag, so neither a marker which it has removed nor one which
            // it writes while the flag is read is taken for a missing one. The fence decides then. A resharding which is only pending does not count, as an older leader may
            // have assigned the item.
            return jobNodeStorage.isJobNodeExisted(ShardingNode.getInstanceNode(item)) && !jobNodeStorage.isJobNodeExisted(ShardingNode.PROCESSING)
                    && null == jobNodeStorage.getJobNodeDataDirectly(markerNode);
        }
        String nextServerIp = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.NEXT_JOB_INSTANCE_IP);
        if (null == nextServerIp) {
            return false;
        }
        String recorded = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.FENCED_NEXT_JOB_INSTANCE_IP);
        // The server IP is read again after the record, as the rotation may have written both since the server IP was read.
        return (null == recorded || !Splitter.on(',').splitToList(recorded).contains(nextServerIp))
                && nextServerIp.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.NEXT_JOB_INSTANCE_IP));
    }
    
    /**
     * Whether a version without fences has assigned the sharding item to the job instance, by sharding or by the rotation. A failover of such a version assigns the item to the
     * job instance which claims it, which is one of that version, so the failover nodes do not tell anything here.
     *
     * @param item sharding item
     * @param jobInstanceId job instance ID
     * @param serverIp server IP of the job instance, or null if it is not known
     * @return whether the job instance has the sharding item, although its fence does not tell
     */
    public boolean isAssignedWithoutFence(final int item, final String jobInstanceId, final String serverIp) {
        return isFenceLeftBehind(item) && (jobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(item)))
                || null != serverIp && serverIp.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.NEXT_JOB_INSTANCE_IP)));
    }
    
    /**
     * Take back the sharding items which the sharding has assigned to the job instance, but whose fences name other job instances, as no job instance would execute them.
     *
     * <p>
     * A failover claims a sharding item of a job instance which has lost its session, and a job which is sharded statically is not sharded again when that one comes back. The
     * server IP which the rotation of a job with a single sharding item has written is ephemeral to the job instance which wrote it, so it is gone when that one leaves, while
     * the fence still names the job instance which the rotation selected.
     * </p>
     *
     * <p>
     * Nothing is taken back while the job is to be sharded. A sharding item is not taken back either if it is failing over or waits for its failover, if it is still running,
     * or if a version without fences has assigned it, as the job instance can execute it anyway.
     * </p>
     *
     * @param items sharding items which the sharding has assigned to the job instance
     * @param jobInstanceId job instance ID
     * @return fences which have been written, by sharding item
     */
    public Map<Integer, String> takeBackShardingItems(final Collection<Integer> items, final String jobInstanceId) {
        Map<Integer, String> result = new HashMap<>(items.size(), 1);
        for (int each : items) {
            String fence = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getFenceNode(each));
            if (Strings.isNullOrEmpty(fence) || jobInstanceId.equals(ItemFence.parse(fence).getJobInstanceId()) || !isAbandoned(each, jobInstanceId)) {
                continue;
            }
            String taken = replaceFence(each, fence, jobInstanceId);
            if (null != taken) {
                result.put(each, taken);
            }
        }
        return result;
    }
    
    // Read after the fence, in this order. A sharding removes the sharding flag together with adding the instance nodes, after it has replaced the fences, so without the flag
    // the instance node is the one of the sharding which wrote the fence, if a sharding wrote it. A failover claim removes the flag of the item after it has written its
    // failover node, after it has replaced the fence, so without the flag its failover node is there until the failover is complete.
    private boolean isAbandoned(final int item, final String jobInstanceId) {
        return !isNeedSharding() && jobInstanceId.equals(jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(item))) && !isFenceLeftBehind(item)
                && !isFailoverPending(item) && !executionService.hasRunningItems(Collections.singletonList(item));
    }
    
    // With failover disabled no job instance claims a flagged item or runs a failover, so the nodes which are left behind do not keep the item from its owner.
    private boolean isFailoverPending(final int item) {
        return configService.load(true).isFailover()
                && (jobNodeStorage.isJobNodeExisted(FailoverNode.getItemsNode(item)) || jobNodeStorage.isJobNodeExisted(FailoverNode.getExecutionFailoverNode(item)));
    }
    
    /**
     * Assign a sharding item to the job instance, by replacing the fence which has been read with one of a new fencing token, as every assignment does.
     *
     * @param item sharding item
     * @param currentFence value of the fence node which has been read
     * @param jobInstanceId job instance ID
     * @return value of the fence node which has been written, or null if the fence has been written since it was read
     */
    public String replaceFence(final int item, final String currentFence, final String jobInstanceId) {
        String result = ItemFence.format(increaseFencingToken(), jobInstanceId);
        return jobNodeStorage.compareAndSetJobNode(ShardingNode.getFenceNode(item), currentFence, result, false) ? result : null;
    }
    
    /**
     * Get the fence of a sharding item, which holds the fencing token and the job instance of its latest assignment, read in one step.
     *
     * @param item sharding item
     * @return fence of the sharding item
     */
    public ItemFence getItemFence(final int item) {
        return ItemFence.read(jobNodeStorage, item);
    }
    
    /**
     * Get sharding items from localhost job server.
     * 
     * @return sharding items from localhost job server
     */
    public List<Integer> getLocalShardingItems() {
        if (JobRegistry.getInstance().isShutdown(jobName)) {
            return Collections.emptyList();
        }
        // The job may be shut down while its server is checked, and then it has no job instance any more.
        JobInstance jobInstance = JobRegistry.getInstance().getJobInstance(jobName);
        if (null == jobInstance || !serverService.isAvailableServer(jobInstance.getServerIp())) {
            return Collections.emptyList();
        }
        return getShardingItems(jobInstance.getJobInstanceId());
    }
    
    /**
     * Query has sharding info in offline servers or not.
     * 
     * @return has sharding info in offline servers or not
     */
    public boolean hasShardingInfoInOfflineServers() {
        List<String> onlineInstances = jobNodeStorage.getJobNodeChildrenKeys(InstanceNode.ROOT);
        int shardingTotalCount = configService.load(true).getShardingTotalCount();
        for (int i = 0; i < shardingTotalCount; i++) {
            String jobInstanceId = jobNodeStorage.getJobNodeDataDirectly(ShardingNode.getInstanceNode(i));
            if (!onlineInstances.contains(jobInstanceId) && !isFinished(jobInstanceId)) {
                return true;
            }
        }
        return false;
    }
    
    private static final class DeferredFireTimeEntry {
        
        private final long start;
        
        private final long end;
        
        private DeferredFireTimeEntry(final long start, final long end) {
            this.start = start;
            this.end = end;
        }
    }
    
}
