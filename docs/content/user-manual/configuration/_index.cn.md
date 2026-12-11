+++
pre = "<b>4.1.2 </b>"
title = "配置手册"
weight = 2
chapter = true
+++

通过配置可以快速清晰的理解 ElasticJob 所提供的功能。

本章节是 ElasticJob 的配置参考手册，需要时可当做字典查阅。

ElasticJob 提供了 3 种配置方式，用于不同的使用场景。

## 注册中心配置项

ElasticJob 支持多种注册中心类型，详细配置请参见[注册中心配置](/cn/user-manual/configuration/registry-center)。

### 支持的注册中心类型

| 注册中心类型 | 说明 |
|-------------|------|
| [ZooKeeper](/cn/user-manual/configuration/registry-center/zookeeper) | Apache ZooKeeper，分布式协调服务 |
| [etcd](/cn/user-manual/configuration/registry-center/etcd) | etcd3，分布式键值存储 |
| [Nacos](/cn/user-manual/configuration/registry-center/nacos) | Nacos 3.x，动态服务发现与配置管理 |
| [Memory](/cn/user-manual/configuration/registry-center/memory) | 内置进程内实现，仅用于单元测试与本地开发 |

### 通用配置属性

| 属性名                           | 类型     | 描述                  |
|-------------------------------|:-------|:--------------------|
| serverLists                   | String | 连接注册中心服务器的列表 |
| namespace                     | String | 注册中心的命名空间     |
| connectionTimeoutMilliseconds | int    | 连接超时毫秒数             |

### 核心配置项说明

**serverLists:**

包括 IP 地址和端口号，多个地址用逗号分隔。
- ZooKeeper: `host1:2181,host2:2181`
- etcd: `http://host1:2379,http://host2:2379`


## 作业配置项

### 可配置属性

| 属性名                               | 类型         | 缺省值            | 描述                   |
|-----------------------------------|:-----------|:---------------|:---------------------|
| jobName                           | String     |                | 作业名称                 |
| shardingTotalCount                | int        |                | 作业分片总数               |
| cron                              | String     |                | CRON 表达式，用于控制作业触发时间  |
| timeZone                          | String     |                | CRON 的时区设置           |
| shardingItemParameters            | String     |                | 个性化分片参数              |
| jobParameter                      | String     |                | 作业自定义参数              |
| monitorExecution                  | boolean    | true           | 监控作业运行时状态            |
| failover                          | boolean    | false          | 是否开启任务执行失效转移         |
| misfire                           | boolean    | true           | 是否开启错过任务重新执行         |
| maxTimeDiffSeconds                | int        | -1（不检查）        | 最大允许的本机与注册中心的时间误差秒数  |
| reconcileIntervalMinutes          | int        | 10             | 修复作业服务器不一致状态服务调度间隔分钟 |
| jobShardingStrategyType           | String     | AVG_ALLOCATION | 作业分片策略类型             |
| jobExecutorThreadPoolSizeProviderType | String | CPU            | 作业线程池处理策略            |
| jobErrorHandlerType               | String     |                | 作业错误处理策略             |
| jobListenerTypes                  | `Collection<String>` | 空（不使用监听器） | 作业监听器类型            |
| description                       | String     |                | 作业描述信息               |
| props                             | Properties |                | 作业属性配置信息             |
| disabled                          | boolean    | false          | 作业是否禁止启动             |
| overwrite                         | boolean    | false          | 本地配置是否可覆盖注册中心配置      |
| label                             | String     |                | 作业标签，目前不影响调度          |
| staticSharding                    | boolean    | false          | 首次分片后是否固定分片结果         |
| maxWaitMillis                     | long       | 60000          | 分片、主节点选举等协调等待循环放弃等待前的最长阻塞时间（毫秒） |
| shutdownAfterLastFire             | boolean    | false          | CRON 表达式最后一次触发后，是否关闭本实例上的作业 |

### 核心配置项说明

**shardingItemParameters:**

分片序列号和参数用等号分隔，多个键值对用逗号分隔。
分片序列号从0开始，不可大于或等于作业分片总数。
如：0=a,1=b,2=c

**jobParameter:**

可通过传递该参数为作业调度的业务方法传参，用于实现带参数的作业
例：每次获取的数据量、作业实例从数据库读取的主键等。

**monitorExecution:**

每次作业执行时间和间隔时间均非常短的情况，建议不监控作业运行时状态以提升效率。
因为是瞬时状态，所以无必要监控。请用户自行增加数据堆积监控。并且不能保证数据重复选取，应在作业中实现幂等性。
每次作业执行时间和间隔时间均较长的情况，建议监控作业运行时状态，可保证数据不会重复选取。

`monitorExecution` 为 `false` 时，作业不会在注册中心为分片项写入 `running` 节点，因此：

- 失效转移不再生效。作业实例崩溃时，需要转移的分片项是通过 `running` 节点找出的，此时没有可转移的分片项。开启 `failover` 时请保持 `monitorExecution` 开启。
- 作业实例不再跳过仍在其他实例上运行的分片项（例如重新分片之后），同一个分片项可能在两个实例上同时运行。重新分片时也不再等待正在运行的分片项结束。

单个作业实例上的错过任务重新执行不依赖 `running` 节点。
如果因为同一实例上一次执行尚未结束而错过了触发，分片项仍会被标记为错过执行，开启 `misfire` 时会在本次执行结束后重新执行。

**maxTimeDiffSeconds:**

如果时间误差超过配置秒数则作业启动时将抛异常。

**reconcileIntervalMinutes:**

在分布式的场景下由于网络、时钟等原因，可能导致注册中心的数据与真实运行的作业产生不一致，这种不一致通过正向的校验无法完全避免。
需要另外启动一个线程定时校验注册中心数据与真实作业状态的一致性，即维持 ElasticJob 的最终一致性。

配置为小于 1 的任意值表示不执行修复。

**jobShardingStrategyType:**

详情请参见[内置分片策略列表](/cn/user-manual/configuration/built-in-strategy/sharding)。

**jobExecutorThreadPoolSizeProviderType:**

详情请参见[内置线程池策略列表](/cn/user-manual/configuration/built-in-strategy/thread-pool)。

**jobErrorHandlerType:**

详情请参见[内置错误处理策略列表](/cn/user-manual/configuration/built-in-strategy/error-handler)。

**jobListenerTypes:**

详情请参见[作业监听器](/cn/user-manual/usage/job-listener)。

**props:**

详情请参见[作业属性配置列表](/cn/user-manual/configuration/props)。

**disabled:**

可用于部署作业时，先禁止启动，部署结束后统一启动。

**overwrite:**

如果可覆盖，每次启动作业都以本地配置为准。

**label:**

作业标签，随作业配置保存到注册中心，目前不影响作业的调度和分片。

**staticSharding:**

设为 `true` 时，作业完成首次分片后固定分片结果。
此后作业实例上线、下线以及 reconcile 都不再触发重新分片，
因此之后启动的实例不会分到分片项，已下线实例的分片项也不会转给其他实例。
如果实例下线时正在执行自己的分片项，失效转移可以在其他实例上把这些分片项再执行一次，前提是同时开启 `failover` 和 `monitorExecution`。
之后这些分片项不再执行，直到作业实例 ID（由 IP 地址和进程号组成）相同的实例重新上线，或者作业重新分片。
修改 `shardingTotalCount` 仍会触发重新分片。

**maxWaitMillis:**

分片、主节点选举等协调等待循环在等待注册中心状态变化时的最长阻塞时间，单位毫秒，每次等待单独计算。超时或等待线程被中断后，将停止等待，并通过作业错误处理器上报，作业继续执行。默认值为 `60000`。

**shutdownAfterLastFire:**

存在最后一次触发时间的 CRON 表达式（例如指定了年份的 `0 0 6-23 24 10 ? 2099`），在该时间之后不会再触发。
默认情况下，此后作业仍保留在实例中，并继续占用调度线程、线程池和注册中心缓存等资源。
如果设置为 `true`，CRON 表达式不再有触发时间后，即最后一次触发执行完成后，或最后一次触发被错过后（例如作业暂停期间越过了该次触发），将关闭本实例上的该作业，效果等同于调用作业启动器的 `shutdown` 方法。
关闭前，实例会先完成本作业正在运行和排队中的执行，包括通过失效转移接管的分片项。如果在最后一次触发执行期间把 CRON 表达式改为仍有触发时间的表达式，作业将继续运行。默认值为 `false`。

- 仅关闭本实例上的作业，注册中心中的作业配置和其他数据均保留；如需删除，请使用 `JobConfigurationAPI` 的 `removeJobConfiguration`。其他实例各自在自己的最后一次触发后关闭。
- 已关闭的作业不能再被触发，包括手动触发和失效转移。特别是，其他实例都已关闭后，失效转移无法接管在最后一次触发期间崩溃的实例的分片项。如需再次运行，请重新启动作业。
- 执行过最后一次触发的实例下线时不会触发重新分片，因此尚未执行最后一次触发的实例（例如时钟偏慢的实例）不会接手它的分片项；但在此之前如果有别的实例上线或下线引发了重新分片，这些分片项仍会分配给在线实例。修改 CRON 表达式后会重新分片。启用 `staticSharding` 的作业在这两种情况下都不会重新分片。
- 该配置在 CRON 表达式不再有触发时间时读取，因此作业运行期间在注册中心中修改该配置同样有效。
- 一次性作业和没有 CRON 表达式的作业会忽略该配置。如果作业启动时 CRON 表达式就没有任何触发时间，作业将启动失败，与该配置无关。

## 作业监听器配置项

### 常规监听器配置项

可配置属性：无

### 分布式监听器配置项

可配置属性：无

分布式监听器的超时时间不是配置项，而是 `AbstractDistributeOnceElasticJobListener` 的构造参数，由子类通过 `super(startedTimeoutMilliseconds, completedTimeoutMilliseconds)` 传入。
示例请参见[监听器开发](/cn/user-manual/usage/job-listener/listener-interface)。

| 构造参数                      | 类型  | 描述                                   |
| ---------------------------- |:---- |:------------------------------------- |
| startedTimeoutMilliseconds   | long | 作业执行前等待所有分片开始的最长时间（毫秒） |
| completedTimeoutMilliseconds | long | 作业执行后等待所有分片完成的最长时间（毫秒） |

**startedTimeoutMilliseconds 和 completedTimeoutMilliseconds:**

两个超时时间都必须为正数，否则构造器会抛出 `IllegalArgumentException`。如需不限时等待，请使用 `Long.MAX_VALUE`。

每个作业实例先在注册中心记录自己的分片已开始（或已完成），然后等待作业的全部 `shardingTotalCount` 个分片都开始（或完成）。
最后完成记录的实例会执行一次 `doBeforeJobExecutedAtLastStarted`（或 `doAfterJobExecutedAtLastCompleted`），并唤醒其他实例。
超时时间从实例开始记录自己的分片时计算。
超时后，该实例会清除整个作业的记录（其他正在等待的实例也随之结束等待），并抛出 `JobSystemException` 交由作业错误处理策略处理。
本次执行不会调用 `doBeforeJobExecutedAtLastStarted`（或 `doAfterJobExecutedAtLastCompleted`），但开始阶段超时后作业分片仍会继续执行。
等待期间，实例每 60 秒输出一条警告日志，包含目前已记录的分片数量。

以下情况下，一次执行并不会包含作业的全部分片，等待只能以超时结束：

- 失效转移执行只包含从崩溃实例接管的分片；
- 被禁用的分片不会执行；
- 开启 `monitorExecution` 时，如果实例的某个分片仍在运行，该实例会跳过本次执行，其分片不会被记录。

因此对这类作业，建议设置有限的超时时间。

## 事件追踪配置项

### 可配置属性

| 属性名   | 类型    | 缺省值 | 描述                 |
| ------- |:------- |:----- |:------------------- |
| type    | String  |       | 事件追踪存储适配器类型 |
| storage | 泛型    |        | 事件追踪存储适配器对象 |
