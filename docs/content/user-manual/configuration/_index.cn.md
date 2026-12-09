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
| jobExecutorThreadPoolSizeProvider | String     | CPU            | 作业线程池处理策略            |
| jobErrorHandlerType               | String     |                | 作业错误处理策略             |
| description                       | String     |                | 作业描述信息               |
| props                             | Properties |                | 作业属性配置信息             |
| disabled                          | boolean    | false          | 作业是否禁止启动             |
| overwrite                         | boolean    | false          | 本地配置是否可覆盖注册中心配置      |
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

**props:**

详情请参见[作业属性配置列表](/cn/user-manual/configuration/props)。

**disabled:**

可用于部署作业时，先禁止启动，部署结束后统一启动。

**overwrite:**

如果可覆盖，每次启动作业都以本地配置为准。

**maxWaitMillis:**

分片、主节点选举等协调等待循环在等待注册中心状态变化时的最长阻塞时间，单位毫秒，每次等待单独计算。超时或等待线程被中断后，将停止等待，并通过作业错误处理器上报，作业继续执行。默认值为 `60000`。

**shutdownAfterLastFire:**

存在最后一次触发时间的 CRON 表达式（例如指定了年份的 `0 0 6-23 24 10 ? 2099`），在该时间之后不会再触发。
默认情况下，此后作业仍保留在实例中，并继续占用调度线程、线程池和注册中心缓存等资源。
如果设置为 `true`，CRON 表达式不再有触发时间后，即最后一次触发执行完成后，或最后一次触发被错过后（例如作业暂停期间越过了该次触发），将关闭本实例上的该作业，效果等同于调用作业启动器的 `shutdown` 方法。默认值为 `false`。

- 仅关闭本实例上的作业，注册中心中的作业配置和其他数据均保留；如需删除，请使用 `JobConfigurationAPI` 的 `removeJobConfiguration`。其他实例各自在自己的最后一次触发后关闭。
- 已关闭的作业不能再被触发，包括手动触发和失效转移。特别是，其他实例都已关闭后，失效转移无法接管在最后一次触发期间崩溃的实例的分片项。如需再次运行，请重新启动作业。
- 该配置在 CRON 表达式不再有触发时间时读取，因此作业运行期间在注册中心中修改该配置同样有效。
- 一次性作业和没有 CRON 表达式的作业会忽略该配置。如果作业启动时 CRON 表达式就没有任何触发时间，作业将启动失败，与该配置无关。

## 作业监听器配置项

### 常规监听器配置项

可配置属性：无

### 分布式监听器配置项

可配置属性

| 属性名                          | 类型    | 缺省值          | 描述                               |
| ------------------------------ |:------- |:-------------- |:---------------------------------- |
| started-timeout-milliseconds   | long   | Long.MAX_VALUE | 最后一个作业执行前的执行方法的超时毫秒数 |
| completed-timeout-milliseconds | long   | Long.MAX_VALUE | 最后一个作业执行后的执行方法的超时毫秒数 |

## 事件追踪配置项

### 可配置属性

| 属性名   | 类型    | 缺省值 | 描述                 |
| ------- |:------- |:----- |:------------------- |
| type    | String  |       | 事件追踪存储适配器类型 |
| storage | 泛型    |        | 事件追踪存储适配器对象 |
