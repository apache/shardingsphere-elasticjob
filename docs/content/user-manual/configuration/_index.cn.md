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
