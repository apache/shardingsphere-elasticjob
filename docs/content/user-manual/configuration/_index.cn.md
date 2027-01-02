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
| jobName                           | String     |                | 作业名称，新作业不能包含 `/`     |
| shardingTotalCount                | int        |                | 作业分片总数               |
| cron                              | String     |                | CRON 表达式，用于控制作业触发时间  |
| timeZone                          | String     |                | CRON 时区（地区 ID 或 GMT 偏移量） |
| fixedRateMillis                   | long       | 0（未设置）       | 固定频率毫秒数，可替代 CRON 表达式控制作业触发时间，与 cron 互斥 |
| shardingItemParameters            | String     |                | 个性化分片参数              |
| jobParameter                      | String     |                | 作业自定义参数              |
| monitorExecution                  | boolean    | true           | 监控作业运行时状态            |
| failover                          | boolean    | false          | 是否开启任务执行失效转移         |
| misfire                           | boolean    | true           | 是否开启错过任务重新执行         |
| maxTimeDiffSeconds                | int        | -1（不检查）        | 最大允许的本机与注册中心的时间误差秒数  |
| reconcileIntervalMinutes          | int        | 10             | 修复作业服务器不一致状态服务调度间隔分钟 |
| jobShardingStrategyType           | String     | AVG_ALLOCATION | 作业分片策略类型             |
| jobExecutorThreadPoolSizeProviderType | String | CPU            | 作业线程池处理策略            |
| jobErrorHandlerType               | String     |                | 作业错误处理策略，多个策略以逗号分隔 |
| jobListenerTypes                  | `Collection<String>` | 空（不使用监听器） | 作业监听器类型            |
| description                       | String     |                | 作业描述信息               |
| props                             | Properties |                | 作业属性配置信息             |
| disabled                          | boolean    | false          | 作业是否禁止启动             |
| overwrite                         | boolean    | false          | 本地配置是否可覆盖注册中心配置      |
| label                             | String     |                | 作业标签，作业只在带有该标签的作业实例上运行 |
| staticSharding                    | boolean    | false          | 首次分片后是否固定分片结果         |
| maxWaitMillis                     | long       | 60000          | 分片、主节点选举等协调等待循环放弃等待前的最长阻塞时间（毫秒） |
| shutdownAfterLastFire             | boolean    | false          | CRON 表达式最后一次触发后，是否关闭本实例上的作业 |
| executionTimeoutMillis            | long       | 0（不超时）        | 每个分片项的执行超时时间（毫秒），分片项超时后将被中断并上报为失败 |
| dependsOn                         | String[]   | 空             | 上游作业名，须位于同一注册中心命名空间。作业按上游作业的完成轮次运行，而不是按调度运行 |
| dependencyMode                    | enum       | JOB            | `JOB`（默认）等待所有上游作业的每个分片项都完成一轮。`ITEM` 只等待下标相同的分片项，且分片总数须相同 |

### 核心配置项说明

**cron 与 timeZone：**

建议显式设置 `timeZone`，使所有实例使用相同的时区。留空或省略时，每个实例使用各自 JVM 的默认时区。
可以使用 `GMT`、固定偏移量（如 `GMT+08:00`），或 `ZoneId.getAvailableZoneIds()` 返回的时区 ID（如 `UTC`、`Asia/Shanghai` 和 `America/New_York`）。
旧版本不支持地区 ID，请先升级该作业的所有实例，再使用地区 ID。

使用地区 ID 时，Quartz 会根据夏令时调整触发时间。例如，在 `America/New_York` 时区，2027 年 3 月 14 日不存在 02:30，因此 `0 30 2 * * ?` 当天不会触发。
2027 年 11 月 7 日的 01:30 出现两次，但 `0 30 1 * * ?` 当天只触发一次。

对于每小时或更频繁触发的作业，Quartz 2.4.0 会跳过重复时段中的第一个小时。
以 `America/New_York` 时区为例，2027 年 11 月 7 日，`0 0/15 * * * ?` 在 00:45（EDT）触发后，下次触发时间为 01:00（EST），相隔 75 分钟。
每小时触发的 `0 0 * * * ?` 从 00:00（EDT）到 01:00（EST）相隔 120 分钟。
如果作业需要在夏令时切换时保持固定的触发间隔，请使用 `UTC` 或固定的 GMT 偏移量，例如 `GMT-05:00`。

无效的 CRON 表达式、未知的时区 ID 或格式错误的偏移量（如 `GMT+8:0`）会在配置写入注册中心之前被拒绝，并抛出 `IllegalArgumentException`。
已保存的时区为此类值的作业无法被调度。如需修正，请以 `overwrite` 为 `true` 启动作业，或通过 `JobConfigurationAPI` 更新作业配置。
如果 `cron` 与 `fixedRateMillis` 均未设置的配置将被写入注册中心，即 `overwrite` 为 `true` 或注册中心没有该作业的配置，`ScheduleJobBootstrap` 同样会拒绝。
ElasticJob 使用 Quartz 调度 CRON 作业，Quartz 在被加载时从默认区域设置的日历中读取当前年份。
该日历必须是公历，或 `th_TH` 的佛历这类年份不小于公历年份的日历。使用日本和历（`ja_JP_JP` 和 `-Duser.extensions=u-ca-japanese` 会选用它）时，CRON 作业会以 `IllegalStateException` 被拒绝。
这样的 JVM 在 JDK 11 及以上请使用 `-Duser.extensions=u-ca-gregory` 启动，在 JDK 8 上请去掉 `JP` 变体。`fixedRateMillis` 作业和一次性作业不受影响。

**fixedRateMillis:**

固定频率毫秒数，可替代 `cron` 控制作业触发时间，适用于 CRON 表达式无法表达的间隔，例如 90 秒、70 秒或 500 毫秒。`0` 表示未设置。

- `fixedRateMillis` 与 `cron` 互斥，同时设置两者的作业配置会被拒绝。两者都不设置的作业为一次性作业。
- 作业在自 epoch（`1970-01-01T00:00:00Z`）起的每个 `fixedRateMillis` 整数倍时刻触发。
  例如 `90000` 表示在 epoch 毫秒数能被 90000 整除的时刻触发。
- 所有作业实例都在相同的时刻触发，与实例何时启动、何时修改配置无关。因此与 `cron` 一样，需要保证各服务器的时钟同步。
- 触发时刻与某个时区的钟点无关，所以 `timeZone` 对其不生效。需要在每天的某个时刻触发，请使用 `cron`，例如 `0 0 2 * * ?`。
- 如果触发时刻到来时上一次执行仍在运行，该次触发被错过并被跳过。下一次触发为上一次执行结束后的下一个 `fixedRateMillis` 整数倍时刻。
  如果 `misfire` 为 `true`，被错过的触发会在这次后续执行之后补跑一次。
- 间隔小于 1 秒时，每次执行与注册中心的交互开销不可忽略。建议将 `monitorExecution` 和 `misfire` 设置为 `false`，并保证单次执行耗时小于间隔，否则作业会持续错过触发。
- 不支持固定延迟（fixed delay，即从上一次执行结束后开始计算间隔）。各作业实例的结束时间不同，会导致实例在不同的时刻触发。
- 运行中的作业同时删除 `cron` 与 `fixedRateMillis` 后，不再周期触发，删除时也不会执行一次，仍可手动触发。之后以 `overwrite` 为 `false` 重启的实例会读到这份配置，`ScheduleJobBootstrap#schedule` 抛出 `IllegalArgumentException`。
- 早期版本的 ElasticJob 无法读取设置了 `fixedRateMillis` 的作业配置。设置该项之前，请先升级该作业的全部实例，以及其他从注册中心读取该作业配置的客户端。

注意，CRON 表达式 `30 1/3 * * * ?` 并不是每 90 秒触发一次，它在每隔 3 分钟的第 30 秒触发，即每 180 秒一次。
需要 90 秒的间隔请将 `fixedRateMillis` 配置为 `90000`。

**jobName：**

作业名称不能包含 `@-@`，也不能以 `@-` 结尾，因为任务 ID 用 `@-@` 分隔作业名称与其他部分。

**shardingItemParameters:**

分片序列号和参数用等号分隔，多个键值对用逗号分隔。
分片序列号从0开始，不可大于或等于作业分片总数。
如：0=a,1=b,2=c

参数不能为空，也不能包含等号或逗号；参数末尾的等号会被丢弃。
无法解析的值会在作业配置写入注册中心之前以 `JobConfigurationException` 拒绝，`JobConfigurationAPI#updateJobConfiguration` 同样会拒绝。
已保存的值无法解析的作业不会执行，并在每次有分片项需要运行的触发时记录错误日志。

**jobParameter:**

可通过传递该参数为作业调度的业务方法传参，用于实现带参数的作业
例：每次获取的数据量、作业实例从数据库读取的主键等。

**failover:**

实例下线时，如果它正在运行某个分片项，其他实例会接管该分片项。
失效转移会让每个分片项至少运行一次，因此分片项可能被运行不止一次。作业必须实现幂等，即重复运行的效果与只运行一次相同。

- 未开启 `staticSharding` 时，实例下线会触发重新分片，新的分片结果在作业的下一次执行时生效。
- 开启 `staticSharding` 时，由失效转移接管该分片项。这要求同时开启 `failover` 和 `monitorExecution`，参见 `staticSharding`。失效转移不依赖 reconcile，下文会说明 reconcile。

reconcile 是周期性检查，每 `reconcileIntervalMinutes` 分钟运行一次（默认 `10` 分钟）。如果仍有分片项归属于已下线的实例，它会触发重新分片。对于已开启 `staticSharding` 且已完成分片的作业，它不会重新分片。

实例关闭时，如果其中一些分片项已排队但尚未开始执行，这些分片项按以下规则处理：

- 同时开启 `failover` 和 `monitorExecution` 时，仍分配给该实例的分片项会保留 `running` 节点，由其他实例通过失效转移接管。
- 否则，这些分片项的 `running` 节点会被移除，使其他实例不会一直跳过它们。
- 无论哪种情况，这些分片项都不会在已关闭的实例上执行。

实例重新获得注册中心连接后，会重新创建其实例节点（即标记该实例在线的记录），因此其他实例会看到该实例先下线，再重新上线。未开启 `staticSharding` 时，作业随之重新分片，执行的防护令牌（fencing token，即每次分片项被重新分配时递增的数字）也会增加。

在 Nacos 注册中心上，选主、失效转移和 guarantee 的 latch 只在一个 JVM（即一个 Java 进程）内生效。latch 的作用是让同一时间只有一个作业实例执行某项任务，但在 Nacos 上它不会排斥其他 JVM 中的作业实例。防护令牌不受影响。ElasticJob 通过 compare-and-set 递增它，这样的更新只有在注册中心上的值仍与 ElasticJob 读取到的值一致时才会成功。详情请参见 [Nacos](/cn/user-manual/configuration/registry-center/nacos)。

**monitorExecution:**

每次作业执行时间和间隔时间均非常短的情况，建议不监控作业运行时状态以提升效率。
因为是瞬时状态，所以无必要监控。请用户自行增加数据堆积监控。并且不能保证数据重复选取，应在作业中实现幂等性。
每次作业执行时间和间隔时间均较长的情况，建议监控作业运行时状态，可保证数据不会重复选取。

`monitorExecution` 为 `false` 时，作业不会在注册中心为分片项写入 `running` 节点，因此：

- 失效转移不再生效。作业实例崩溃时，需要转移的分片项是通过 `running` 节点找出的，此时没有可转移的分片项。开启 `failover` 时请保持 `monitorExecution` 开启。
- 作业实例不再跳过仍在其他实例上运行的分片项（例如重新分片之后），同一个分片项可能在两个实例上同时运行。重新分片时也不再等待正在运行的分片项结束。

单个作业实例上的错过任务重新执行不依赖 `running` 节点。
如果因为同一实例上一次执行尚未结束而错过了触发，分片项仍会被标记为错过执行，开启 `misfire` 时会在本次执行结束后重新执行。

**failover:**

作业实例消失（例如崩溃）时，如果它的某次执行仍在进行，其他作业实例会接管这次执行的分片项。
失效转移是至少一次的：分片项可能在其他作业实例上再执行一次，两次执行可能重叠，因此作业必须保证幂等。
失效转移通过 `running` 节点找出需要转移的分片项，所以需要开启 `monitorExecution`（默认开启）。作业实例优雅关闭时的处理见[失效转移](/cn/features/failover/)。

**maxTimeDiffSeconds:**

如果时间误差超过配置秒数则作业启动时将抛异常。
只有 ZooKeeper 注册中心提供自己的时间。使用 etcd、Nacos 和内存注册中心时，该检查总是通过。

**reconcileIntervalMinutes:**

在分布式的场景下由于网络、时钟等原因，可能导致注册中心的数据与真实运行的作业产生不一致，这种不一致通过正向的校验无法完全避免。
需要另外启动一个线程定时校验注册中心数据与真实作业状态的一致性，即维持 ElasticJob 的最终一致性。

配置为小于 1 的任意值表示不执行修复。

**jobShardingStrategyType:**

详情请参见[内置分片策略列表](/cn/user-manual/configuration/built-in-strategy/sharding)。
保存作业配置的实例找不到的类型会被拒绝，已保存的作业配置保持不变。
`JobConfigurationAPI#updateJobConfiguration` 不检查该类型。
分片时如果找不到策略或策略抛出异常，作业沿用上次的分片结果继续运行，并在下次触发时重新分片。
如果有其他作业实例已经沿用上次的分片结果继续运行，leader 服务器在该次触发中也沿用该结果，避免同一个分片项在同一次触发中运行两次。

**jobExecutorThreadPoolSizeProviderType:**

详情请参见[内置线程池策略列表](/cn/user-manual/configuration/built-in-strategy/thread-pool)。
保存作业配置的实例找不到的类型会被拒绝，已保存的作业配置保持不变。
`JobConfigurationAPI#updateJobConfiguration` 不检查该类型。

**jobErrorHandlerType:**

可以配置多个类型，以逗号分隔，例如 `EMAIL,DINGTALK,THROW`。多个策略按配置顺序依次执行，即使其中某个策略抛出异常，后面的策略仍会被执行。

详情请参见[内置错误处理策略列表](/cn/user-manual/configuration/built-in-strategy/error-handler)。

**jobListenerTypes:**

详情请参见[作业监听器](/cn/user-manual/usage/job-listener)。
保存作业配置的实例找不到的类型会被拒绝，已保存的作业配置保持不变。
`JobConfigurationAPI#updateJobConfiguration` 不检查这些类型。
作业类型（例如 `SCRIPT`）同样在保存作业的任何数据之前检查。

**props:**

详情请参见[作业属性配置列表](/cn/user-manual/configuration/props)。

**disabled:**

可用于部署作业时，先禁止启动，部署结束后统一启动。

**overwrite:**

如果可覆盖，每次启动作业都以本地配置为准。

**label:**

配置了标签的作业，只在 `elasticjob.instance.labels` 中包含该标签的作业实例上运行；没有配置标签的作业在所有作业实例上运行。
作业标签只能是一个标签，因此不能包含逗号：`gray,blue` 这样的标签不是两个标签的列表，没有任何作业实例带有它，主节点会输出一条警告日志，提示没有作业实例带有该标签。
与作业实例的标签完全相同才算匹配，区分大小写，标签两端的空白会被忽略。
不带该标签的作业实例不会分到分片项，也不会接管失败的分片项，但它们仍然在线，并且仍可以成为主节点。
如果没有任何作业实例带有该标签，作业不会运行，同时会输出一条警告日志。带有该标签的作业实例上线后，作业会在下一次触发时恢复运行。

标签随作业配置保存到注册中心。作业运行期间修改标签会触发重新分片，即使启用了 `staticSharding` 也一样。只有 `overwrite` 为 `true` 的作业实例，其本地作业配置才会替换注册中心中保存的标签。
它可以用于灰度发布，示例请参见[部署指南](/cn/user-manual/operation/deploy-guide)。

升级说明：已经配置了标签的作业，在之前的版本中会忽略该标签。现在它只会在带有该标签的作业实例上运行，请在升级前让作业实例带上该标签，或者去掉作业的标签。

**staticSharding:**

设为 `true` 时，作业完成首次分片后固定分片结果。
此后作业实例上线、下线以及 reconcile 都不再触发重新分片，
因此之后启动的实例不会分到分片项，已下线实例的分片项也不会转给其他实例。
如果实例下线时正在执行自己的分片项，失效转移可以在其他实例上把这些分片项再执行一次，前提是同时开启 `failover` 和 `monitorExecution`。
之后这些分片项不再执行，直到作业实例 ID 相同的实例重新上线，或者作业重新分片。
作业实例 ID 由 IP 地址、进程号和每个 JVM 进程生成一次的随机部分组成，因此只有同一个 JVM 进程才会以相同的 ID 重新上线，
例如它重新连接到注册中心之后。重启后的进程使用新的作业实例 ID。
只有一个分片项且使用 `SINGLE_SHARDING_BALANCE` 分片策略的作业，即使启用了 `staticSharding`，每次运行后也会把分片项轮到下一个实例。
轮到的实例已经下线时，作业会重新分片，使作业继续运行。
修改 `shardingTotalCount` 或 `label` 仍会触发重新分片。

**maxWaitMillis:**

分片、主节点选举等协调等待循环在等待注册中心状态变化时的最长阻塞时间，单位毫秒，每次等待单独计算。超时或等待线程被中断后，将停止等待，并通过作业错误处理器上报，作业继续执行。默认值为 `60000`。
3.0.5 及更早版本的 ElasticJob 无法读取设置了其他值的作业配置。设置其他值之前，请先升级该作业的全部实例，以及其他从注册中心读取该作业配置的客户端。
停止等待分片完成后，作业实例会继续使用上一次的分片结果。如果分片策略此前执行失败，该实例会记录本次触发，使主节点在本次触发中保留上一次的分片结果，并在下一次触发时重新尝试分片策略。如果分片仅是正常执行较慢，主节点仍会写入新的分片结果并重新分配分片项。

**shutdownAfterLastFire:**

存在最后一次触发时间的 CRON 表达式（例如指定了年份的 `0 0 6-23 24 10 ? 2099`），在该时间之后不会再触发。
默认情况下，此后作业仍保留在实例中，并继续占用调度线程、线程池和注册中心缓存等资源。
如果设置为 `true`，CRON 表达式不再有触发时间后，即最后一次触发执行完成后，或最后一次触发被错过后（例如作业暂停期间越过了该次触发），将关闭本实例上的该作业，效果等同于调用作业启动器的 `shutdown` 方法。
关闭前，实例会先完成本作业正在运行和排队中的执行，包括通过失效转移接管的分片项。如果在最后一次触发执行期间把 CRON 表达式改为仍有触发时间的表达式，作业将继续运行。默认值为 `false`。

- 仅关闭本实例上的作业，注册中心中的作业配置和其他数据均保留；如需删除，请使用 `JobConfigurationAPI` 的 `removeJobConfiguration`。其他实例各自在自己的最后一次触发后关闭。
- 已关闭的作业不能再被触发，包括手动触发和失效转移。特别是，其他实例都已关闭后，失效转移无法接管在最后一次触发期间崩溃的实例的分片项。如需再次运行，请重新启动作业。
- 执行过最后一次触发的实例下线时不会触发重新分片，因此尚未执行最后一次触发的实例（例如时钟偏慢的实例）不会接手它的分片项；但在此之前如果有别的实例上线或下线引发了重新分片，这些分片项仍会分配给在线实例。修改 CRON 表达式后会重新分片。启用 `staticSharding` 的作业在这两种情况下都不会重新分片。
- 该配置在 CRON 表达式不再有触发时间时读取，因此作业运行期间在注册中心中修改该配置同样有效。
- 一次性作业和没有 CRON 表达式的作业（例如配置了 `fixedRateMillis` 的作业）会忽略该配置。如果作业启动时 CRON 表达式就没有任何触发时间，作业将启动失败，与该配置无关。

**executionTimeoutMillis:**

每个分片项的执行超时时间，单位毫秒。默认值为 `0`，表示不超时。配置为负数将被拒绝。

超时时间按分片项分别计算，从该分片项开始执行时起算，在作业线程池中排队等待空闲线程的时间不计入。
分片项超过超时时间仍在执行时，ElasticJob 将：

1. 中断执行该分片项的线程；
2. 在事件追踪中将该分片项记录为失败，失败原因为执行超时，并将本次作业执行的状态上报为 `TASK_ERROR`；
3. 以 `JobExecutionTimeoutException`（位于 `org.apache.shardingsphere.elasticjob.kernel.infra.exception` 包）调用作业错误处理器，该异常包含分片项和超时时间，其堆栈为超时时刻执行该分片项的线程的堆栈，可据此定位作业卡在何处；
4. 不再等待该分片项，作业执行即可结束。

线程可能仍在运行，因此在它返回之前：

- 本作业实例不会再次运行该分片项。该分片项的 `running` 节点（记录其正在哪个实例上运行）和失效转移记录会保留到线程返回为止；
- 本实例上该作业的每次触发都会被错过，无论是否开启 `monitorExecution`；
- 开启 `misfire` 时，线程返回后的第一次执行会在其正常运行之后，补跑一次被错过的执行。

启用超时后，所有分片项（即使作业只有一个分片项）都将由作业线程池执行，而不是由调度线程执行。未启用超时时，只有一个分片项的作业仍由调度线程执行。
启用超时后，如果通过 `shutdown` 方法关闭作业时本次执行尚未结束，未完成的分片项会被中断（仍在排队的分片项不再执行）并记录为失败，本次作业执行上报为 `TASK_ERROR`，作业错误处理器不会因此被调用。在分片项内调用 `shutdown` 时，执行它的线程在关闭完成后才被中断。

*超时是协作式的。* Java 无法强制停止线程，中断只会设置线程的中断标志，并唤醒阻塞在 `Thread.sleep()`、`Object.wait()`、`BlockingQueue.take()` 等可中断操作上的线程，使其抛出 `InterruptedException`。
作业需要响应中断，例如让 `InterruptedException` 向上抛出，或在耗时的循环中检查 `Thread.currentThread().isInterrupted()`，否则作业将一直运行直到自行返回。
超时之后才返回的分片项，其结果会被丢弃：不会再为其发送执行事件，也不会再次上报。

| 作业类型 | 超时后的行为 |
|:--------|:-----------|
| 简单作业 | 中断执行 `execute` 的线程，业务代码需要响应中断。 |
| 数据流作业 | 中断执行 `fetchData` 或 `processData` 的线程，业务代码需要响应中断。流式处理的作业在线程被中断后，即使上一次抓取到了数据，也不再抓取下一批数据。 |
| 脚本作业 | 中断执行脚本的线程，脚本执行器会因此销毁脚本进程。脚本派生的子进程不会被销毁，可能继续运行。耗时的最后一条命令可以用 `exec` 启动，使被销毁的进程就是该命令本身。 |
| HTTP 作业 | HTTP 请求的阻塞读取无法被中断。分片项会被上报为超时，但其线程仍会等待响应，直到 `http.connect.timeout.milliseconds` 或 `http.read.timeout.milliseconds` 超时，因此应结合执行超时时间配置这两个属性。 |

忽略中断的作业：

- 会在后台继续运行，并一直占用作业线程池中的一个线程，直到自行返回；
- 线程返回之前，本作业实例不会再次运行该分片项。其他实例可能在此期间通过失效转移接管该分片项，两次运行可能重叠，因此作业必须实现幂等；
- 线程返回之前，本实例上该作业会一直标记为运行中，即使作业已不再将该分片项分配给本实例。在此期间，本实例上的手动触发和失效转移都会被错过；
- 如果它占满了线程池中的线程（例如 `SINGLE_THREAD` 线程池的唯一线程），后续分片项会在线程池队列中排队。超时时间不计入排队时间，作业执行会等待它们。如果它占满线程池中的全部线程，并直到自行返回才释放，排队中的分片项在本实例上永远不会开始执行。请使用线程数更多的线程池，并让作业响应中断。

与其他功能的关系：

- `jobErrorHandlerType`：超时与其他失败一样，由作业错误处理器处理，参见[内置错误处理策略列表](/cn/user-manual/configuration/built-in-strategy/error-handler)。对超时分片项的调用发生在本次执行的所有分片项的业务代码都已返回或超时之后；如果整整一个超时时间内没有新的分片项开始执行（例如线程都被不响应中断的分片项占用），则立即为已超时的分片项调用。与未配置超时时一样，错误处理器抛出的异常（例如 `THROW`）只有在作业只有一个分片项时才会抛给调用方。超时不限制错误处理器本身的执行时间，作业执行仍会等待它返回。
- `misfire`：超时使作业执行更早结束，因此错过的任务会更早开始执行。错过任务的重新执行同样受超时限制。
- `failover`：失效转移只接管已崩溃的作业服务器上的分片项。超时的分片项属于本次执行中失败的分片项，不会失效转移到其他作业服务器。该分片项会在下一次触发时再次执行；如果作业忽略中断，则在其线程返回之后的第一次触发时再次执行。
- 注册中心：该属性仅在配置后才会写入作业配置。旧版本无法读取配置了执行超时的作业配置，因此需要先升级所有作业服务器和控制台，再配置该属性。

## 作业监听器配置项

**dependsOn 与 dependencyMode：**

使用 `dependsOn`，可以让作业在其他作业之后运行，而不是按调度运行。

例如，`report` 必须在 `import` 之后运行。在 Java 中，这样定义两个作业：

```java
JobConfiguration importConfig = JobConfiguration.newBuilder("import", 2).cron("0 0 1 * * ?").build();
JobConfiguration reportConfig = JobConfiguration.newBuilder("report", 2).dependsOn("import").build();
```

`import` 每天 01:00 运行，共有两个分片项。分片项成功运行一次，即完成一轮。`import` 的两个分片项都完成某一轮后，`report` 为这一轮运行。`report` 没有自己的调度时间。

规则：

- 配置了 `dependsOn` 的作业，不能配置 `cron` 或 `fixedRateMillis`。
- `dependsOn` 中的作业须位于同一注册中心命名空间。
- 分片项每成功运行一次，就计为一轮完成。即使还没有依赖作业，也会计数。
- 依赖作业的分片项成功运行某一轮后，这一轮即为已用过。该分片项不会再为这一轮运行，注册中心连接断开的情况除外，见下文。
- 作业违反这些规则时，ElasticJob 会在设置作业或更新作业配置时拒绝它。

`dependencyMode` 决定分片项等待上游作业的哪些轮次。

**JOB（默认）：** 每个分片项都要等到所有上游作业的每个分片项完成同一轮。

例如，`import` 有两个分片项。分片项 0 已完成第 5 轮，分片项 1 只完成了第 4 轮。此时 `report` 不为第 5 轮运行。分片项 1 完成第 5 轮后，`report` 的两个分片项都为第 5 轮运行。

**ITEM：** 每个分片项只等待各上游作业中下标相同的分片项。作业与上游作业的分片总数必须相同。

例如，`import` 和 `report` 都有两个分片项。`report` 的分片项 0 在 `import` 的分片项 0 完成一轮后运行，不等待 `import` 的分片项 1。

边界情况：

- **手动触发。** 手动触发作业时，只运行已就绪的分片项。没有就绪的分片项时，什么也不运行，作业监听器也不会被调用。
- **运行期间触发。** 上游作业完成一轮，会触发依赖作业。如果依赖作业仍在运行，这次触发会被保留。当前运行结束后，它会再运行一次，即使 `misfire` 为 `false`。一次运行期间的多次触发，仍只会再运行一次。
- **运行失败。** 分片项运行失败时，这一轮不算已用过。该分片项会在下一次触发时再次运行。下一次触发，可能是上游作业完成一轮，也可能是手动触发。因此 `execute` 必须能针对同一批数据安全地再次运行。
- **一次覆盖多轮。** 作业等待期间，上游作业完成了多轮，一次运行会覆盖所有这些轮次。
- **环与自依赖。** 依赖自身的作业会被拒绝。依赖关系形成环的作业也会被拒绝，例如 `A` 依赖 `B`，同时 `B` 依赖 `A`。设置作业或更新其配置时，ElasticJob 会拒绝它。
- **注册中心报错。** 注册中心无法记录完成的轮次时，ElasticJob 会在日志中记录错误，依赖作业不会收到这一轮的通知。该分片项下一次成功运行时，会同时记录这一轮，并通知依赖作业。
- **注册中心连接断开。** 连接断开期间，轮次可能会再次运行。例如，无法记为已用过的轮次，会在下一次触发时再次运行。因此依赖作业必须保证幂等：针对同一批数据再次运行，不会产生问题。
- **上游作业重新设置。** 删除上游作业的数据后再次设置，它的轮次计数从零开始。依赖作业看到上游作业设置完成后，会立即开始跟踪它；若错过这一变化，则在一分钟内开始跟踪。之后，依赖作业为新的轮次运行。
- **首次启动。** 依赖作业第一次启动时，会为上游作业已完成的轮次运行一次。因此无论哪个作业先启动，都不会漏掉任何一轮。
- **新增上游作业。** 新加入的上游作业此前已完成的轮次也会计入。等所有上游作业都有尚未用过的轮次时，依赖作业会为这些轮次运行一次。
- **移除后再加回。** 把上游作业从 `dependsOn` 中移除后再加回，该上游作业此前的轮次会重新计入，和新增上游作业一样。
- **依赖作业被删除。** 你删除的依赖作业，不再收到上游作业的通知。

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
