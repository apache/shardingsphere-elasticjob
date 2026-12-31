+++
pre = "<b>3.2. </b>"
title = "Elastic Schedule"
weight = 2
chapter = true
+++

Elastic schedule is the most important feature in ElasticJob, which acts as a job processing system that enables the horizontal scaling of jobs by sharding, it's also the origin of the project name "ElasticJob".

## Sharding

A concept in ElasticJob to split the job, enabling the job to be executed in distributed environment, where every single server only executes one of the slice that is assigned to it.
ElasticJob is aware of the number of servers in an almost-real-time manner, with the increment/decrement number of the servers, it re-assigns the job slices to the distributed servers, maximizing the efficiency as the increment of resources.

To execute the job in distributed servers, a job will be divided into multiple individual job items, one or some of which will be executed by the distributed servers.

For example, if a job is divided into 4 slices, and there are two servers to execute the job, then each server is assigned 2 slices, undertaking 50% of the workload, as follows.

![Sharding Job](https://shardingsphere.apache.org/elasticjob/current/img/elastic/sharding.png)

### Sharding Item

ElasticJob doesn't directly provide the abilities to process the data, instead, it assigns the sharding items to the job servers, where the developers should process the sharding items and their business logic themselves.
The sharding item is numeric type, in the range of [0, size(slices) - 1].

### Customized sharding options

Customized sharding options can build a relationship with the sharding items, converting the sharding items' numbers to more readable business codes.

For example, to horizontally split the databases according to the regions, database A stores data from Beijing, database B stores data from Shanghai and database C stores data from Guangzhou.
If we configure only by the sharding items' numbers, the developers need the knowledge that 0 represents Beijing, 1 represents Shanghai and 2 represents Guangzhou.
Customized sharding options make the codes more readable, if we have customized options `0=Beijing,1=Shanghai,2=Guangzhou`, we can simply use `Beijing`, `Shanghai`, `Guangzhou` in the codes.

## Maximize the usage of resources

ElasticJob provides a flexible way to maximize the throughput of the jobs.
When new job server joins, ElasticJob will be aware of it from the registry, and will re-shard in the next scheduling process, the new server will undertake some of the job slices, as follows.

![scale out](https://shardingsphere.apache.org/elasticjob/current/img/elastic/sacle-out.png)

Configuring a larger number of sharding items than the number of servers, or better, a multiplier of the number of servers, makes it more reasonably for the job to leverage the resources, and assign the sharding items dynamically.

For example, we have 10 sharding items and there are 3 servers, the number of sharding items are server A = 0,1,2,9; server B = 3,4,5; server C = 6,7,8.
If the server C is down, then server A = 0,1,2,3,4 and B = 5,6,7,8,9, maximizing the throughput without losing any sharding item.

## High Availability

When a server is down when executing a sharding item, the registry is also aware of that, and the sharding item will be transferred to another living server, thus achieve the goal of high availability.
The unfinished job from a crashed server will be transferred and executed continuously, as follows.

![HA](https://shardingsphere.apache.org/elasticjob/current/img/elastic/ha.png)

Setting the total number of sharding items to 1 and more than 1 servers to execute the jobs makes the job run in the mode of `1` master and `n` slaves.
Once the servers that are executing jobs are down, the idle servers will take over the jobs and execute them in the next scheduling, or better, if the failover option is enabled, the idle servers can take over the failed jobs immediately.

## Implementation Principle

ElasticJob does not have a job scheduling center node, but the programs based on the deployment job framework trigger the scheduling when the corresponding time point is reached.
The registration center is only used for job registration and monitoring information storage. The main job node is only used to handle functions such as sharding and cleaning.

### Elastic Distributed Implementation

- The first server went online to trigger the main server election. Once the main server goes offline, the election is triggered again, and the election process is blocked. Only when the main server election is completed, other tasks will be performed.
- When a job server goes online, it will automatically register the server information to the registry, and automatically update the server status when it goes offline.
- The re-sharding flag will be updated when the master node is elected, the server goes offline, and the total number of shards or the label of the job changes.
- The sharding result removes the re-sharding flag, also the one which a change has set while the main server was sharding. If a server which can run the job goes online or offline, or the total number of shards or the label of the job changes, in the meantime, the main server shards again right after that, and the servers which are waiting for the sharding wait until the sharding result is up to date, instead of until the next trigger. A job with `staticSharding` does not shard again because a server goes online or offline. The main server shards at most three times in a row. If the job still keeps changing, it leaves the re-sharding flag for the next trigger, and the servers which are waiting keep waiting for the sharding of the next trigger, as they do whenever the re-sharding flag exists, but at most for `maxWaitMillis`, after which the timeout is reported to the error handler of the job and they go on with the sharding result as it is.
- When a scheduled task is triggered, if it needs to be sharded again, it will be sharded by the main server. The sharding process is blocked, and the task can be executed after the sharding ends.
 If the main server goes offline during the sharding process, the master server will be elected first and then perform sharding.
- From the previous description, in order to maintain the stability of the job runtime, only the sharding status will be marked during the running process, and the sharding will not be re-sharded. Sharding can only occur before the next task is triggered.
- Each execution of sharding will sort instances by server IP to ensure that the sharding result will not produce large fluctuations.
- Realize the failover function, actively grab the unallocated shards after a certain server is executed, and actively search for available servers to perform tasks after a certain server goes offline.

### Registry Data Structure

The registration center creates a job name node under the defined namespace to distinguish different jobs, so once a job is created, the job name cannot be modified. If the name is modified, it will be regarded as a new job. 
There are 6 data sub-nodes under the job name node, namely config, instances, graceful-shutdown, sharding, servers and leader.

### config node

Job configuration information, stored in YAML format.

### instances node

Job running instance information, the child node is the primary key of the current job running instance.
The primary key of the job running instance is composed of the IP address of the job running server and an instance suffix, separated by `@-@`, such as `172.17.0.2@-@1-3f2a9c1e`. An IPv6 address is written in the canonical compressed form, such as `2001:db8::1@-@1-3f2a9c1e`.
The instance suffix is composed of the PID and an 8-digit hexadecimal random number generated once after each JVM process starts, and all jobs in the same JVM share the same instance suffix.
Therefore, even if Docker containers on different hosts have the same IP address and PID, their primary keys of the job running instance are still different.
The primary keys of the job running instance are all ephemeral nodes, which are registered when the job instance is online and automatically cleaned up when the job instance is offline. The registry monitors the changes of these nodes to coordinate the sharding and high availability of distributed jobs.
You can write TRIGGER in the job running instance node to indicate that the instance will be executed once immediately.

### graceful-shutdown node

A job running instance which shuts down gracefully writes a child node named after its primary key here, before it removes its node under instances.
The node value lists the sharding items which the job running instance is still executing, separated by commas, and is empty if there are none.
The other job running instances do not take over the sharding items which the node lists, as long as the node exists.
The node is an ephemeral node, so it is removed with the session of the job running instance, and failover takes over the sharding items which are still running on it then.

### sharding node

Job sharding information. The child node is the sharding item sequence number, starting from zero and ending with the total number of shards minus one.
The child node of the sharding item sequence number stores detailed information. The child node under each shard is used to control and record the running status of the shard.
Node details description:

| Child node name | Ephemeral node | Description                                                                                                                        |
|-----------------|:---------------|:-----------------------------------------------------------------------------------------------------------------------------------|
| instance        | NO             | The primary key of the job running instance that executes the shard                                                                |
| fence           | NO             | The fencing token of the latest assignment of the shard item and the primary key of the job running instance it is assigned to, as `<token>:<primary key>`. The primary key is empty if a resharding has assigned the shard item to no instance |
| instance\fenced | NO             | Written together with the `instance` node by a version which writes the `fence` node, with the fencing token of that sharding as its value. Without it, a version without fencing tokens has written the `instance` node, which then decides which instance runs the shard item |
| running         | YES/NO         | The running state of the shard item, the node value is the primary key of the job running instance that is executing the shard.<br/>Only valid when monitorExecution is configured.<br/>It is a persistent node when failover is enabled, so that the running shard items can still be found after a job instance crashes and failover can be performed; otherwise it is an ephemeral node |
| failover        | YES            | If the shard item is assigned to another job server by failover, this node value records the primary key of the job running instance that executes the shard |
| misfire         | NO             | Whether to restart the missed task                                                                                                 |
| disabled        | NO             | Whether to disable this shard                                                                                                      |

A job with a single shard item and the `SINGLE_SHARDING_BALANCE` sharding strategy also writes two nodes directly under the job name node: `next-job-instance-ip`, the server IP of the instance which runs the shard item next (if several instances have this IP, the `fence` node names the one which runs it), and `fenced-next-job-instance-ip`, the server IP which a version that writes the `fence` node has written there last. While such a version writes the next one, the latter holds the old and the new server IP, separated by a comma. A server IP in `next-job-instance-ip` which the latter does not hold has been written by a version without fencing tokens, and it then decides which instance runs the shard item.

### servers node

Job server information, the child node is the IP address of the job server. An IPv6 address is written in the canonical compressed form, such as `2001:db8::1`.
You can write DISABLED in the IP address node to indicate that the server is disabled.
Under the new cloud-native architecture, the servers node is greatly weakened, only including controlling whether the server can be disabled.
In order to achieve the core of the job more purely, the server function may be deleted in the future, and the ability to control whether the server is disabled should be delegated to the automated deployment system.

### leader node

The master node information of the job server is divided into three sub-nodes: election, sharding and failover.
They are used for master node election, sharding and failover processing respectively.

The leader node is an internally used node. If you are not interested in the principle of the job framework, you don't need to pay attention to this node.

| Child node name           | Ephemeral node | Description                                                                                                                                                                                                                                                                                                                                            |
|---------------------------|:---------------|:-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| election\instance         | YES            | The primary key of the job running instance of the master node.<br />Once the node is deleted, a re-election will be triggered.<br />All operations related to the master node will be blocked during the re-election process.                                                                                                                         |
| election\latch            | NO             | Distributed locks elected by the master node<br />Used for distributed locks of curator                                                                                                                                                                                                                                                                |
| sharding\necessary        | NO             | The flag for re-sharding. If the total number of shards or the label of the job changes, or the job server node goes online or offline or enabled/disabled, as well as the master node election, the re-sharded flag will be triggered. The master node sets it again itself if the sharding result is already outdated when it is written, and then shards again right away, with at most three shardings in a row. The master node is re-sharded without being interrupted in the middle<br />The sharding will not be triggered when the job is executed |
| sharding\processing       | YES            | The node held by the master node during sharding.<br />If there is this node, all job execution will be blocked until the sharding ends.<br />The master node holds it while it shards again, until the sharding result is up to date or it has sharded three times in a row.<br />The ephemeral node will be deleted when the master node sharding is over or the master node crashes                                                                                                      |
| sharding\fencing-token    | NO             | The last fencing token which has been given out for an assignment of shard items.<br />It is increased whenever shard items are assigned again, by sharding or by failover, when a job with a single shard item and the `SINGLE_SHARDING_BALANCE` sharding strategy moves on to the next job running instance, or when a job running instance takes back a shard item which the sharding has assigned to it. The assignment writes it to the `fence` node of each shard item it assigns, and the job gets the token of its shard item from `ShardingContext#getFencingToken()`                         |
| failover\items\shard item | NO             | Once a job crashes, it will record to this node.<br />When there is an idle job server, it will grab the job items that need to failover from this node                                                                                                                                                                                                |
| failover\items\latch      | NO             | Distributed locks used when allocating failover shard items.<br /> Used by curator distributed locks                                                                                                                                                                                                                                                   |
