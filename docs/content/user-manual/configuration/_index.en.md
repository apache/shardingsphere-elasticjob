+++
pre = "<b>4.1.2 </b>"
title = "Configuration"
weight = 2
chapter = true
+++

Through which developers can quickly and clearly understand the functions provided by ElasticJob.

This chapter is a configuration manual for ElasticJob, which can also be referred to as a dictionary if necessary.

ElasticJob has provided 3 kinds of configuration methods for different situations.

## Registry Center Configuration

ElasticJob supports multiple types of registry centers. For detailed configuration, please refer to [Registry Center Configuration](/en/user-manual/configuration/registry-center).

### Supported Registry Center Types

| Registry Center Type | Description |
|---------------------|-------------|
| [ZooKeeper](/en/user-manual/configuration/registry-center/zookeeper) | Apache ZooKeeper, distributed coordination service |
| [etcd](/en/user-manual/configuration/registry-center/etcd) | etcd3, distributed key-value store |
| [Nacos](/en/user-manual/configuration/registry-center/nacos) | Nacos 3.x, dynamic service discovery and configuration management |
| [Memory](/en/user-manual/configuration/registry-center/memory) | Built-in in-process implementation, for unit tests and local development only |

### Common Configuration Properties

| Name                          | Data Type | Description                                              |
|-------------------------------|:----------|:---------------------------------------------------------|
| serverLists                   | String    | Registry center server IP list                           |
| namespace                     | String    | Registry center namespace                                |
| connectionTimeoutMilliseconds | int       | Connection timeout in milliseconds                       |

### Core Configuration Description

**serverLists:**

Include IP and port, multiple addresses are separated by commas.
- ZooKeeper: `host1:2181,host2:2181`
- etcd: `http://host1:2379,http://host2:2379`

## Job Configuration

### Configuration

| Name                              | Data Type  | Default Value  | Description                                                                         |
|-----------------------------------|:-----------|:---------------|:------------------------------------------------------------------------------------|
| jobName                           | String     |                | Job name. A new one can not contain `/`                                             |
| shardingTotalCount                | int        |                | Sharding total count                                                                |
| cron                              | String     |                | CRON expression, control the job trigger time                                       |
| timeZone                          | String     |                | CRON time zone (region ID or GMT offset)                                            |
| fixedRateMillis                   | long       | 0 (not set)    | Fixed rate in milliseconds, an alternative to CRON expression, mutually exclusive with cron |
| shardingItemParameters            | String     |                | Sharding item parameters                                                            |
| jobParameter                      | String     |                | Job parameter                                                                       |
| monitorExecution                  | boolean    | true           | Monitor job execution status                                                        |
| failover                          | boolean    | false          | Enable or disable job failover                                                      |
| misfire                           | boolean    | true           | Enable or disable the missed task to re-execute                                     |
| maxTimeDiffSeconds                | int        | -1(no check)   | The maximum value for time difference between server and registry center in seconds |
| reconcileIntervalMinutes          | int        | 10             | Service scheduling interval in minutes for repairing job server inconsistent state  |
| jobShardingStrategyType           | String     | AVG_ALLOCATION | Job sharding strategy type                                                          |
| jobExecutorThreadPoolSizeProviderType | String | CPU            | Job thread pool handler type                                                        |
| jobErrorHandlerType               | String     |                | Job error handler type, multiple types are separated by commas                      |
| jobListenerTypes                  | `Collection<String>` | empty (no listener) | Job listener types                                                     |
| description                       | String     |                | Job description                                                                     |
| props                             | Properties |                | Job properties                                                                      |
| disabled                          | boolean    | false          | Enable or disable start the job                                                     |
| overwrite                         | boolean    | false          | Enable or disable local configuration override registry center configuration        |
| label                             | String     |                | Job label, the job only runs on the job instances which have the label              |
| staticSharding                    | boolean    | false          | Keep the sharding result once the job has been sharded                              |
| maxWaitMillis                     | long       | 60000          | Maximum time in milliseconds that the sharding and leader election wait loops block before giving up |
| shutdownAfterLastFire             | boolean    | false          | Shut down the job on the local instance after its CRON expression has fired for the last time |
| executionTimeoutMillis            | long       | 0 (no timeout) | Execution timeout in milliseconds of each sharding item, a sharding item still running after it is interrupted and reported as failed |
| dependsOn                         | String[]   | empty          | Upstream jobs in the same registry center namespace. The job runs for their completed rounds instead of on a schedule |
| dependencyMode                    | enum       | JOB            | `JOB` (default) waits for every sharding item of every upstream job to complete a round. `ITEM` waits only for the sharding item with the same index, and needs the same sharding total count |

### Core Configuration Description

**cron and timeZone:**

Set `timeZone` explicitly so all instances use the same time zone. If it is empty or omitted, each instance uses its JVM default.
Use `GMT`, a fixed offset such as `GMT+08:00`, or a time zone ID from `ZoneId.getAvailableZoneIds()` such as `UTC`, `Asia/Shanghai` or `America/New_York`.
Upgrade all instances of the job before using a region ID. Earlier versions reject these IDs.

Quartz follows daylight saving changes for region IDs. In `America/New_York`, `0 30 2 * * ?` skips March 14, 2027, when 02:30 does not exist.
The expression `0 30 1 * * ?` fires only once on November 7, 2027, when 01:30 occurs twice.

For jobs that run hourly or more often, Quartz 2.4.0 skips the first occurrence of the repeated hour.
In `America/New_York` on November 7, 2027, `0 0/15 * * * ?` goes from 00:45 EDT to 01:00 EST, a gap of 75 minutes.
The hourly schedule `0 0 * * * ?` goes from 00:00 EDT to 01:00 EST, a gap of 120 minutes.
Use `UTC` or a fixed GMT offset such as `GMT-05:00` if the job must keep its interval across daylight saving changes.

An invalid CRON expression, an unknown time zone ID or a malformed offset such as `GMT+8:0` is rejected with `IllegalArgumentException` before the configuration is stored.
A job whose stored time zone is such a value cannot be scheduled. To correct it, start the job with `overwrite` set to `true` or update the configuration with `JobConfigurationAPI`.
`ScheduleJobBootstrap` also rejects a configuration which sets neither `cron` nor `fixedRateMillis` if it would be stored, that is, if `overwrite` is `true` or the registry center has no configuration of the job.
ElasticJob schedules CRON jobs with Quartz, which takes the current year from the calendar of the default locale when it is loaded.
The calendar has to be Gregorian, or one such as the Buddhist calendar of `th_TH` whose year is not behind the Gregorian one. With the Japanese imperial calendar, which `ja_JP_JP` and `-Duser.extensions=u-ca-japanese` select, a CRON job is refused with `IllegalStateException`.
Start such a JVM with `-Duser.extensions=u-ca-gregory` on JDK 11 or later, or without the `JP` variant on JDK 8. `fixedRateMillis` and one-off jobs are not affected.

**fixedRateMillis:**

Fixed rate in milliseconds, an alternative to `cron` to control the job trigger time.
It covers the intervals that a CRON expression cannot express, such as 90 seconds, 70 seconds or 500 milliseconds. `0` means it is not set.

- `fixedRateMillis` and `cron` are mutually exclusive. A job configuration which sets both of them is rejected. A job which sets neither of them is a one-off job.
- The job is triggered at every integer multiple of `fixedRateMillis` counted from the epoch (`1970-01-01T00:00:00Z`).
  For example, `90000` triggers the job at the moments when the epoch milliseconds are divisible by 90000.
- All job instances are triggered at the same moments, no matter when they start or when the configuration is changed.
  So the clocks of the servers must be synchronized, the same as for `cron`.
- The moments are not related to the time of day in a time zone, so `timeZone` does not take effect. Use `cron` to trigger a job at a time of day, for example `0 0 2 * * ?`.
- If the previous execution is still running at a trigger time, the trigger is missed and skipped. The next trigger is the next integer multiple of `fixedRateMillis` after the previous execution completes.
  If `misfire` is `true`, the missed triggers are made up by one extra execution after that next execution.
- For an interval shorter than 1 second, the registry center round-trips of each execution are a significant overhead. It is recommended to set `monitorExecution` and `misfire` to `false`,
  and to keep the execution time shorter than the interval. Otherwise, the job keeps missing triggers.
- Fixed delay, which counts the interval from the completion of the previous execution, is not supported. The completion time is different on each job instance, so the instances would be triggered at different moments.
- Removing both `cron` and `fixedRateMillis` of a running job stops its periodic triggering without executing it. It can still be triggered manually. An instance which restarts with `overwrite` `false` reads this configuration, and `ScheduleJobBootstrap#schedule` throws `IllegalArgumentException`.
- Earlier versions of ElasticJob cannot read a job configuration which sets `fixedRateMillis`. Upgrade all the instances of a job, and any other client that reads its configuration from the registry center, before setting it.

Note that the CRON expression `30 1/3 * * * ?` does not trigger a job every 90 seconds. It triggers a job at second 30 of every third minute, which is every 180 seconds.
Use `fixedRateMillis` with `90000` for the interval of 90 seconds.

**jobName:**

A job name can not contain `@-@` or end with `@-`, as `@-@` separates the job name from the other parts of a task ID.

**shardingItemParameters:**

The sequence numbers and parameters of the Sharding items are separated by equal sign, and multiple key-value pairs are separated by commas.
The Sharding sequence number starts from `0` and can't be greater than or equal to the total number of job fragments.
For example: `0=a,1=b,2=c`

A parameter can not be empty or contain an equal sign or a comma; equal signs at its end are dropped.
A value which cannot be parsed is rejected with `JobConfigurationException` before the job configuration is stored, and by `JobConfigurationAPI#updateJobConfiguration`.
A job whose stored value cannot be parsed does not execute, and an error is logged at each trigger which has sharding items to run.

**jobParameter:**

With this parameter, user can pass parameters for the business method of job scheduling, which is used to implement the job with parameters.
For example: `Amount of data acquired each time`, `Primary key of the job instance read from the database`, etc.

**failover:**

When an instance goes offline while it runs a sharding item, another instance takes that item over.
Failover runs each sharding item at least once, so an item can run more than once. The job must be idempotent: running an item twice must have the same effect as running it once.

- With `staticSharding` disabled, the job reshards when the instance leaves. The new sharding takes effect at the next execution.
- With `staticSharding` enabled, failover takes the item over. This requires both `failover` and `monitorExecution`, see `staticSharding`. Failover does not wait for reconcile, which is explained below.

Reconcile is a periodic check. It runs every `reconcileIntervalMinutes` minutes (`10` by default). It reshards the job if some sharding items still belong to offline instances. It does not reshard a job which is already sharded with `staticSharding` enabled.

If an instance is shut down while some of its sharding items are queued and have not started, those items are handled as follows:

- With `failover` and `monitorExecution` both enabled, the items still assigned to the instance keep their `running` nodes. The other instances take them over by failover.
- Otherwise, their `running` nodes are removed, so the other instances do not keep skipping these items.
- In both cases, these items do not run on the instance which is shut down.

When an instance gets its registry center connection back, it creates its instance node again. The instance node is the record which says the instance is online. So the other instances see the instance leave and join again. With `staticSharding` disabled, the job reshards. The fencing token of the executions then increases. The fencing token is a number which grows each time a sharding item is assigned again.

On Nacos, the latches of leader election, failover and guarantee are local to one JVM (one Java process). A latch lets only one job instance run a task at a time. But on Nacos, a latch does not stop instances in other JVMs. The fencing token is not affected. ElasticJob increases it with a compare-and-set. Such an update succeeds only if the registry center still holds the value that ElasticJob read. See the [Nacos](/en/user-manual/configuration/registry-center/nacos) page.

**monitorExecution:**

When the execution time and interval of each job are very short, it is recommended not to monitor the running status of the job to improve efficiency.
There is no need to monitor because it is a transient state. User can add data accumulation monitoring by self. And there is no guarantee that the data will be selected repeatedly, idempotency should be achieved in the job.
If the job execution time and interval time are longer, it is recommended to monitor the job status, and it can guarantee that the data will not be selected repeatedly.

When `monitorExecution` is `false`, the job does not write the `running` node of its sharding items to the registry center. As a result:

- Failover does not work. When a job instance crashes, the sharding items to take over are found through their `running` nodes, so nothing is failed over. Keep `monitorExecution` enabled if `failover` is enabled.
- A job instance no longer skips the sharding items that are still running on another instance, for example after resharding, so the same sharding item can run on two instances at the same time. Resharding no longer waits for running sharding items to finish either.

Misfire on a single job instance does not depend on the `running` node.
If a trigger is missed because the previous execution on the same instance is still running, the sharding items are still marked as misfired and, when `misfire` is enabled, executed again after the current execution.

**failover:**

When a job instance goes away while one of its executions is still running, for example because it crashed, the other job instances take over the sharding items of that execution.
Failover is at-least-once: the sharding items can be executed once more on another job instance, and the two runs can overlap, so the job has to be idempotent.
Failover finds the sharding items to take over through their `running` nodes, so it needs `monitorExecution`, which is enabled by default. See [Failover](/en/features/failover/) for how the graceful shutdown of a job instance is handled.

**maxTimeDiffSeconds:**

If the time error exceeds the configured seconds, an exception will be thrown when the job starts.
Only the ZooKeeper registry center provides a time of its own. With etcd, Nacos and the memory registry center the check always passes.

**reconcileIntervalMinutes:**

In a distributed system, due to network, clock and other reasons, the registry center may be inconsistent with the actual running job. This inconsistency cannot be completely avoided through positive verification.
It is necessary to start another thread to periodically calibrate the consistency between the registry center and the job status, that is, to maintain the final consistency of ElasticJob.

Less than `1` means no repair is performed.

**jobShardingStrategyType:**

For details, see [Job Sharding Strategy](/en/user-manual/configuration/built-in-strategy/sharding).
A type which the instance that stores the job configuration cannot find is rejected, and the stored configuration is left unchanged.
`JobConfigurationAPI#updateJobConfiguration` does not check the type.
If the strategy cannot be found or throws an exception while the job is sharded, the job keeps running with the previous sharding result, and the sharding is tried again at the next fire.
If another job instance has already gone on with the previous sharding result, the leader server keeps it too for that fire, so that a sharding item does not run twice for one fire.

**jobExecutorThreadPoolSizeProviderType:**

For details, see [Thread Pool Strategy](/en/user-manual/configuration/built-in-strategy/thread-pool).
A type which the instance that stores the job configuration cannot find is rejected, and the stored configuration is left unchanged.
`JobConfigurationAPI#updateJobConfiguration` does not check the type.

**jobErrorHandlerType:**

Multiple types can be separated by commas, such as `EMAIL,DINGTALK,THROW`. They are invoked one by one in the declared order, and all of them are invoked even if some of them throw an exception.

For details, see [Error Handler Strategy](/en/user-manual/configuration/built-in-strategy/error-handler).

**jobListenerTypes:**

For details, see [Job Listener](/en/user-manual/usage/job-listener).
A type which the instance that stores the job configuration cannot find is rejected, and the stored configuration is left unchanged.
`JobConfigurationAPI#updateJobConfiguration` does not check the types.
The job type, such as `SCRIPT`, is also checked before anything of the job is stored.

**props:**

For details, see [Job Properties](/en/user-manual/configuration/props).

**disabled:**

It can be used for deployment, forbid jobs to start, and then start them uniformly after the deployment is completed.

**overwrite:**

If the value is `true`, local configuration override registry center configuration every time the job is started.

**label:**

A job with a label only runs on the job instances which have this label in their `elasticjob.instance.labels`, and a job without a label runs on every job instance.
The label is a single label, so it must not contain a comma: a label such as `gray,blue` is not a list of two labels, no job instance has it, and the leader logs a warning that no job instance has the label.
It is compared with the labels of the job instance exactly and case-sensitively, and the blanks around it are ignored.
The job instances which do not have the label get no sharding item and do not take over failed sharding items, but they stay online and can still be the leader.
If no job instance has the label, the job does not run, and a warning is logged. The job runs again at its next fire after a job instance with the label is online.

The label is saved with the job configuration in the registry center. Changing it while the job is running triggers resharding, even if `staticSharding` is enabled. Only the job configuration of a job instance with `overwrite` set to `true` replaces the label which is saved in the registry center.
It is useful for a gray release, see [Deploy Guide](/en/user-manual/operation/deploy-guide) for an example.

Upgrade note: a job which already has a label ignored it in earlier versions. Now it only runs on the job instances which have the label, so start the job instances with the label or remove the label of the job before upgrading.

**staticSharding:**

If the value is `true`, the sharding result is kept once the job has been sharded.
From then on, job instances going online or offline and the reconcile task no longer trigger resharding,
so instances that start later get no sharding items, and the sharding items of an instance that goes offline are not given to other instances.
If that instance goes offline while running its sharding items, failover can run those items once more on another instance, which requires both `failover` and `monitorExecution`.
After that, the items are not executed until an instance with the same job instance ID is online again, or until the job is resharded.
The job instance ID is made of the IP address, the process ID and a random part generated once for each JVM, so only the same JVM comes back with it,
for example after it reconnects to the registry center. A restarted process has a new job instance ID.
A job with a single sharding item and the `SINGLE_SHARDING_BALANCE` sharding strategy moves the item to the next instance after each run, also with `staticSharding`.
It is resharded if the instance whose turn it is has gone offline, so that the job keeps running.
A change of `shardingTotalCount` or `label` still triggers resharding.

**maxWaitMillis:**

The maximum time in milliseconds that the sharding and leader election wait loops block while waiting for the registry center state to change. The limit applies to each wait separately. When it elapses, or the waiting thread is interrupted, the wait stops, the situation is reported to the job error handler, and the job continues. Defaults to `60000`.
ElasticJob 3.0.5 and earlier cannot read a job configuration which sets another value. Upgrade all the instances of a job, and any other client that reads its configuration from the registry center, before setting it.
After a wait for another instance to complete sharding stops, the job instance goes on with the previous sharding result. If the sharding strategy had failed, it records the fire so that the leader keeps the previous sharding result for that fire and tries the strategy again at its next fire. If the sharding was healthy and only slow, the leader still writes the new sharding result and assigns the sharding items again.

**shutdownAfterLastFire:**

A CRON expression that has a last fire time, for example one that specifies the year such as `0 0 6-23 24 10 ? 2099`, never fires again after that time.
By default, the job stays alive on the instance after that, together with its scheduler threads, thread pool and registry center cache.
If the value is `true`, the job is shut down on the local instance once its CRON expression has no more fire times, that is, once the last fire has completed or has been missed (for example, because the job was paused over it), just as `shutdown` of the job bootstrap does.
Before that, the instance completes the executions of the job which it is running or has queued, including the sharding items it has taken over by failover. If the CRON expression is changed during the last fire to one with fire times left, the job keeps running. Defaults to `false`.

- Only the job on the local instance is shut down. The job configuration and the other data in the registry center are kept; use `removeJobConfiguration` of `JobConfigurationAPI` to delete them. Each of the other instances shuts down its own job after its own last fire.
- A job that has been shut down can no longer be triggered, neither manually nor by failover. In particular, failover cannot recover the sharding items of an instance that crashed during the last fire once the other instances have shut down. To run the job again, start it again.
- An instance which has executed the last fire leaves without resharding, so that instances which have not executed it yet, for example because their clocks are behind, do not take over its sharding items. If another instance joins or leaves before they fire, the resharding assigns these sharding items to the online instances all the same. Changing the CRON expression reshards. Jobs with `staticSharding` are not resharded in either case.
- The value is read when the CRON expression has no more fire times, so a change made in the registry center while the job is running is also honored.
- It is ignored by one-off jobs and by jobs without a CRON expression, such as the jobs with `fixedRateMillis`. If the CRON expression has no fire time at all when the job starts, the job fails to start regardless of this value.

**executionTimeoutMillis:**

The execution timeout in milliseconds of each sharding item. Defaults to `0`, which means no timeout. A negative value is rejected.

The timeout is counted for each sharding item separately, from the moment the sharding item starts to execute. The time spent waiting for a free thread of the job executor thread pool is not counted.
When a sharding item is still running after the timeout, ElasticJob:

1. interrupts the thread executing the sharding item;
2. records the sharding item as failed, with the timeout as the failure cause, in the event tracing, and reports the job execution with the `TASK_ERROR` status;
3. calls the job error handler with a `JobExecutionTimeoutException` (in package `org.apache.shardingsphere.elasticjob.kernel.infra.exception`), which holds the sharding item and the timeout, and whose stack trace is the one of the thread executing the sharding item when the timeout elapsed, so that it shows where the job was stuck;
4. stops waiting for the sharding item, so the job execution finishes without waiting for it.

The thread may still be running, so until it returns:

- this instance does not run the sharding item again. The item's `running` node (the record of which instance runs it) and its failover record are kept until the thread returns;
- every trigger of the job on this instance is missed, whether or not `monitorExecution` is enabled;
- when `misfire` is enabled, the first execution after the thread returns runs the missed execution once more, after its regular run.

When the timeout is enabled, all sharding items, even if the job has only one sharding item, are executed by the job executor thread pool instead of the scheduling thread. Without a timeout, a job with only one sharding item is still executed by the scheduling thread.
With the timeout enabled, if the job is shut down with the `shutdown` method while an execution is not finished, its unfinished sharding items are interrupted (the ones still queued are not executed) and recorded as failed, and the job execution is reported with the `TASK_ERROR` status. The job error handler is not called for them. A sharding item which calls `shutdown` itself is only interrupted once the job has been shut down.

*The timeout is cooperative.* Java cannot stop a thread forcibly. The interruption sets the interrupted flag of the thread and wakes it up if it is blocked in `Thread.sleep()`, `Object.wait()`, `BlockingQueue.take()` or another interruptible operation, which then throws `InterruptedException`.
The job has to respond to it, by letting `InterruptedException` propagate or by checking `Thread.currentThread().isInterrupted()` in long-running loops, otherwise it keeps running until it returns by itself.
The result of a sharding item returning after its timeout is discarded: no execution event is posted for it and it is not reported again.

| Job type | When the timeout elapses |
|:---------|:-------------------------|
| Simple job | Interrupts the thread running `execute`. The business code has to respond to the interruption. |
| Dataflow job | Interrupts the thread running `fetchData` or `processData`, the business code has to respond to the interruption. A streaming job also stops fetching data once its thread is interrupted, even if the last fetch returned data. |
| Script job | Interrupts the thread running the script, which makes the script executor destroy the script process. Child processes started by the script are not destroyed and may keep running. Start a long-running last command with `exec`, so that it is the process destroyed. |
| HTTP job | The blocking read of the HTTP request cannot be interrupted. The sharding item is reported as timed out, but its thread keeps waiting for the response until `http.connect.timeout.milliseconds` or `http.read.timeout.milliseconds` elapses, so set them according to the execution timeout. |

A job which ignores the interruption:

- keeps running in the background, and keeps one thread of the job executor thread pool busy until it returns;
- does not run the sharding item again on this instance until its thread returns. Another instance may take the item over by failover in the meantime. The two runs can then overlap, so the job must be idempotent;
- keeps the job marked as running on this instance until its thread returns. This holds even if the job no longer assigns the sharding item to this instance. Until then, manual triggers and failover on this instance are missed;
- delays the following sharding items if it takes all the threads of the pool, such as the single thread of the `SINGLE_THREAD` thread pool. They wait in the queue of the pool. The timeout does not count their waiting time, and the job execution waits for them. If it holds every thread of the pool until it returns, the queued sharding items never start on this instance. Use a thread pool with more threads, and make the job respond to the interruption.

Relationship with other features:

- `jobErrorHandlerType`: a timeout is handled by the job error handler like any other failure, see [Error Handler Strategy](/en/user-manual/configuration/built-in-strategy/error-handler). For the sharding items which timed out, it is called after the job code of all the sharding items of the execution has returned or timed out. If no further sharding item starts for a whole timeout, for example because sharding items which ignore the interruption keep all the threads, it is called for the ones which timed out right away. As without a timeout, an exception thrown by the error handler, such as by `THROW`, only reaches the caller if the job has a single sharding item. The timeout does not limit the error handler itself, the job execution still waits for it to return.
- `misfire`: a timeout ends the job execution sooner, so a misfired execution starts sooner. The timeout applies to a misfired execution too.
- `failover`: failover only takes over the sharding items of crashed job servers. A sharding item that timed out is a failed sharding item of the execution and is not failed over to another job server. It is executed again at the next trigger, or, if its thread ignores the interruption, at the first trigger after the thread has returned.
- Registry center: the attribute is stored in the job configuration only if it is set. Older versions fail to read the configuration of a job with the timeout, so upgrade all the job servers and the console before configuring it.

## Job Listener Configuration

**dependsOn and dependencyMode:**

Use `dependsOn` to run a job after other jobs, instead of on a schedule.

For example, `report` must run after `import`. Define both jobs in Java:

```java
JobConfiguration importConfig = JobConfiguration.newBuilder("import", 2).cron("0 0 1 * * ?").build();
JobConfiguration reportConfig = JobConfiguration.newBuilder("report", 2).dependsOn("import").build();
```

`import` runs every day at 01:00 and has two sharding items. A sharding item completes a round when its run succeeds. When both items of `import` have completed a round, `report` runs for that round. `report` has no schedule of its own.

Rules:

- A job with `dependsOn` cannot set `cron` or `fixedRateMillis`.
- The jobs in `dependsOn` must be in the same registry center namespace.
- Each successful run of a sharding item counts as one completed round. This happens even when no job depends on it yet.
- A round is used up when a dependent sharding item runs successfully for it. The item does not run for that round again, except as described under "Registry center connection lost" below.
- ElasticJob rejects a job which breaks these rules when the job is set up or its configuration is updated.

`dependencyMode` decides which upstream rounds a sharding item waits for.

**JOB (default):** each sharding item waits until every sharding item of every upstream job has completed a round.

For example, `import` has two sharding items. Item 0 has completed round 5. Item 1 has completed only round 4. `report` does not run for round 5 yet. When item 1 completes round 5, both items of `report` run for it.

**ITEM:** each sharding item waits only for the sharding item with the same index in each upstream job. The job and its upstream jobs must have the same sharding total count.

For example, `import` and `report` both have two sharding items. Item 0 of `report` runs when item 0 of `import` completes a round. It does not wait for item 1 of `import`.

Edge cases:

- **Manual trigger.** If you trigger the job by hand, only its ready sharding items run. If none is ready, nothing runs, and the job listeners are not called.
- **Trigger while running.** An upstream job completes a round, which triggers the dependent job. If the job is still running, the trigger is kept. The job then runs once more after the current run completes, even when `misfire` is `false`. Several triggers during one run still lead to one more run.
- **Failed run.** If a sharding item fails, its round is not used up. The item runs again at the next trigger. The next trigger comes when an upstream job completes a round, or when you trigger the job by hand. So `execute` must be safe to run again for the same data.
- **Several rounds at once.** If the upstream jobs complete several rounds while the job waits, one run covers all of them.
- **Cycles.** A job which depends on itself is rejected. A job whose dependencies form a loop is rejected too, for example `A` depends on `B` and `B` depends on `A`. ElasticJob rejects it when the job is set up, or when its configuration is updated.
- **Registry center failure.** If the registry center cannot record a completed round, ElasticJob logs an error. The dependent jobs are not notified of that round. The next successful run of the same sharding item records it and notifies them.
- **Registry center connection lost.** While the connection is lost, a round may run again. For example, a round which cannot be recorded as used up runs again at the next trigger. So a dependent job must be idempotent: running it twice for the same data must be safe.
- **Upstream job set up again.** If you remove the data of an upstream job and set it up again, its round count starts from zero. The dependent job starts tracking it again as soon as it sees the job set up, or within one minute at the latest. It then runs for the new rounds.
- **First start.** A dependent job which starts for the first time runs once for the rounds its upstream jobs have already completed. So it does not miss a round, whichever job starts first.
- **Upstream job added.** The rounds that the new upstream job has already completed count too. The dependent job runs once for all of them, as soon as every upstream job has a round it has not used up yet.
- **Upstream job removed and added again.** If you remove an upstream job from `dependsOn` and add it back, its earlier rounds count again, as for a new upstream job.
- **Dependent job removed.** Its upstream jobs stop notifying a dependent job that you remove.

### Common Listener Configuration

Configuration: no

### Distributed Listener Configuration

Configuration: no

The timeouts of a distributed listener are not configuration items. They are the constructor arguments of `AbstractDistributeOnceElasticJobListener`, which the subclass passes through `super(startedTimeoutMilliseconds, completedTimeoutMilliseconds)`.
For an example, see [Listener Development](/en/user-manual/usage/job-listener/listener-interface).

| Constructor Argument         | Data Type | Description                                                                                       |
| ---------------------------- |:--------- |:------------------------------------------------------------------------------------------------- |
| startedTimeoutMilliseconds   | long      | Maximum time in milliseconds to wait for all sharding items to start before the job is executed   |
| completedTimeoutMilliseconds | long      | Maximum time in milliseconds to wait for all sharding items to complete after the job is executed |

**startedTimeoutMilliseconds and completedTimeoutMilliseconds:**

Both timeouts must be positive, otherwise the constructor throws `IllegalArgumentException`. Use `Long.MAX_VALUE` to wait without a time limit.

Each job instance records in the registry center that its sharding items have started (or completed), then waits until all `shardingTotalCount` sharding items of the job have started (or completed).
The last instance to record its sharding items runs `doBeforeJobExecutedAtLastStarted` (or `doAfterJobExecutedAtLastCompleted`) once and wakes up the other instances.
The timeout is counted from the moment the instance starts to record its sharding items.
When it elapses, the instance clears the records of the whole job, which also releases the other waiting instances, and throws `JobSystemException` to the job error handler.
`doBeforeJobExecutedAtLastStarted` (or `doAfterJobExecutedAtLastCompleted`) is not called for that execution, but the sharding items are still executed after a start timeout.
While waiting, the instance logs a warning every 60 seconds with the number of sharding items recorded so far.

In the following cases not all sharding items of the job take part in an execution, so the wait can only end with the timeout:

- A failover execution only runs the sharding items taken over from a crashed instance.
- Disabled sharding items are not executed.
- When `monitorExecution` is enabled, an instance skips an execution if any of its sharding items is still running, so its sharding items are not recorded.

A finite timeout is recommended for such jobs.

## Event Tracing Configuration

### Configuration

| Name    | Data Type      | Default Value | Description                                 |
| ------- |:-------------- |:------------- |:------------------------------------------- |
| type    | String         |               | The type of event tracing storage adapter   |
| storage | Generics Type  |               | The object of event tracing storage adapter |
