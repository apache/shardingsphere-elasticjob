+++
pre = "<b>8. </b>"
title = "FAQ"
weight = 8
chapter = true
+++

## 1. Why do some compiling errors appear?

Answer:

`ElasticJob` uses `lombok` to enable minimal coding. For more details about using and installment, please refer to the official website of [lombok](https://projectlombok.org/download).

## 2. Does ElasticJob support dynamically adding jobs?

Answer:

For the concept of dynamically adding job, everyone has a different understanding.

`ElasticJob` is provided in jar package, which is started by developers or operation. When the job is started, it will automatically register job information to the registry center, and the registry center will perform distributed coordination, so there is no need to manually add job information in the registry center.
However, registry center has no affiliation with the job server, can't control the distribution of single-point jobs to other job machines, and also can't start the job of remote server.
`ElasticJob` doesn't support ssh secret management and other functions.

In summary, `ElasticJob` has supported basic dynamically adding jobs, but it can't be fully automated.

## 3. Why is the job configuration modified in the code or Spring XML file, but the registry center is not updated?

Answer:

`ElasticJob` adopts a decentralized design. If the configuration of each client is inconsistent and is not controlled, the configuration of the client which is last started will be the final configuration of the registry center.

`ElasticJob` proposes the concept of `overwrite`, which can be configured through `JobConfiguration` or `Spring` namespace.
`overwrite=true` indicates that the client's configuration is allowed to override the registry center, and on the contrary is not allowed.
If there is no configuration of related jobs in the registry center, regardless of whether the property of `overwrite` is configured, the client's configuration will be still written into the registry center.

## 4. What happens if the job can't communicate with the registry center?

Answer:

In order to ensure the consistency of the job in the distributed system, once the job can't communicate with the registry center, the job will stop immediately, but the job's process will not exit.
The purpose of this is to prevent the assignment of the shards executed by the node that has lost contact with the registry center to another node when the job is re-sharded, causing the same shard to be executed on both nodes at the same time.
When the node resumes contact with the registry center, it will re-participate in the sharding and resume execution of the newly shard.

## 5. What are the usage restrictions of `ElasticJob`?

Answer:

* After the job start successfully, modifying the job name is regarded as a new job, and the original job is discarded.

* It will be triggered re-sharding if the server changes, or if the sharding item is modified; re-sharding will cause the running streaming job to stop after the job is executed, and this job will return to normal after the re-sharding is finished.

* Enable `monitorExecution` to realize the function of distributed job idempotence (that is, the same shard will not be run on different job servers), but `monitorExecution` has a greater impact on the performance of jobs executed in a short period of time (such as second-level triggers). It is recommended to turn it off and realize idempotence by yourself.

## 6. What should you do if you suspect that `ElasticJob` has a problem in a distributed environment, but it cannot be reproduced and cannot be debugged in the online environment?

Answer:

Distributed problems are very difficult to debug and reproduce. For this reason, `ElasticJob` provides the `dump` command.

If you suspect a problem in some scenarios, you can refer to the [dump](/en/user-manual/operation/dump/) document to submit the job runtime information to the community.
`ElasticJob` masks `IP` addresses and, in the settings of the RDB tracing data source, values whose keys name a password, secret, token, API key, user, URL or connection properties, but not other content such as `props` and `jobParameter` of the job, so check the dump file for secrets before you share it.

## 7. Why can't the Console page display normally?

Answer:

Make sure that the `Web Console`'s version is consistent with `ElasticJob`, otherwise it will become unavailable.

## 8. Why is the job state shard to be adjusted in the Console?

Answer:

Shard to be adjusted indicates the state when the job has started but has not yet obtained the shard.

## 9. Why is there a task scheduling delay in the first startup?

Answer:

ElasticJob will obtain the local IP when performing task scheduling, and it may be slow to obtain the IP for the first time. Try to set `-Djava.net.preferIPv4Stack=true`.
Do not set it on a host that has no IPv4 address, because the JVM cannot see IPv6 addresses with this option.


## 10. In Windows env, run ShardingSphere-ElasticJob-UI, could not find or load main class org.apache.shardingsphere.elasticjob.lite.ui.Bootstrap. Why?

Answer:

Some decompression tools may truncate the file name when decompressing the ShardingSphere-ElasticJob-UI binary package, resulting in some classes not being found

Open cmd.exe and execute the following command:

```bash
tar zxvf apache-shardingsphere-elasticjob-${RELEASE.VERSION}-lite-ui-bin.tar.gz
```

## 11. Unable to obtain a suitable IP in the case of multiple network interfaces

Answer: 

You may specify interface by system property `elasticjob.preferred.network.interface` or specify IP by system property `elasticjob.preferred.network.ip`.

For example

1. specify the interface eno1: `-Delasticjob.preferred.network.interface=eno1`.
1. specify network addresses, 192.168.0.100: `-Delasticjob.preferred.network.ip=192.168.0.100`.
1. specify network addresses for regular expressions, 192.168.*: `-Delasticjob.preferred.network.ip=192.168.*`.
1. specify IPv6 addresses by prefix, 2001:db8: `-Delasticjob.preferred.network.ip=2001:db8:`.
1. use the IPv6 address first on a host which has both IPv4 and IPv6 addresses: `-Delasticjob.preferred.network.ipv6=true`.

## 12. During the zk authorization upgrade process, there was a false death of the instance during the rolling deployment process, and even if the historical version was rolled back, there was still false death.

Answer:

During the rolling deployment process, competitive election leaders will be triggered, and instances with passwords will encrypt the zk directory, making instances without passwords inaccessible, ultimately leading to overall election blocking.

For example

Through the logs, it can be found that an -102 exception will be thrown:

```bash
xxxx-07-27 22:33:55.224 [DEBUG] [localhost-startStop-1-EventThread] [] [] [] - o.a.c.f.r.c.TreeCache : processResult: CuratorEventImpl{type=GET_DATA, resultCode=-102, path='/xxx/leader/election/latch/_c_bccccdcc-1134-4e0a-bb52-59a13836434a-latch-0000000047', name='null', children=null, context=null, stat=null, data=null, watchedEvent=null, aclList=null}
```

1. If you encounter the issue of returning to the historical version and still pretending to be dead during the upgrade process, it is recommended to delete all job directories on zk and restart the historical version afterwards.
2. Calculate a reasonable job execution gap, such as when the job will not trigger from 21:00 to 21:30 in the evening. During this period, first stop all instances, and then deploy all versions with passwords online.

## 13. How to aggregate the results of all sharding items?

Answer:

ElasticJob does not collect the results of sharding items. Save them in external storage and aggregate them in a distributed listener:

1. In `execute()`, save the result of the sharding item to external storage, such as Redis or a database. Use the job name, a run key and the sharding item as the key.
1. Implement a listener that extends `AbstractDistributeOnceElasticJobListener`.
   After all sharding items of the job have registered as completed, its `doAfterJobExecutedAtLastCompleted` method is called once, on one of the job instances.
   The `ShardingContexts` passed to it only contains the sharding items of that instance, so read the results of items `0` to `shardingTotalCount - 1` from the storage, aggregate them and then delete them.
1. Register the listener through SPI and add its type to `jobListenerTypes` of the job.

Each run needs its own run key, so that the results of different runs are not mixed up.
All sharding items of a run and the listener must be able to work out the same key, for example from the scheduled time of the run or from the business date that the run processes.
Do not use the task ID as the run key. It is made of the job name, the sharding items, the execution type and the job instance ID.
It contains no time, so it stays the same from run to run as long as the sharding does not change.

```java
public class MyJob implements SimpleJob {
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        // Process the data of shardingContext.getShardingItem(), then save the result
        // under (shardingContext.getJobName(), runKey, shardingContext.getShardingItem()).
    }
}
```

```java
public class MyResultAggregationListener extends AbstractDistributeOnceElasticJobListener {
    
    private static final long STARTED_TIMEOUT_MILLISECONDS = 60_000L;
    
    private static final long COMPLETED_TIMEOUT_MILLISECONDS = 600_000L;
    
    public MyResultAggregationListener() {
        super(STARTED_TIMEOUT_MILLISECONDS, COMPLETED_TIMEOUT_MILLISECONDS);
    }
    
    @Override
    public void doBeforeJobExecutedAtLastStarted(final ShardingContexts shardingContexts) {
    }
    
    @Override
    public void doAfterJobExecutedAtLastCompleted(final ShardingContexts shardingContexts) {
        for (int item = 0; item < shardingContexts.getShardingTotalCount(); item++) {
            // Read the result saved under (shardingContexts.getJobName(), runKey, item).
            // A missing result means that the sharding item did not finish successfully.
        }
        // Aggregate the results, then delete them.
    }
    
    @Override
    public String getType() {
        return "RESULT_AGGREGATION";
    }
}
```

Add the class name of the listener to `META-INF/services/org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener`:

```
com.example.MyResultAggregationListener
```

Then add the listener type to the job configuration, for example `JobConfiguration.newBuilder("myJob", 3).jobListenerTypes("RESULT_AGGREGATION")`.

The listener is created through SPI with its no-argument constructor, not by Spring, so it has to create or look up its storage client by itself.
The constructor arguments are the timeouts in milliseconds for waiting until all sharding items have started and completed.
Use finite values, and make the completed timeout longer than the longest run of a sharding item.
If not all sharding items complete within the timeout, for example because a job instance went down, the wait ends with an exception that is passed to the job error handler,
and `doAfterJobExecutedAtLastCompleted` is not called for that run.
See [Distributed Listener Configuration](/en/user-manual/configuration/#distributed-listener-configuration) for details.

## 14. Does ElasticJob support IPv6?

Answer:

Yes. ElasticJob uses an IPv4 address of the job server first, and uses an IPv6 address if the job server has no available IPv4 address.
To use the IPv6 address first, set `-Delasticjob.preferred.network.ipv6=true`. To specify the IP address of the job server directly, set `-Delasticjob.instance.ip=2001:db8::1`.

For details, see the section "IPv6" of the [Deploy Guide](/en/user-manual/operation/deploy-guide).

## 15. Why does `Sharding item for job '<name>' is empty.` appear in the tracing table?

Answer:

When a job instance receives no sharding items for a round, `ElasticJobExecutor` stops early without running the job and posts the message `Sharding item for job '<name>' is empty.` as a `JobStatusTraceEvent` with status `TASK_FINISHED` (except for a dependent job with no ready sharding item on a trigger, which returns before posting this message).
It appears in the `message` column of `JOB_STATUS_TRACE_LOG` (see [Table Structure](/en/user-manual/usage/tracing/table-structure)) and in any tracing listener or tool that reads `JobStatusTraceEvent`. It is also logged at `TRACE` level.

Despite looking like an error, it is normal in these cases:

1. **More instances than sharding items**: for example, with `shardingTotalCount=1` and three instances, only one instance holds item `0` and the other two hold none.
1. **Disabled server or sharding items**: the instance's server is disabled (`servers/<ip>` holds `DISABLED`, via `JobConfiguration#disabled` or `JobOperateAPI#disable`), or all sharding items assigned to the instance are disabled (`sharding/<item>/disabled`, via `ShardingOperateAPI#disable`).
1. **Waiting for the next sharding**: the instance joined after the last sharding and holds no item until the next sharding runs. With `staticSharding` enabled, instances going online do not trigger resharding, so a newly joined instance gets no item until `shardingTotalCount` or `label` changes or the job is resharded.
1. **Job with a `label`**: a job with a `label` only runs on available instances that have that exact label (case-sensitive, surrounding whitespace ignored) in `elasticjob.instance.labels` (or environment variable `ELASTICJOB_INSTANCE_LABELS`). An instance without the label gets no item. If no available instance has the label when sharding runs, no item is assigned to any instance at all (`sharding/<item>/instance` nodes are cleared and the leader logs a warning) until an instance with the label comes online.
1. **Failover takeover**: when `failover` is enabled and another instance has taken over all sharding items assigned to this instance (`sharding/<item>/failover`), this instance skips them for that round.
1. **Single-sharding rotation (`SINGLE_SHARDING_BALANCE`)**: rotation sets `next-job-instance-ip` to the server IP of the next instance and `sharding/0/fence` to `fencingToken:jobInstanceId` for that instance without rewriting `sharding/0/instance`, so instances not selected by the rotation (including the instance assigned by the last sharding) receive an empty sharding item list until their turn comes again.
1. **Other execution's `running` nodes with `monitorExecution` enabled**: an ordinary overlapping trigger on one instance is recorded as a Quartz misfire and does not print this message. This case applies when all sharding items assigned to this instance already have a `sharding/<item>/running` node from another execution (so `ExecutionContextService` filters them out before execution), unless this instance kept an execution running after a timeout or a shutdown. If a kept item is still running in this JVM, the next trigger takes the misfire path in `ElasticJobExecutor` and reports `Previous job '<name>' - shardingItems '...' is still running, misfired job will start after previous job completed.` instead.

To tell whether you are hitting a normal case or a defect, inspect the current sharding assignment (see [Operation API](/en/user-manual/usage/operation-api/)):

- `ShardingStatisticsAPI#getShardingInfo(jobName)` returns each item's `serverIp`, `instanceId`, `status` (`DISABLED`, `RUNNING`, `SHARDING_FLAG`, or `PENDING`), and `failover`. If an item has no online instance, `serverIp` and `instanceId` are `null`, and `status` is `SHARDING_FLAG` (unless `DISABLED` or `RUNNING`). For `SINGLE_SHARDING_BALANCE` jobs, rotation does not rewrite `sharding/0/instance`, so it keeps showing the instance assigned by the last sharding rather than the current rotation holder (for example, with instances A, B, and C, rotating from A to B to C leaves it showing A).
- `JobStatisticsAPI#getJobBriefInfo(jobName)` returns the job-level summary (`status`, `instanceCount`, and `shardingTotalCount`). Its `status` is `SHARDING_FLAG` (when not `CRASHED` or `DISABLED`) if no item has an instance or an item points to an instance not listed under `instances`.
- In the registry center, check `sharding/<item>/instance` for the assigned instance ID (for `SINGLE_SHARDING_BALANCE`, rotation does not rewrite it, so it keeps showing the instance assigned by the last sharding), `instances/<instanceId>` for online instances, `servers/<ip>` for `DISABLED`, `sharding/<item>/disabled` for disabled items, and `sharding/<item>/running` for running items. For `SINGLE_SHARDING_BALANCE`, check `sharding/0/fence` (`fencingToken:jobInstanceId`) for the current rotation holder and `next-job-instance-ip` for the server IP of the next instance.

If every sharding item is assigned to an online instance and the job simply does not run on the other instances, or one of the normal cases above applies, the message is expected.
Report a defect if either of the following happens:

- A sharding item still has no online instance assigned after the next fire triggers resharding, even though an available instance eligible to run the job is online (the server and item are enabled, the job is not missing an instance with its `label`, `staticSharding` is disabled, and the previous holder did not leave after executing the last fire of the CRON expression). Right after a restart before the next fire, an item may still point at the old instance ID because resharding only runs at the next fire; with `staticSharding` enabled, neither listeners nor reconcile reshard existing assignments when instances go offline; and an instance that left after its last fire keeps its items.
- An instance of a job with `failover` disabled does not execute a sharding item assigned to it in `sharding/<item>/instance`, even though the server (`servers/<ip>`) and item (`sharding/<item>/disabled`) are enabled, for a dependent job the item is ready, `sharding/<item>/running` does not exist (with `monitorExecution` enabled), and, for `SINGLE_SHARDING_BALANCE`, rotation has not moved item `0` to another instance (check `sharding/0/fence`, which holds `fencingToken:jobInstanceId`, and `next-job-instance-ip`, which holds the server IP).

On ElasticJob `3.0.5` and earlier versions, seeing this message after a restart can be a known stale-cache defect, though you should check the normal cases above first because a disabled server or item or a `label` mismatch prints the same message.
Instances read sharding item owners from an asynchronous local cache, so a restarted single instance could read its previous instance ID and skip execution, and with several instances a follower could skip or duplicate sharding items in the same way ([#2583](https://github.com/apache/shardingsphere-elasticjob/pull/2583)).
This is fixed in `3.0.6` by reading `sharding/<item>/instance` directly from the registry center.
