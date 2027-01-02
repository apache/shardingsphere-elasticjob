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

package org.apache.shardingsphere.elasticjob.kernel.internal.schedule;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import com.google.common.util.concurrent.Uninterruptibles;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.SingleShardingJobFacade;
import org.apache.shardingsphere.elasticjob.kernel.executor.error.handler.JobErrorHandlerFactory;
import org.apache.shardingsphere.elasticjob.kernel.executor.ElasticJobExecutor;
import org.apache.shardingsphere.elasticjob.kernel.executor.item.JobItemExecutorFactory;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.BlockUtils;
import org.apache.shardingsphere.elasticjob.kernel.infra.util.BoundedWaitGuard;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.ShardingJobFacade;
import org.apache.shardingsphere.elasticjob.kernel.executor.facade.JobFacade;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.JobInstance;
import org.apache.shardingsphere.elasticjob.spi.executor.item.type.TypedJobItemExecutor;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.internal.config.ConfigurationService;
import org.apache.shardingsphere.elasticjob.kernel.internal.dependency.DependencyService;
import org.apache.shardingsphere.elasticjob.kernel.internal.guarantee.GuaranteeService;
import org.apache.shardingsphere.elasticjob.kernel.internal.instance.ShutdownListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.server.ServerStatus;
import org.apache.shardingsphere.elasticjob.kernel.internal.setup.JobClassNameProviderFactory;
import org.apache.shardingsphere.elasticjob.kernel.internal.setup.SetUpFacade;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ExecutionService;
import org.apache.shardingsphere.elasticjob.kernel.internal.sharding.ShardingService;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodePath;
import org.apache.shardingsphere.elasticjob.kernel.internal.storage.JobNodeStorage;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.exception.RegException;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;
import org.apache.shardingsphere.elasticjob.kernel.tracing.config.TracingConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.tracing.event.JobTracingEventBus;
import org.quartz.TriggerKey;
import org.quartz.Trigger;
import org.quartz.CronTrigger;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.listeners.SchedulerListenerSupport;
import org.quartz.simpl.SimpleThreadPool;

import java.util.function.Consumer;
import java.util.UUID;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * Job scheduler.
 */
@Slf4j
public final class JobScheduler {
    
    // The node which is also used to read the time of the registry center.
    private static final String PROBE_NODE = "systemTime/current";
    
    // Time for the other instances to be notified of their removal and to shut down, on top of the delay before they confirm it.
    private static final long OTHER_INSTANCES_SHUTDOWN_MARGIN_MILLISECONDS = 1000L;
    
    @Getter
    private final CoordinatorRegistryCenter regCenter;
    
    @Getter
    private final JobConfiguration jobConfig;
    
    private final Collection<TracingConfiguration<?>> localTracingConfigurations;
    
    private final Collection<ElasticJobListener> jobListeners;
    
    private final SetUpFacade setUpFacade;
    
    private final SchedulerFacade schedulerFacade;
    
    private final JobFacade jobFacade;
    
    private final ElasticJobExecutor jobExecutor;
    
    @Getter
    private final JobScheduleController jobScheduleController;
    
    private volatile boolean shutdownStarted;
    
    private final AtomicBoolean distributeOnceListenersReleased = new AtomicBoolean();
    
    // Set before the scheduler is registered, so that the shutdown hook of the scheduler can ask whether it is still the current one.
    private final AtomicReference<JobScheduleController> currentController = new AtomicReference<>();
    
    // Set once the scheduler has failed to start, so that its shutdown does not stop what other schedulers of the job execute.
    private volatile boolean failedToStart;
    
    // The CRON trigger of the job once it has fired for the last time in this scheduler, null before.
    private volatile CronTrigger finalizedCronTrigger;
    
    // Set before the scheduler is shut down after the last fire, which is followed by shutdown().
    private volatile boolean shuttingDownAfterLastFire;
    
    private final Set<Thread> removingThreads = ConcurrentHashMap.newKeySet();
    
    private final Object removeLock = new Object();
    
    private boolean removed;
    
    public JobScheduler(final CoordinatorRegistryCenter regCenter, final ElasticJob elasticJob, final JobConfiguration jobConfig) {
        this(regCenter, elasticJob, jobConfig, Collections.emptyList());
    }
    
    /**
     * Construct a job scheduler with listener candidates.
     *
     * <p>
     * A job listener type of the effective job configuration is resolved to the listener candidate that matches it, and to the listener loaded by SPI if no candidate matches.
     * The candidates are not part of the job configuration, so only the types are saved in the registry center.
     * If the job configuration in the registry center is used, the types are the ones saved in the registry center.
     * The candidates are iterated only if the effective job configuration has job listener types, so they can be created when they are iterated.
     * </p>
     *
     * <p>
     * A distribute once listener keeps the state of one job, so a candidate of this kind can be used by one job only.
     * It is released when the scheduler of the job is shut down, or the job scheduler cannot be created.
     * </p>
     *
     * @param regCenter registry center
     * @param elasticJob elastic job
     * @param jobConfig job configuration
     * @param listenerCandidates listener candidates, which are preferred to the listeners loaded by SPI
     * @throws JobConfigurationException if a job listener type matches more than one candidate, or a distribute once listener is bound to another job
     */
    public JobScheduler(final CoordinatorRegistryCenter regCenter, final ElasticJob elasticJob, final JobConfiguration jobConfig, final Iterable<? extends ElasticJobListener> listenerCandidates) {
        Preconditions.checkArgument(null != elasticJob, "Elastic job cannot be null.");
        Preconditions.checkNotNull(listenerCandidates, "Listener candidates cannot be null.");
        this.regCenter = regCenter;
        String jobClassName = JobClassNameProviderFactory.getProvider().getJobClassName(elasticJob);
        localTracingConfigurations = findLocalTracingConfigurations(jobConfig);
        // A job without an executor fails here, before anything of it is stored.
        JobItemExecutorFactory.getExecutor(elasticJob.getClass());
        AtomicReference<Collection<ElasticJobListener>> checkedListeners = new AtomicReference<>();
        this.jobConfig = setUpJobConfiguration(regCenter, jobClassName, jobConfig,
                () -> checkedListeners.set(ElasticJobListenerResolver.resolve(jobConfig, listenerCandidates)));
        jobListeners = null == checkedListeners.get() ? ElasticJobListenerResolver.resolve(this.jobConfig, listenerCandidates) : checkedListeners.get();
        JobScheduleController replaced = null;
        Collection<Runnable> rollbackActions = new ArrayList<>();
        boolean created = false;
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(this.jobConfig.getJobName())) {
            // The listeners are bound under the job lock, so that a scheduler of the job which releases them cannot do so between the binding and the registration.
            setGuaranteeServiceForElasticJobListeners(regCenter, jobListeners);
            setUpFacade = new SetUpFacade(regCenter, this.jobConfig.getJobName(), jobListeners, this::isCurrent, this::getCurrentController);
            schedulerFacade = new SchedulerFacade(regCenter, this.jobConfig.getJobName(), this::isCurrent);
            
            if (1 == this.jobConfig.getShardingTotalCount()
                    && "SINGLE_SHARDING_BALANCE".equals(this.jobConfig.getJobShardingStrategyType())) {
                jobFacade = SingleShardingJobFacade.createWithTracingConfigurations(regCenter, this.jobConfig.getJobName(), jobListeners, findTracingConfigurations());
            } else {
                jobFacade = ShardingJobFacade.createWithTracingConfigurations(regCenter, this.jobConfig.getJobName(), jobListeners, findTracingConfigurations());
            }
            
            validateJobProperties();
            jobExecutor = new ElasticJobExecutor(elasticJob, this.jobConfig, jobFacade);
            jobExecutor.bindRegistryCenter(regCenter);
            replaced = JobRegistry.getInstance().getJobScheduleController(this.jobConfig.getJobName());
            jobScheduleController = createJobScheduleController(rollbackActions);
            registerDependency();
            created = true;
        } finally {
            if (!created) {
                // The scheduler is not returned, but its Quartz scheduler stays registered, so shutting it down later must not release the listeners of the job again.
                failedToStart = true;
                distributeOnceListenersReleased.set(true);
                releaseDistributeOnceListenersUnusedByRegistered(jobListeners);
                shutdownFailedJobScheduleController();
                // The job lock is released before this block runs. Shutting a scheduler down under it could deadlock, and the replay can block.
                rollbackActions.forEach(Runnable::run);
                releaseRegistryCenterWhichIsNotUsed();
            }
        }
        shutdownReplacedJobScheduleController(replaced);
        shutdownIfSuperseded();
    }
    
    public JobScheduler(final CoordinatorRegistryCenter regCenter, final String elasticJobType, final JobConfiguration jobConfig) {
        this(regCenter, elasticJobType, jobConfig, Collections.emptyList());
    }
    
    /**
     * Construct a job scheduler of a job type with listener candidates.
     *
     * <p>
     * The listener candidates work in the same way as {@link #JobScheduler(CoordinatorRegistryCenter, ElasticJob, JobConfiguration, Iterable)}.
     * </p>
     *
     * @param regCenter registry center
     * @param elasticJobType elastic job type
     * @param jobConfig job configuration
     * @param listenerCandidates listener candidates, which are preferred to the listeners loaded by SPI
     * @throws JobConfigurationException if a job listener type matches more than one candidate, or a distribute once listener is bound to another job
     */
    public JobScheduler(final CoordinatorRegistryCenter regCenter, final String elasticJobType, final JobConfiguration jobConfig, final Iterable<? extends ElasticJobListener> listenerCandidates) {
        Preconditions.checkArgument(!Strings.isNullOrEmpty(elasticJobType), "Elastic job type cannot be null or empty.");
        Preconditions.checkNotNull(listenerCandidates, "Listener candidates cannot be null.");
        this.regCenter = regCenter;
        localTracingConfigurations = findLocalTracingConfigurations(jobConfig);
        // An unknown job type would be stored as the type of the job, which a job of another type conflicts with, so it is looked up before anything is stored.
        TypedSPILoader.getService(TypedJobItemExecutor.class, elasticJobType);
        AtomicReference<Collection<ElasticJobListener>> checkedListeners = new AtomicReference<>();
        this.jobConfig = setUpJobConfiguration(regCenter, elasticJobType, jobConfig,
                () -> checkedListeners.set(ElasticJobListenerResolver.resolve(jobConfig, listenerCandidates)));
        jobListeners = null == checkedListeners.get() ? ElasticJobListenerResolver.resolve(this.jobConfig, listenerCandidates) : checkedListeners.get();
        JobScheduleController replaced = null;
        Collection<Runnable> rollbackActions = new ArrayList<>();
        boolean created = false;
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(this.jobConfig.getJobName())) {
            // The listeners are bound under the job lock, so that a scheduler of the job which releases them cannot do so between the binding and the registration.
            setGuaranteeServiceForElasticJobListeners(regCenter, jobListeners);
            setUpFacade = new SetUpFacade(regCenter, this.jobConfig.getJobName(), jobListeners, this::isCurrent, this::getCurrentController);
            schedulerFacade = new SchedulerFacade(regCenter, this.jobConfig.getJobName(), this::isCurrent);
            
            if (1 == this.jobConfig.getShardingTotalCount()
                    && "SINGLE_SHARDING_BALANCE".equals(this.jobConfig.getJobShardingStrategyType())) {
                jobFacade = SingleShardingJobFacade.createWithTracingConfigurations(regCenter, this.jobConfig.getJobName(), jobListeners, findTracingConfigurations());
            } else {
                jobFacade = ShardingJobFacade.createWithTracingConfigurations(regCenter, this.jobConfig.getJobName(), jobListeners, findTracingConfigurations());
            }
            
            validateJobProperties();
            jobExecutor = new ElasticJobExecutor(elasticJobType, this.jobConfig, jobFacade);
            jobExecutor.bindRegistryCenter(regCenter);
            replaced = JobRegistry.getInstance().getJobScheduleController(this.jobConfig.getJobName());
            jobScheduleController = createJobScheduleController(rollbackActions);
            registerDependency();
            created = true;
        } finally {
            if (!created) {
                // The scheduler is not returned, but its Quartz scheduler stays registered, so shutting it down later must not release the listeners of the job again.
                failedToStart = true;
                distributeOnceListenersReleased.set(true);
                releaseDistributeOnceListenersUnusedByRegistered(jobListeners);
                shutdownFailedJobScheduleController();
                // The job lock is released before this block runs. Shutting a scheduler down under it could deadlock, and the replay can block.
                rollbackActions.forEach(Runnable::run);
                releaseRegistryCenterWhichIsNotUsed();
            }
        }
        shutdownReplacedJobScheduleController(replaced);
        shutdownIfSuperseded();
    }
    
    private JobConfiguration setUpJobConfiguration(final CoordinatorRegistryCenter regCenter, final String jobClassName, final JobConfiguration jobConfig, final Runnable checkBeforeStore) {
        ConfigurationService configService = new ConfigurationService(regCenter, jobConfig.getJobName());
        return configService.setUpJobConfiguration(jobClassName, jobConfig, checkBeforeStore);
    }
    
    private Collection<TracingConfiguration<?>> findLocalTracingConfigurations(final JobConfiguration jobConfig) {
        return jobConfig.getExtraConfigurations().stream().filter(TracingConfiguration.class::isInstance)
                .map(extraConfig -> (TracingConfiguration<?>) extraConfig).collect(Collectors.toList());
    }
    
    private Collection<TracingConfiguration<?>> findTracingConfigurations() {
        Map<String, TracingConfiguration<?>> result = new LinkedHashMap<>();
        jobConfig.getExtraConfigurations().stream().filter(TracingConfiguration.class::isInstance)
                .map(extraConfig -> (TracingConfiguration<?>) extraConfig).forEach(each -> result.putIfAbsent(each.getType(), each));
        localTracingConfigurations.forEach(each -> result.putIfAbsent(each.getType(), each));
        return result.values();
    }
    
    private void validateJobProperties() {
        validateJobErrorHandlerProperties();
    }
    
    private void validateJobErrorHandlerProperties() {
        JobErrorHandlerFactory.validateProperties(jobConfig.getJobErrorHandlerType(), jobConfig.getProps());
    }
    
    private Collection<AbstractDistributeOnceElasticJobListener> setGuaranteeServiceForElasticJobListeners(final CoordinatorRegistryCenter regCenter,
                                                                                                           final Collection<ElasticJobListener> elasticJobListeners) {
        return DistributeOnceListenerBinder.bind(jobConfig.getJobName(), elasticJobListeners, new GuaranteeService(regCenter, jobConfig.getJobName()));
    }
    
    // Releases the distribute once listeners of this scheduler once only. The listeners which another scheduler of the job uses are kept, and the other ones are
    // released, so that a replaced scheduler which shuts down does not keep the listeners bound to the job name.
    private void releaseDistributeOnceListeners() {
        if (distributeOnceListenersReleased.compareAndSet(false, true)) {
            releaseDistributeOnceListenersUnusedByRegistered(jobListeners);
        }
    }
    
    // Releases the listeners which the scheduler registered for the job does not use. Nothing is released while another scheduler of the job uses them, and the
    // scheduler which uses them releases them when it shuts down or fails. The job lock is taken, so the registration and the binding of a scheduler are not
    // interleaved with the release. This may run while the lock of a schedule controller is held, which is taken before the job lock.
    private void releaseDistributeOnceListenersUnusedByRegistered(final Collection<ElasticJobListener> listeners) {
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobConfig.getJobName())) {
            JobScheduleController registered = JobRegistry.getInstance().getJobScheduleController(jobConfig.getJobName());
            Collection<? extends ElasticJobListener> inUse = null == registered || registered == getCurrentController()
                    ? Collections.emptyList()
                    : registered.getJobListeners();
            List<ElasticJobListener> releasable = listeners.stream().filter(each -> inUse.stream().noneMatch(other -> other == each)).collect(Collectors.toList());
            DistributeOnceListenerBinder.release(jobConfig.getJobName(), releasable);
        }
    }
    
    private JobScheduleController getCurrentController() {
        return currentController.get();
    }
    
    // A scheduler is current while the job registry holds it. Another scheduler of the job which is registered while this one shuts down means it is not current,
    // even though the registry is empty for a moment in between. While no scheduler is registered, a scheduler is current unless it has been superseded, so a
    // superseded scheduler does not run the job any more after the scheduler which replaced it shuts down.
    private boolean isCurrent() {
        JobScheduleController self = getCurrentController();
        if (null == self) {
            return true;
        }
        JobScheduleController registered = JobRegistry.getInstance().getJobScheduleController(jobConfig.getJobName());
        return null == registered ? !self.isSuperseded() : registered == self;
    }
    
    // Whether this scheduler is the one the job registry holds for the job. Unlike isCurrent(), an empty registry means that nothing owns the job.
    private boolean isRegistered() {
        JobScheduleController self = getCurrentController();
        return null != self && JobRegistry.getInstance().getJobScheduleController(jobConfig.getJobName()) == self;
    }
    
    // Whether a newer scheduler of the job, which may still fail to start, is registered over this one.
    private boolean isBeingReplaced() {
        JobScheduleController registered = JobRegistry.getInstance().getJobScheduleController(jobConfig.getJobName());
        return null != registered && registered != getCurrentController() && registered.isStarting();
    }
    
    // An execution vetoed because this scheduler is not the current one is handed over to the scheduler, which fires it again if it is restored.
    private void recordVetoedExecution() {
        JobScheduleController self = getCurrentController();
        if (null == self) {
            return;
        }
        self.markFireVetoed();
        // The scheduler may have been restored since the execution was vetoed, and then the rollback may have looked for a vetoed execution already.
        if (isCurrent()) {
            triggerAgain(jobConfig.getJobName(), self);
        }
    }
    
    private JobScheduleController createJobScheduleController(final Collection<Runnable> rollbackActions) {
        String jobName = getJobConfig().getJobName();
        JobScheduleController previous = JobRegistry.getInstance().getJobScheduleController(jobName);
        JobRegistry.StartUpState previousStartUpState = JobRegistry.getInstance().snapshotStartUpState(jobName);
        JobScheduleController result = new JobScheduleController(createScheduler(), createJobDetail(), jobName);
        result.setListenersStarter(setUpFacade::restartListeners);
        result.setStateReplayer(setUpFacade::replayRegistryState);
        result.setOwnerShutdown(this::shutdown);
        result.setJobListeners(jobListeners);
        result.setStarting(true);
        result.setReplaced(previous, previousStartUpState);
        currentController.set(result);
        JobRegistry.getInstance().registerJob(jobName, result);
        Throwable startFailure = null;
        try {
            registerStartUpInfo();
            // CHECKSTYLE:OFF
        } catch (final Throwable ex) {
            // CHECKSTYLE:ON
            startFailure = ex;
            throw ex;
        } finally {
            result.setStarting(false);
            if (null != startFailure) {
                try {
                    rollbackActions.addAll(discardFailedJobScheduleController(jobName, result, previous, previousStartUpState));
                    // CHECKSTYLE:OFF
                } catch (final RuntimeException ex) {
                    // CHECKSTYLE:ON
                    // A failure to discard the failed scheduler is attached to the failure which made its start fail, because that one is the one to report.
                    startFailure.addSuppressed(ex);
                }
            }
        }
        return result;
    }
    
    // The scheduler which failed to start is never returned. It is unregistered and the registry state it wrote is restored, so the scheduler it replaces is the
    // current one again and can still remove its instance when it shuts down. A replaced scheduler which is shut down or still starting is not restored, so the
    // registry state of the job is released as a shutdown releases it. Nothing else of the job in this JVM would remove the instance and the leader which the failed
    // scheduler may have written, so they are removed here in that case, unless the job was shut down meanwhile, as then the instance is no longer held.
    // The decision, the restoration and the start of the listeners of the restored scheduler are made under the job lock, so that a shutdown of the restored
    // scheduler is either before the decision or after the listeners are started, and it removes them then. The caller holds the job lock, so what must not run
    // under it, the replay and the shutdown of a scheduler, is returned for the caller to run once it has released the lock.
    private Collection<Runnable> discardFailedJobScheduleController(final String jobName, final JobScheduleController failed, final JobScheduleController previous,
                                                                    final JobRegistry.StartUpState previousStartUpState) {
        // The constructor releases the listeners which it has bound, once, as it fails. The shutdown of the failed scheduler must not release them again.
        distributeOnceListenersReleased.set(true);
        JobScheduleController alive = null;
        boolean listenersStarted = false;
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobName)) {
            JobScheduleController registered = JobRegistry.getInstance().getJobScheduleController(jobName);
            // A newer scheduler of the job registered meanwhile owns the registry state, the instance and the listeners of the job, so none of them is touched here.
            boolean replacedByNewer = null != registered && registered != failed;
            // A scheduler which replaced this one while it is still starting is not restored, as it has not finished its start. The scheduler it replaces is restored
            // instead, with the registry state which that one had before, as this failure is the failure of the job's start.
            JobScheduleController candidate = previous;
            JobRegistry.StartUpState candidateStartUpState = previousStartUpState;
            while (null != candidate && candidate.isStarting()) {
                candidateStartUpState = candidate.getReplacedStartUpState();
                candidate = candidate.getReplaced();
            }
            // The job has been shut down meanwhile when no scheduler of the job is registered, so the replaced one is not restored either.
            alive = replacedByNewer || null == registered || null == candidate || candidate.isShutdownStarted() ? null : candidate;
            JobRegistry.StartUpState restoredStartUpState = null == alive ? JobRegistry.StartUpState.empty() : candidateStartUpState;
            if (null == alive && !replacedByNewer) {
                // As in a shutdown, a restoration after a reconnection must not write the instance again after it has been removed.
                failed.markShutdownStarted();
                setUpFacade.stopRestoration();
                setUpFacade.removeInstanceAndLeader();
                setUpFacade.shutdownFinished();
                // The connection state listener is kept while a replaced scheduler is alive, and released here when nothing of the job is left to use it.
                setUpFacade.removeConnectionStateListenerOfUnusedJob();
            }
            JobRegistry.getInstance().restoreJobScheduleController(jobName, failed, alive, restoredStartUpState);
            if (null != alive) {
                listenersStarted = startListenersOf(jobName, alive);
            }
        }
        if (null == alive) {
            // The replaced scheduler is not restored, so nothing else of the job runs it. It is shut down, as the job is replaced or shut down, unless it is
            // registered, which means it is the one which runs the job.
            if (null == previous) {
                return Collections.emptyList();
            }
            return Collections.singletonList(() -> {
                if (!previous.isShutdownStarted() && !previous.isStarting() && previous != JobRegistry.getInstance().getJobScheduleController(jobName)) {
                    shutdownOf(jobName, previous);
                }
            });
        }
        JobScheduleController restored = alive;
        if (!listenersStarted) {
            // The replaced scheduler cannot run without its listeners, so it is shut down. Its shutdown is recorded, under the job lock which the caller holds, so that
            // no other failing scheduler restores it before it is shut down.
            restored.markShutdownStarted();
            return Collections.singletonList(() -> shutdownOf(jobName, restored));
        }
        return Collections.singletonList(() -> {
            // It may have been shut down or replaced since the job lock was released. A newer scheduler of the job brings the state up to date itself.
            if (restored.isShutdownStarted() || restored != JobRegistry.getInstance().getJobScheduleController(jobName)) {
                return;
            }
            schedulePendingJobOf(jobName, restored);
            replayListenersStateOf(jobName, restored);
            triggerAgain(jobName, restored);
        });
    }
    
    // The failed scheduler has removed the listeners of the job from this JVM, so the replaced one starts them again. The original failure is the one to report, so a
    // failure to start them is only logged, and reported to the caller as false.
    private boolean startListenersOf(final String jobName, final JobScheduleController alive) {
        try {
            alive.startListeners();
            return true;
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.error("Failed to start the listeners of the restored scheduler of job '{}', which is shut down as it cannot run without them.", jobName, ex);
            return false;
        }
    }
    
    // The restored scheduler has missed the events of the registry center while its listeners were removed, so the state is delivered to them.
    private void replayListenersStateOf(final String jobName, final JobScheduleController alive) {
        try {
            alive.replayListenersState();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to deliver the registry state of job '{}' to the restored scheduler.", jobName, ex);
        }
    }
    
    // The restored scheduler may have been asked to schedule the job while it was superseded. The original failure is the one to report, so this one is only logged.
    private void schedulePendingJobOf(final String jobName, final JobScheduleController alive) {
        try {
            alive.schedulePendingJob();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.error("Failed to schedule job '{}' with the restored scheduler.", jobName, ex);
        }
    }
    
    // The execution which was vetoed while the failed scheduler was starting is not lost, as the restored scheduler runs the job again.
    private void triggerAgain(final String jobName, final JobScheduleController alive) {
        try {
            alive.triggerVetoedExecution();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to trigger the vetoed execution of job '{}' again.", jobName, ex);
        }
    }
    
    // The scheduler must be shut down outside the job lock, as its shutdown takes its own monitor and then the job lock. A failure is only logged, as the caller goes on.
    private void shutdownOf(final String jobName, final JobScheduleController controller) {
        try {
            controller.shutdownOwner();
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.error("Failed to shut down a scheduler of job '{}' which is replaced or cannot run.", jobName, ex);
        }
    }
    
    // The failed scheduler is shut down after the job lock is released, as the shutdown hook takes the job lock while it holds the shutdown lock of the schedule
    // controller, so shutting it down under the job lock could deadlock with the hook. Its Quartz scheduler must not be left running without an owner.
    private void shutdownFailedJobScheduleController() {
        JobScheduleController failed = currentController.get();
        if (null == failed) {
            return;
        }
        try {
            failed.shutdown(false);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            // The original failure is the one to report, so this one is only logged.
            log.warn("Failed to shut down the scheduler of job '{}' which failed to start.", jobConfig.getJobName(), ex);
        }
    }
    
    // The scheduler which this one replaces is no longer the current one of the job, so it is shut down, unless it is shut down already. It is done after the job
    // lock is released, as its shutdown takes its own monitor and the job lock. A replaced scheduler keeps the resources it shares with nobody, so they are released.
    // A replaced scheduler which is still starting is not shut down here, as its own start is not over, and it is shut down once it is over (see shutdownIfSuperseded).
    private void shutdownReplacedJobScheduleController(final JobScheduleController replaced) {
        if (null == replaced || replaced.isStarting()) {
            return;
        }
        shutdownOf(jobConfig.getJobName(), replaced);
    }
    
    // A scheduler which is replaced while it starts is shut down when its start is over, as the scheduler which replaced it could not shut it down then.
    private void shutdownIfSuperseded() {
        boolean superseded;
        // Read under the job lock, so that a newer scheduler which is still starting, and may yet fail, is not taken as the one which has replaced this one.
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobConfig.getJobName())) {
            superseded = jobScheduleController.isSuperseded();
        }
        if (superseded) {
            shutdownOf(jobConfig.getJobName(), jobScheduleController);
        }
    }
    
    private Scheduler createScheduler() {
        Scheduler result = createQuartzScheduler();
        boolean configured = false;
        try {
            configureScheduler(result);
            configured = true;
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        } finally {
            if (!configured) {
                shutdownUnconfiguredScheduler(result);
            }
        }
        return result;
    }
    
    private Scheduler createQuartzScheduler() {
        try {
            StdSchedulerFactory factory = new StdSchedulerFactory();
            factory.initialize(getQuartzProps());
            return factory.getScheduler();
        } catch (final SchedulerException ex) {
            throw new JobSystemException(ex);
        }
    }
    
    // Quartz keeps a scheduler which is created in its repository until it is shut down, so one which cannot be configured is shut down, and removed with it.
    private void shutdownUnconfiguredScheduler(final Scheduler scheduler) {
        try {
            scheduler.shutdown();
        } catch (final SchedulerException ex) {
            log.warn("Failed to shut down the Quartz scheduler of job '{}' which failed to be configured.", jobConfig.getJobName(), ex);
        }
    }
    
    private void configureScheduler(final Scheduler scheduler) throws SchedulerException {
        // The shutdown hook plugin asks whether this scheduler is still registered for the job, before it removes the leader and the instance of the job.
        // A shutdown of the job which unregisters the scheduler first removes them itself, while the scheduler is registered.
        scheduler.getContext().put(JobShutdownHookPlugin.CURRENT_SCHEDULER_CONTEXT_KEY, (BooleanSupplier) this::isRegistered);
        // The plugin uses the registry center of its own scheduler, as the registry of the job may already have released it.
        scheduler.getContext().put(JobShutdownHookPlugin.REG_CENTER_CONTEXT_KEY, regCenter);
        // The plugin takes the name of the job from the context, as the name of the Quartz scheduler has a unique suffix.
        scheduler.getContext().put(JobShutdownHookPlugin.JOB_NAME_CONTEXT_KEY, getJobConfig().getJobName());
        // The plugin reads the executor of this scheduler to write the graceful shutdown node of the job instance.
        scheduler.getContext().put(JobShutdownHookPlugin.EXECUTOR_CONTEXT_KEY, jobExecutor);
        scheduler.getListenerManager().addTriggerListener(schedulerFacade.newJobTriggerListener(this::isCurrent, this::recordVetoedExecution, this::isBeingReplaced));
        scheduler.getListenerManager().addSchedulerListener(new LastFireShutdownListener(getJobConfig().getJobName(), this::isShutdownAfterLastFire, this::shutdownAfterLastFire));
        scheduler.getListenerManager().addSchedulerListener(new SchedulerListenerSupport() {
            
            // The scheduler is also shut down without shutdown(), for example when the instance of the job is removed from the registry center.
            // Quartz calls this before it shuts the plugins down, which can fail if the registry center fails.
            // The shutdown lock of the schedule controller is held here, which shutdown() takes while holding the lock of this object, so this must not lock this object.
            @Override
            public void schedulerShuttingdown() {
                releaseDistributeOnceListeners();
            }
            
            @Override
            public void triggerFinalized(final Trigger trigger) {
                recordFinalizedTrigger(trigger);
            }
            
            @Override
            public void schedulerShutdown() {
                releaseResourcesOfRemoteShutdown();
            }
        });
    }
    
    private void recordFinalizedTrigger(final Trigger trigger) {
        // A vetoed fire has not been executed. The veto precedes the notification.
        if (trigger instanceof CronTrigger && TriggerKey.triggerKey(jobConfig.getJobName()).equals(trigger.getKey()) && !jobScheduleController.isFireVetoed()) {
            finalizedCronTrigger = (CronTrigger) trigger;
        }
    }
    
    private boolean isShutdownAfterLastFire() {
        try {
            return jobFacade.loadJobConfiguration(true).isShutdownAfterLastFire();
        } catch (final JobConfigurationException ignored) {
            return jobConfig.isShutdownAfterLastFire();
        }
    }
    
    // Wait for the queued and running executions, such as a failover taken over during the last fire, or the one still running when the last fire is missed.
    private void shutdownAfterLastFire(final CronTrigger lastTrigger) {
        while (!jobScheduleController.hasFireTimeLeft()) {
            if (!jobExecutor.hasRetiredExecutions() && jobScheduleController.shutdownIfIdle(() -> prepareShutdownAfterLastFire(lastTrigger))) {
                shutdown();
                return;
            }
            BlockUtils.waitingShortTime();
        }
        log.info("Job '{}' has fire times again, keep it running.", jobConfig.getJobName());
    }
    
    private void prepareShutdownAfterLastFire(final CronTrigger lastTrigger) {
        setFinishedFlag(lastTrigger);
        shuttingDownAfterLastFire = true;
    }
    
    private void setFinishedFlag(final CronTrigger lastTrigger) {
        writeFinishedFlag(lastTrigger, schedulerFacade::setFinishedFlag);
    }
    
    private void writeFinishedFlag(final CronTrigger lastTrigger, final Consumer<String> writer) {
        // If this instance missed the last fire, there is a fire time after its previous one, and the others may still have to take over its sharding items.
        if (null == lastTrigger.getPreviousFireTime() || null != lastTrigger.getFireTimeAfter(lastTrigger.getPreviousFireTime())) {
            return;
        }
        try {
            writer.accept(lastTrigger.getCronExpression());
        } catch (final RegException ex) {
            log.warn("Failed to set the finished flag of job '{}', other instances may execute its sharding items again.", jobConfig.getJobName(), ex);
        }
    }
    
    // The CRON trigger whose last fire this scheduler has executed or is executing, if the job is to be shut down after it. It is null otherwise.
    private CronTrigger findExecutedLastTrigger() {
        if (jobScheduleController.isFireVetoed() || !isShutdownAfterLastFire()) {
            return null;
        }
        if (null != finalizedCronTrigger) {
            return finalizedCronTrigger;
        }
        Trigger trigger = jobScheduleController.findScheduleTrigger();
        return trigger instanceof CronTrigger && null == trigger.getNextFireTime() ? (CronTrigger) trigger : null;
    }
    
    // The executor may be idle already when it is retired, and then this runs on the thread which replaces the scheduler, which is not to wait for a registry center which
    // the job does not use any more.
    private void writeFinishedFlagOnceIdle(final CronTrigger lastTrigger) {
        if (JobRegistry.getInstance().getRegCenter(jobConfig.getJobName()) == regCenter) {
            writeFinishedFlagOfReplacedScheduler(lastTrigger);
            return;
        }
        Thread result = new Thread(() -> writeFinishedFlagOfReplacedScheduler(lastTrigger), "elasticjob-finished-flag-" + jobConfig.getJobName());
        result.setDaemon(true);
        result.start();
    }
    
    // The flag belongs to the instance which has executed the last fire, so a replaced scheduler writes it too, once its executions are over.
    private void writeFinishedFlagOfReplacedScheduler(final CronTrigger lastTrigger) {
        if (null == lastTrigger || null == JobRegistry.getInstance().getJobInstance(jobConfig.getJobName())) {
            return;
        }
        try {
            writeFinishedFlag(lastTrigger, new ShardingService(regCenter, jobConfig.getJobName())::setFinishedFlag);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn("Failed to set the finished flag of job '{}'.", jobConfig.getJobName(), ex);
        }
    }
    
    // Once this scheduler has stopped without being the current one, the job may not use its registry center any more, and then nothing else of this JVM removes what has
    // been written there. The cleanup decides that on its own thread, so nothing here waits for the registry center.
    private void cleanUpLeftRegistryCenter(final CronTrigger executedLastTrigger, final Collection<Integer> processingItems) {
        if (null != JobRegistry.getInstance().getJobScheduleController(jobConfig.getJobName()) && JobRegistry.getInstance().getRegCenter(jobConfig.getJobName()) == regCenter) {
            return;
        }
        Consumer<String> finishedFlagWriter = jobInstanceId -> {
            if (null != executedLastTrigger) {
                writeFinishedFlag(executedLastTrigger, cron -> new ShardingService(regCenter, jobConfig.getJobName()).setFinishedFlag(jobInstanceId, cron));
            }
        };
        new LeftRegistryCenterCleanup(jobConfig.getJobName(), regCenter, jobExecutor, finishedFlagWriter, processingItems).start();
    }
    
    // A scheduler which has failed to start may have written to a registry center which the scheduler it replaced does not use.
    private void releaseRegistryCenterWhichIsNotUsed() {
        if (null == getCurrentController()) {
            return;
        }
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobConfig.getJobName())) {
            // Without a registered scheduler, the rollback has released everything already.
            if (null != JobRegistry.getInstance().getJobScheduleController(jobConfig.getJobName()) && !isCurrent()) {
                cleanUpLeftRegistryCenter(null, Collections.emptyList());
            }
        }
    }
    
    private Properties getQuartzProps() {
        Properties result = new Properties();
        result.put("org.quartz.threadPool.class", SimpleThreadPool.class.getName());
        result.put("org.quartz.threadPool.threadCount", "1");
        // Quartz returns the scheduler of the same name from its repository, so schedulers of one job would share a Quartz scheduler, and the shutdown of an
        // older one would shut the newer one down. Each scheduler therefore has its own name.
        result.put("org.quartz.scheduler.instanceName", getJobConfig().getJobName() + "_" + UUID.randomUUID());
        // Before JDK 19 the thread group of a scheduler which is shut down is only removed if it is a daemon group, and this property makes it one.
        result.put("org.quartz.scheduler.makeSchedulerThreadDaemon", Boolean.TRUE.toString());
        result.put("org.quartz.jobStore.misfireThreshold", "1");
        result.put("org.quartz.plugin.shutdownhook.class", JobShutdownHookPlugin.class.getName());
        result.put("org.quartz.plugin.shutdownhook.cleanShutdown", Boolean.TRUE.toString());
        result.put("org.quartz.scheduler.interruptJobsOnShutdown", Boolean.TRUE.toString());
        return result;
    }
    
    private JobDetail createJobDetail() {
        JobDetail result = JobBuilder.newJob(LiteJob.class).withIdentity(getJobConfig().getJobName()).build();
        result.getJobDataMap().put(JobScheduleController.JOB_EXECUTOR_DATA_MAP_KEY, jobExecutor);
        return result;
    }
    
    // A dependent job is registered with its upstream jobs once its listeners are started, and it runs at once if its upstream jobs have completed rounds it has not consumed.
    private void registerDependency() {
        if (!jobConfig.isDependent()) {
            return;
        }
        // The job is registered with its upstream jobs by its dependency listener, which is started with the other listeners. Here its ready sharding items are
        // checked once, as an upstream job may have completed a round while the job was not running. A check which fails is made again by the periodic synchronization.
        setUpFacade.checkReadyShardingItems();
    }
    
    private void registerStartUpInfo() {
        JobRegistry.getInstance().registerRegistryCenter(jobConfig.getJobName(), regCenter);
        JobRegistry.getInstance().addJobInstance(jobConfig.getJobName(), JobInstance.createLocalInstance());
        JobRegistry.getInstance().setCurrentShardingTotalCount(jobConfig.getJobName(), jobConfig.getShardingTotalCount());
        JobRegistry.getInstance().setCurrentLabel(jobConfig.getJobName(), jobConfig.getLabel());
        setUpFacade.registerStartUpInfo(!jobConfig.isDisabled());
    }
    
    /**
     * Schedule job with its CRON expression or fixed rate.
     *
     * <p>
     * The job configuration in the registry center may have been changed since this job scheduler was created, so the job is scheduled with that one.
     * </p>
     */
    public void schedule() {
        // Read first, so that a change which is notified while the job configuration is read, before the job is scheduled, is not lost.
        JobConfiguration rescheduledJobConfig = jobScheduleController.getRescheduledJobConfig();
        JobConfiguration storedJobConfig = jobScheduleController.isShutdownStarted() ? null : findStoredJobConfiguration();
        jobScheduleController.scheduleJob(jobConfig, storedJobConfig, rescheduledJobConfig);
    }
    
    private JobConfiguration findStoredJobConfiguration() {
        String message = "Failed to read the job configuration of job '{}' from the registry center, the job keeps the schedule it was created with.";
        try {
            Optional<JobConfiguration> result = new ConfigurationService(regCenter, jobConfig.getJobName()).findDirectly();
            if (!result.isPresent()) {
                log.warn(message, jobConfig.getJobName());
            }
            return result.orElse(null);
            // CHECKSTYLE:OFF
        } catch (final RuntimeException ex) {
            // CHECKSTYLE:ON
            log.warn(message, jobConfig.getJobName(), ex);
            return null;
        }
    }
    
    /**
     * Shutdown job.
     *
     * <p>
     * A job is shut down only once, so that it is safe for both the application and the container to shut it down.
     * Calling this method again does nothing, even if the first call has thrown an exception,
     * because repeating a shutdown which failed on an unavailable registry center only blocks for as long again.
     * </p>
     */
    public synchronized void shutdown() {
        if (shutdownStarted) {
            return;
        }
        shutdownStarted = true;
        try {
            boolean replaced;
            CronTrigger executedLastTrigger;
            Collection<Integer> processingItems = Collections.emptyList();
            // The start of the shutdown is recorded under the job lock, so that a rollback of a failed scheduler, which decides under the same lock whether to restore
            // the scheduler, either sees the shutdown or is done before it.
            try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobConfig.getJobName())) {
                jobScheduleController.markShutdownStarted();
                // Read before the Quartz scheduler is shut down.
                executedLastTrigger = isCurrent() ? null : findExecutedLastTrigger();
                replaced = prepareExecutorShutdown(executedLastTrigger);
                // Listed before Quartz interrupts the executions, for a registry center which the job turns out to have left.
                if (!replaced) {
                    processingItems = jobExecutor.getProcessingItems();
                }
            }
            // The schedule controller is shut down before the job lock is taken, as its shutdown waits for the Quartz shutdown plugins, which take the job lock
            // while the controller lock is held. Taking the job lock first would reverse that order and could deadlock.
            // The plugin writes the graceful shutdown node before it removes the instance node, see JobShutdownHookPlugin.
            // A restoration after a reconnection may still be writing the nodes of this instance, which are removed below. A replaced scheduler removes none of
            // them, and the restorations are those of the scheduler which replaced it.
            if (isCurrent()) {
                setUpFacade.stopRestoration();
            }
            jobScheduleController.shutdown(false);
            try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobConfig.getJobName())) {
                // Tear down the registry center after the schedule controller is stopped.
                setUpFacade.tearDown(isCurrent());
                // The schedule controller has been shut down above, outside the job lock, so it is not shut down again here.
                schedulerFacade.shutdownInstance(jobScheduleController, false);
                shutdownExecutor(replaced);
                if (!isCurrent()) {
                    cleanUpLeftRegistryCenter(executedLastTrigger, processingItems);
                }
            }
        } finally {
            // The periodic synchronization of the upstream jobs is stopped even if the schedule controller fails to shut down, so that the job is not registered with
            // them again.
            setUpFacade.stopDependencyListeners();
            releaseDistributeOnceListeners();
            jobFacade.closeTracing();
            setUpFacade.shutdownFinished();
        }
    }
    
    // Called before the Quartz scheduler is shut down, as Quartz interrupts the executions then, unless the executor is retired. The caller holds the job lock, under
    // which the replacement of this scheduler cannot be rolled back any more, and keeps what is returned for the whole shutdown.
    private boolean prepareExecutorShutdown(final CronTrigger executedLastTrigger) {
        boolean result = isReplaced();
        if (result) {
            jobExecutor.setRetiredIdleHandler(() -> writeFinishedFlagOnceIdle(executedLastTrigger));
            jobExecutor.retire();
        } else {
            jobExecutor.prepareShutdown();
        }
        return result;
    }
    
    // The executions of a scheduler which another one of the job has replaced are not stopped, as the sharding items which they drop would not be taken over.
    // Those of the other schedulers are stopped, together with the ones which the replaced schedulers still have in progress.
    private void shutdownExecutor(final boolean replaced) {
        if (replaced) {
            jobExecutor.retire();
        } else {
            jobExecutor.shutdown();
        }
    }
    
    // Whether the job belongs to another scheduler, which has started and is not shut down. A scheduler which has failed to start does not stop the others either.
    private boolean isReplaced() {
        if (failedToStart) {
            return true;
        }
        JobScheduleController registered = JobRegistry.getInstance().getJobScheduleController(jobConfig.getJobName());
        return null != registered && registered != getCurrentController() && !registered.isStarting() && !registered.isShutdownStarted();
    }
    
    /**
     * Wait until the traced executions of the job have ended and the posted tracing events are delivered, so that the storage of the events can be closed.
     *
     * <p>
     * It is to be called after {@link #shutdown()}. The executions of the schedulers which this one has replaced are waited for too. An execution which runs on the current thread, or which is
     * exiting the JVM, is not waited for. An interrupt status which the current thread has already, for example after a job has shut itself down, does not end the waiting, while a later
     * interruption does. It returns at once if the job is not traced and has no traced execution, so that it does not wait for the events of other jobs.
     * </p>
     *
     * @param maxWaitMillis max time to wait
     */
    public void awaitTracingEvents(final long maxWaitMillis) {
        if (!jobFacade.isTracingEnabled() && !ElasticJobExecutor.hasTracedExecutions(jobConfig.getJobName())) {
            return;
        }
        boolean interrupted = Thread.interrupted();
        try {
            long startNanos = System.nanoTime();
            while (ElasticJobExecutor.hasTracedExecutions(jobConfig.getJobName()) || JobTracingEventBus.hasPendingEvents()) {
                if (System.nanoTime() - startNanos >= TimeUnit.MILLISECONDS.toNanos(maxWaitMillis)) {
                    log.warn("Stop waiting for the tracing events of job '{}', the ones which are not written yet may be lost.", jobConfig.getJobName());
                    return;
                }
                TimeUnit.MILLISECONDS.sleep(10L);
            }
        } catch (final InterruptedException ignored) {
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
    
    /**
     * Release the resources of the job when its scheduler is shut down without {@link #shutdown()}.
     *
     * <p>
     * An instance which is removed from the registry center by the others, for example by removing the job, only stops its scheduler.
     * Without this method its listeners, its reconcile service, its executor service and its error handler would never be released.
     * </p>
     */
    private void releaseResourcesOfRemoteShutdown() {
        // This runs while the shutdown lock of the schedule controller is held, which shutdown() acquires while holding the lock of this object,
        // so it must not lock this object.
        if (shutdownStarted || shuttingDownAfterLastFire) {
            return;
        }
        try (JobRegistry.JobLock ignored = JobRegistry.getInstance().acquireJobLock(jobConfig.getJobName())) {
            if (shutdownStarted || shuttingDownAfterLastFire) {
                return;
            }
            // Unlike shutdown(), this does not remove the job from JobRegistry, as the scheduler is shut down without JobScheduler#shutdown(), for example by
            // the JVM shutdown hook. The running state of the job is reset by its executions as they end, so it is not reset here while one of them is in progress.
            // The running state is reset only once no execution of the job is in progress in this JVM, so a sharding item which is still executing and returns does not
            // reset the running state of a job of the same name which has been registered meanwhile.
            boolean replaced = prepareExecutorShutdown(null);
            setUpFacade.tearDown(isCurrent());
            shutdownExecutor(replaced);
            jobFacade.closeTracing();
            // What a failed start has written is dealt with by releaseRegistryCenterWhichIsNotUsed().
            if (!failedToStart && !isCurrent()) {
                cleanUpLeftRegistryCenter(null, Collections.emptyList());
            }
        }
    }
    
    /**
     * Remove job.
     *
     * <p>
     * Disable the job on all its servers, so that no instance takes new items of it, shutdown the job of this instance, wait for the running items to finish,
     * remove the instances of the job, so that the other instances shut down by themselves, and then remove all the data of the job from the registry center,
     * including the configuration.
     * </p>
     *
     * <p>
     * It waits for the running items, and for a restoration after a reconnection which is still running, at most {@code maxWaitMillis} of the job configuration,
     * and then removes the data anyway.
     * The items of the other instances are only waited for if {@code monitorExecution} is enabled. A job may call this method from its own execution,
     * the item of the calling thread is not waited for.
     * If there are other instances, it also waits for them to shut down. An instance which is slow to do so may still write the data of the job after it is removed.
     * Once the job is removed, calling this method again does nothing.
     * </p>
     *
     * @throws JobSystemException if the data of the job cannot be removed, for example because the registry center is closed or unavailable
     */
    public void remove() {
        // The calling thread may be processing an item of this job, it must not be waited for, nor must any other thread which is removing the job.
        removingThreads.add(Thread.currentThread());
        try {
            synchronized (removeLock) {
                if (!removed) {
                    removeJob();
                    removed = true;
                }
            }
        } finally {
            removingThreads.remove(Thread.currentThread());
        }
    }
    
    private void removeJob() {
        // The calls of a registry center fail on an interrupted thread, and shutdown() interrupts the calling thread if it is running the job.
        boolean interrupted = Thread.interrupted();
        try {
            disableServers();
            shutdown();
            interrupted |= Thread.interrupted();
            // Fail here instead of waiting for every one of the following calls to time out on an unavailable registry center.
            checkRegistryCenterWritable();
            waitForRunningItemsFinished();
            interrupted |= Thread.interrupted();
            removeInstances();
            interrupted |= Thread.interrupted();
            removeJobData();
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
    
    private void disableServers() {
        // A disabled server takes no items, so the instances start no new items and fail over none of each other while the job is being removed.
        JobNodePath jobNodePath = new JobNodePath(jobConfig.getJobName());
        for (String each : regCenter.getChildrenKeys(jobNodePath.getServerNodePath())) {
            regCenter.update(jobNodePath.getServerNodePath(each), ServerStatus.DISABLED.name());
        }
        // A running execution does not run its misfired items again while the job needs resharding.
        new ShardingService(regCenter, jobConfig.getJobName()).setReshardingFlagDirectly();
    }
    
    private void waitForRunningItemsFinished() {
        ExecutionService executionService = new ExecutionService(regCenter, jobConfig.getJobName());
        BoundedWaitGuard waitGuard = BoundedWaitGuard.start(jobConfig.getMaxWaitMillis());
        // The items of this instance are tracked in memory, their running nodes cannot be removed once shutdown() has interrupted them. A restoration which shutdown()
        // has not waited for may still write the nodes of this instance, which would create the job again if its data were removed before that.
        while (jobExecutor.isProcessingItems(removingThreads) || setUpFacade.isRestoring() || hasRunningItemsOfOtherInstances(executionService)) {
            if (waitGuard.shouldGiveUp()) {
                log.warn("Stop waiting for job '{}' to finish its running items and restorations, remove it anyway. The max wait is {} ms.",
                        jobConfig.getJobName(), jobConfig.getMaxWaitMillis());
                return;
            }
            BlockUtils.waitingShortTime();
        }
    }
    
    private boolean hasRunningItemsOfOtherInstances(final ExecutionService executionService) {
        JobNodePath jobNodePath = new JobNodePath(jobConfig.getJobName());
        String localInstanceId = new JobInstance().getJobInstanceId();
        try {
            // The running node of an instance which is offline is a leftover that nobody is going to remove.
            return executionService.getAllRunningItems().values().stream().map(JobInstance::getJobInstanceId)
                    .anyMatch(each -> !each.equals(localInstanceId) && regCenter.isExisted(jobNodePath.getInstanceNodePath(each)));
        } catch (final JobConfigurationException ignored) {
            // The job configuration has been removed by someone else, so there is nothing to wait for.
            return false;
        }
    }
    
    private void removeInstances() {
        JobNodePath jobNodePath = new JobNodePath(jobConfig.getJobName());
        List<String> instances = regCenter.getChildrenKeys(jobNodePath.getInstancesNodePath());
        // Remove the instances one by one, because the failover listener of the other instances cannot handle the removal of their parent node.
        instances.forEach(each -> regCenter.remove(jobNodePath.getInstanceNodePath(each)));
        String localInstanceId = new JobInstance().getJobInstanceId();
        if (instances.stream().anyMatch(each -> !each.equals(localInstanceId))) {
            // The other instances shut down after they have confirmed the removal, until then they may write the data of the job again.
            Uninterruptibles.sleepUninterruptibly(
                    ShutdownListenerManager.SHUTDOWN_CONFIRMATION_DELAY_MILLISECONDS + OTHER_INSTANCES_SHUTDOWN_MARGIN_MILLISECONDS, TimeUnit.MILLISECONDS);
        }
    }
    
    private void removeJobData() {
        String jobPath = "/" + jobConfig.getJobName();
        // The job data is removed before the job is unregistered from its upstream jobs, so that a listener of an upstream job, which still runs in this JVM, does
        // not register the job again while its data exists.
        regCenter.remove(jobPath);
        new DependencyService(regCenter, jobConfig.getJobName()).unregisterFromUpstreamJobs(jobConfig.getDependsOn());
        // The registry center may have become unavailable in the meantime and ignored the removal.
        if (!regCenter.isExisted("/") || regCenter.isExisted(jobPath)) {
            throw new JobSystemException("Cannot remove job '%s', its data may be left in the registry center.", jobConfig.getJobName());
        }
    }
    
    private void checkRegistryCenterWritable() {
        // A closed or unavailable registry center may ignore the calls instead of failing them, so remove() would seem to succeed.
        // Write a node of the job, which is removed with it, and read it back.
        JobNodeStorage jobNodeStorage = new JobNodeStorage(regCenter, jobConfig.getJobName());
        if (regCenter.isExisted("/")) {
            jobNodeStorage.fillJobNode(PROBE_NODE, "");
        }
        if (!jobNodeStorage.isJobNodeExisted(PROBE_NODE)) {
            throw new JobSystemException("Cannot remove job '%s', the registry center is closed or unavailable.", jobConfig.getJobName());
        }
    }
}
