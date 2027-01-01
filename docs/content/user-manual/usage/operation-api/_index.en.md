+++
title = "Operation API"
weight = 4
chapter = true
+++

ElasticJob provides a Java API, which can control the life cycle of jobs in a distributed environment by directly operating the registry.

The module is still in incubation. Possible dependency configurations are as follows,

```xml
<dependency>
  <groupId>org.apache.shardingsphere.elasticjob</groupId>
  <artifactId>elasticjob-lifecycle</artifactId>
  <version>${elasticjob.version}</version>
</dependency>
```

## Configuration API

Class name: `org.apache.shardingsphere.elasticjob.lifecycle.api.JobConfigurationAPI`

### Get job configuration

Method signature: `JobConfigurationPOJO getJobConfiguration(String jobName)`

* **Parameters:** 
  * jobName — Job name

* **Returns:** Job configuration object

### Update job configuration

Method signature: `void updateJobConfiguration(JobConfigurationPOJO jobConfig)`

* **Parameters:** 
  * jobConfig — Job configuration object

### Remove job configuration 

Method signature: `void removeJobConfiguration(String jobName)`

* **Parameters:** 
  * jobName — Job name

Removes all the data of the job from the registry center, including its configuration. Every online instance of the job shuts down, because its instance is removed.
The instances shut down after a delay, so an instance which is slow to shut down may write data of the job again after it has been removed. In this case call the method again to clear the data.
Do not set up a job with the same name while you remove it. ElasticJob does not support this.
An empty or blank job name is rejected with `IllegalArgumentException`, and so is a name with `/` unless a job is stored under it.

## Operation API

Class name: `org.apache.shardingsphere.elasticjob.lifecycle.api.JobOperateAPI`

`serverIp` is the IP address of the job server, which is the name of the child node of the `servers` node. An IPv6 address may be written in any form, it is converted to the canonical compressed form, such as `2001:db8::1`.

### Trigger job execution

The job will only trigger execution if it does not conflict with the currently running job, and this flag will be automatically cleared after it is started.

[Tracing](/en/user-manual/usage/tracing/table-structure) records the execution source `MANUAL_TRIGGER` for such an execution of a job with a schedule, and `NORMAL_TRIGGER` for a one-off job.

Method signature: `void trigger(String jobName)`

* **Parameters:**
  * jobName — Job name

### Disable job

Method signature: `void disable(String jobName, String serverIp)`

* **Parameters:**
  * jobName — Job name, or `null` to address `serverIp` in every job that has a `servers/<ip>` node for it
  * serverIp — Job server IP address, or `null` to address every server of `jobName`

Writes `DISABLED` to the `servers/<ip>` node of each target job in the registry center. It does not modify the `config` node, so `disabled` in the stored job configuration stays unchanged (for example, `false`).

At least one of `jobName` and `serverIp` must be non-null; passing `null` for both throws `IllegalArgumentException`. An `IllegalArgumentException` is thrown, and nothing is written, if a job name is given and the job does not exist. When both `jobName` and `serverIp` are given for an existing job, `servers/<ip>` is created if it does not exist yet.

Running executions are not interrupted. Updating `servers/<ip>` marks the job for resharding at the next trigger, and the disabled server receives no sharding items at the next sharding. If `staticSharding` is enabled and the job has already been sharded, updating `servers/<ip>` does not trigger resharding, though the disabled server still receives no sharding items on subsequent triggers.

`JobConfiguration#disabled` controls what a starting instance writes to `servers/<ip>`, rather than runtime disabling. When a job instance starts or restarts, it overwrites its `servers/<ip>` node with `DISABLED` or `ENABLED` according to the effective `JobConfiguration#disabled` (read from the stored `config` node, or from the local configuration when `config` does not exist yet or `overwrite` is `true`). As a result, a server disabled through this API is enabled again when its process restarts with effective `disabled=false`. When a running instance reconnects to the registry center, it keeps an existing `servers/<ip>` node unchanged and writes the status from the stored `JobConfiguration#disabled` only if the node is absent, for example because another instance removed it as an offline server during the disconnection.

### Enable job

Method signature: `void enable(String jobName, String serverIp)`

* **Parameters:**
  * jobName — Job name, or `null` to address `serverIp` in every job that has a `servers/<ip>` node for it
  * serverIp — Job server IP address, or `null` to address every server of `jobName`

Writes `ENABLED` to the `servers/<ip>` node of each target job in the registry center. It does not modify the `config` node, so `disabled` in the stored job configuration stays unchanged.

At least one of `jobName` and `serverIp` must be non-null; passing `null` for both throws `IllegalArgumentException`. An `IllegalArgumentException` is thrown, and nothing is written, if a job name is given and the job does not exist. When both `jobName` and `serverIp` are given for an existing job, `servers/<ip>` is created if it does not exist yet.

Running executions are not interrupted. Updating `servers/<ip>` marks the job for resharding at the next trigger, so the enabled server can receive sharding items again at the next sharding. If `staticSharding` is enabled and the job has already been sharded, updating `servers/<ip>` does not trigger resharding, and the enabled server resumes any sharding items still assigned to it.

Startup, restart, and reconnect follow the same `JobConfiguration#disabled` rules as `disable`. Restarting the process overwrites `servers/<ip>` from the effective `JobConfiguration#disabled`, so a server enabled through this API is disabled again if it restarts with effective `disabled=true`. Reconnecting to the registry center keeps an existing `servers/<ip>` node unchanged and writes the status from the stored `JobConfiguration#disabled` only if the node is absent.

### Shutdown scheduling job

Method signature: `void shutdown(String jobName, String serverIp)`

* **Parameters:**
  * jobName — Job name
  * serverIp — IP address of the job server

The job instance does not stop at once. The API removes the instance node of the job from the registry center, and the job instance stops scheduling only after it has confirmed the removal about 3 seconds later.
The registry center also removes the instance node when the session of the job instance expires, for example after a long network outage, and the job instance must keep running in that case.
So the job instance stops only if the instance node is still missing after the confirmation and its connection to the registry center was not interrupted in the meantime.
Otherwise it registers itself again once the connection is restored, and the shutdown has to be requested again.

### Remove job

Method signature: `void remove(String jobName, String serverIp)`

* **Parameters:**
  * jobName — Job name
  * serverIp — IP address of the job server

### Dump job

Method signature: `String dump(String jobName, String instanceIp, int dumpPort) throws IOException`

* **Parameters:**
  * jobName — Job name
  * serverIp — IP address of the job server
  * dumpPort — Dump port

## Operate sharding API

Class name: `org.apache.shardingsphere.elasticjob.lifecycle.api.ShardingOperateAPI`

### Disable job sharding

Method signature: `void disable(String jobName, String item)`

* **Parameters:**
  * jobName — Job name
  * item — Job sharding item

`item` must be a number from `0` to `shardingTotalCount - 1` of a job whose configuration is stored, otherwise `IllegalArgumentException` is thrown.

### Enable job sharding

Method signature: `void enable(String jobName, String item)`

* **Parameters:**
  * jobName — Job name
  * item — Job sharding item

Earlier versions accepted an `item` which is not a number, which stops a job with `failover` enabled. Enabling that `item` removes it.

## Job statistics API

Class name: `org.apache.shardingsphere.elasticjob.lifecycle.api.JobStatisticsAPI`

### Get the total count of jobs

Method signature: `int getJobsTotalCount()`

* **Returns:** the total count of jobs

### List all job names

Method signature: `Collection<String> getAllJobNames()`

The registry center implementation lists the root nodes once and returns job names in ascending order, excluding `elasticjob-probe`.
It includes jobs without a configuration, just as `getJobsTotalCount()` does. For these jobs, `getJobBriefInfo(name)` returns `null`.
To display a page of jobs, select the names for that page and request brief information only for those names.

### Get brief job information

Method signature: `JobBriefInfo getJobBriefInfo(String jobName)`

* **Parameters:**
  * jobName — Job name
 
* **Returns:** The brief job information, or `null` if the configuration is missing. Both this method and `getAllJobsBriefInfo()` include the configured `label`, which is `null` if it is missing, empty or contains only whitespace.

### Get brief information about all jobs.

Method signature: `Collection<JobBriefInfo> getAllJobsBriefInfo()`

* **Returns:** Brief collection of all job information

### Get brief information of all jobs under this IP

An IPv6 address may be written in any form, it is converted to the canonical compressed form, such as `2001:db8::1`.

Method signature: `Collection<JobBriefInfo> getJobsBriefInfo(String ip)`

* **Parameters:**
  * ip — server IP
 
* **Returns:** Brief collection of job information

## Job server status display API

Class name: `org.apache.shardingsphere.elasticjob.lifecycle.api.ServerStatisticsAPI`

### Total count of job servers

Method signature: `int getServersTotalCount()`

* **Returns:** Get the total count of job servers

### Get brief information about all job servers

Method signature: `Collection<ServerBriefInfo> getAllServersBriefInfo()`

* **Returns:** Brief collection of job information

## Job sharding status display API

Class name: `org.apache.shardingsphere.elasticjob.lifecycle.api.ShardingStatisticsAPI`

### Get job sharding information collection

Method signature: `Collection<ShardingInfo> getShardingInfo(String jobName)`

* **Parameters:**
  * jobName — Job name
 
* **Returns:** The collection of job sharding information
