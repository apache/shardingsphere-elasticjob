+++
pre = "<b>8. </b>"
title = "FAQ"
weight = 8
chapter = true
+++

## 1. 阅读源码时为什么会出现编译错误?

回答：

ElasticJob 使用 lombok 实现极简代码。关于更多使用和安装细节，请参考 [lombok 官网](https://projectlombok.org/download)。

## 2. 是否支持动态添加作业?

回答：

动态添加作业这个概念每个人理解不尽相同。

ElasticJob 为 jar 包，由开发或运维人员负责启动。启动时自动向注册中心注册作业信息并进行分布式协调，因此并不需要手工在注册中心填写作业信息。
但注册中心与作业部署机无从属关系，注册中心并不能控制将单点的作业分发至其他作业机，也无法将远程服务器未启动的作业启动。
ElasticJob 并不会包含 ssh 免密管理等功能。

综上所述，ElasticJob 已做了基本动态添加功能，但无法做到真正意义的完全自动化添加。

## 3. 为什么在代码或配置文件中修改了作业配置，注册中心配置却没有更新?

回答：

ElasticJob 采用无中心化设计，若每个客户端的配置不一致，不做控制的话，最后一个启动的客户端配置将会成为注册中心的最终配置。

ElasticJob 提出了 overwrite 概念，可通过 JobConfiguration 或 Spring 命名空间配置。
`overwrite=true` 即允许客户端配置覆盖注册中心，反之则不允许。
如果注册中心无相关作业的配置，则无论 overwrite 是否配置，客户端配置都将写入注册中心。

## 4. 作业与注册中心无法通信会如何?

回答：

为了保证作业的在分布式场景下的一致性，一旦作业与注册中心无法通信，运行中的作业会立刻停止执行，但作业的进程不会退出。
这样做的目的是为了防止作业重分片时，将与注册中心失去联系的节点执行的分片分配给另外节点，导致同一分片在两个节点中同时执行。
当作业节点恢复与注册中心联系时，将重新参与分片并恢复执行新的分配到的分片。

## 5. ElasticJob 有何使用限制?

回答：

* 作业启动成功后修改作业名称视为新作业，原作业废弃。

* 一旦有服务器波动，或者修改分片项，将会触发重新分片；触发重新分片将会导致运行中的流式处理的作业在执行完本次作业后不再继续执行，等待分片结束后再恢复正常。

* 开启 monitorExecution 才能实现分布式作业幂等性（即不会在多个作业服务器运行同一个分片）的功能，但 monitorExecution 对短时间内执行的作业（如秒级触发）性能影响较大，建议关闭并自行实现幂等性。

## 6. 怀疑 ElasticJob 在分布式环境中有问题，但无法重现又不能在线上环境调试，应该怎么做?

回答：

分布式问题非常难于调试和重现，为此 ElasticJob 提供了 dump 命令。

如果您怀疑某些场景出现问题，可参照[作业信息导出](/cn/user-manual/operation/dump/)将作业运行时信息提交至社区。
ElasticJob 会过滤 IP 地址，以及 RDB 事件追踪数据源配置中键名表示密码、密钥、令牌、API key、用户名、URL 或连接属性的值，但不过滤作业的 `props`、`jobParameter` 等其他内容，分享导出结果前请先检查其中是否包含敏感信息。

## 7. 控制台界面无法正常显示?

回答：

使用控制台时应确保与 ElasticJob 相关版本保持一致，否则会导致不可用。

## 8. 为什么控制台界面中的作业状态是分片待调整?

回答：

分片待调整表示作业已启动但尚未获得分片时的状态。

## 9. 为什么首次启动存在任务调度延迟的情况？

回答：
ElasticJob 执行任务会获取本机IP，首次可能存在获取IP较慢的情况。尝试设置 `-Djava.net.preferIPv4Stack=true`.
没有 IPv4 地址的主机请不要设置该选项，设置后 JVM 看不到 IPv6 地址。


## 10. Windows环境下，运行ShardingSphere-ElasticJob-UI，找不到或无法加载主类 org.apache.shardingsphere.elasticjob.lite.ui.Bootstrap，如何解决？

回答：

某些解压缩工具在解压ShardingSphere-ElasticJob-UI二进制包时可能将文件名截断，导致找不到某些类。

解决方案：

打开cmd.exe并执行下面的命令：

```bash
tar zxvf apache-shardingsphere-elasticjob-${RELEASE.VERSION}-lite-ui-bin.tar.gz
```

## 11. 在多网卡的情况下无法获取到合适的 IP

回答：

可以通过系统变量 `elasticjob.preferred.network.interface` 指定网卡或 `elasticjob.preferred.network.ip` 指定IP地址。

例如:

1. 指定网卡 eno1：`-Delasticjob.preferred.network.interface=eno1`。
1. 指定IP地址 192.168.0.100：`-Delasticjob.preferred.network.ip=192.168.0.100`。
1. 泛指IP地址(正则表达式) 192.168.*：`-Delasticjob.preferred.network.ip=192.168.*`。
1. 按前缀指定 IPv6 地址 2001:db8:：`-Delasticjob.preferred.network.ip=2001:db8:`。
1. 主机同时有 IPv4 和 IPv6 地址时优先使用 IPv6 地址：`-Delasticjob.preferred.network.ipv6=true`。

## 12. zk授权升级,在滚动部署过程中出现实例假死,回退到历史版本也依然存在假死。

回答:

在滚动部署过程中,会触发竞争选举leader,有密码的实例会给zk目录加密导致无密码的实例不可访问,最终导致整体选举阻塞。

例如:

通过日志可以发现会抛出-102异常:

```bash
xxxx-07-27 22:33:55.224 [DEBUG] [localhost-startStop-1-EventThread] [] [] [] - o.a.c.f.r.c.TreeCache : processResult: CuratorEventImpl{type=GET_DATA, resultCode=-102, path='/xxx/leader/election/latch/_c_bccccdcc-1134-4e0a-bb52-59a13836434a-latch-0000000047', name='null', children=null, context=null, stat=null, data=null, watchedEvent=null, aclList=null}
```

解决方案:

1.如果您在升级的过程中出现回退历史版本也依然假死的问题,建议删除zk上所有作业目录,之后再重启历史版本。
2.计算出合理的作业执行间隙,比如晚上21:00-21:30作业不会触发,在此期间先将实例全部停止,然后将带密码的版本全部部署上线。

## 13. 如何汇总所有分片的执行结果？

回答：

ElasticJob 不会收集各分片的执行结果，需要将结果保存到外部存储，再通过分布式监听器汇总：

1. 在 `execute()` 中将当前分片的结果写入 Redis、数据库等外部存储，以作业名称、轮次标识和分片项作为 key。
1. 实现一个继承 `AbstractDistributeOnceElasticJobListener` 的监听器。
   作业的所有分片项都登记完成后，它的 `doAfterJobExecutedAtLastCompleted` 方法只会在其中一个作业实例上执行一次。
   传入的 `ShardingContexts` 只包含该实例自己的分片项，因此需要从外部存储读取分片项 `0` 到 `shardingTotalCount - 1` 的结果，汇总后再删除。
1. 通过 SPI 注册监听器，并将其类型加入作业的 `jobListenerTypes`。

每次执行都需要自己的轮次标识，避免不同轮次的结果混在一起。
同一轮次的所有分片和监听器必须能得出相同的标识，例如根据本次执行的计划触发时间，或本次处理的业务日期。
不要用任务 ID（task ID）作为轮次标识。它由作业名称、分片项、执行类型和作业实例 ID 组成，
不包含时间，只要分片结果不变，每次执行的任务 ID 都相同。

```java
public class MyJob implements SimpleJob {
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        // 处理 shardingContext.getShardingItem() 对应的数据，
        // 然后以 (shardingContext.getJobName(), 轮次标识, shardingContext.getShardingItem()) 为 key 保存结果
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
            // 读取以 (shardingContexts.getJobName(), 轮次标识, item) 为 key 保存的结果
            // 缺少结果说明该分片项没有成功执行完
        }
        // 汇总结果，然后删除
    }
    
    @Override
    public String getType() {
        return "RESULT_AGGREGATION";
    }
}
```

将监听器的类名写入 `META-INF/services/org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener`：

```
com.example.MyResultAggregationListener
```

再将监听器类型加入作业配置，如 `JobConfiguration.newBuilder("myJob", 3).jobListenerTypes("RESULT_AGGREGATION")`。

监听器由 SPI 通过无参构造器创建，不由 Spring 管理，需要自行创建或获取访问外部存储的客户端。
构造器的两个参数分别是等待所有分片开始、等待所有分片完成的超时时间（毫秒）。
请使用有限值，并让完成超时长于单个分片项的最长执行时间。
如果所有分片项没有在超时前完成（例如某个作业实例宕机），等待会以异常结束并交由作业错误处理策略处理，本轮不会调用 `doAfterJobExecutedAtLastCompleted`。
详情请参见[分布式监听器配置项](/cn/user-manual/configuration/#分布式监听器配置项)。

## 14. ElasticJob 是否支持 IPv6？

回答：

支持。ElasticJob 默认优先使用作业服务器的 IPv4 地址，作业服务器没有可用的 IPv4 地址时使用 IPv6 地址。
需要优先使用 IPv6 地址时，可以设置 `-Delasticjob.preferred.network.ipv6=true`；需要直接指定作业服务器 IP 时，可以设置 `-Delasticjob.instance.ip=2001:db8::1`。

详细说明请参考[部署指南](/cn/user-manual/operation/deploy-guide)中的“IPv6”一节。

## 15. 为什么轨迹表里会出现 `Sharding item for job '<name>' is empty.`？

回答：

当某个作业实例在一轮执行中没有获得任何分片项时，`ElasticJobExecutor` 会提前结束本轮而不运行作业，并发布一条状态为 `TASK_FINISHED`、消息为 `Sharding item for job '<name>' is empty.` 的 `JobStatusTraceEvent`（依赖作业在触发时如果没有就绪的分片项，会在发布该消息之前直接返回）。
它出现在 RDB 事件追踪的 `JOB_STATUS_TRACE_LOG` 表（`message` 列，参见[表结构说明](/cn/user-manual/usage/tracing/table-structure)）以及任何读取 `JobStatusTraceEvent` 的追踪监听器或工具中，同时也会以 `TRACE` 级别输出日志。

这条消息虽然看起来像报错，但在以下场景中属于正常现象：

1. **实例数多于分片数**：例如 `shardingTotalCount=1` 且有三个实例时，只有一个实例持有分片项 `0`，其余两个实例没有分片项。
1. **服务器或分片项被禁用**：该实例所在服务器处于禁用状态（`servers/<ip>` 的值为 `DISABLED`，通过 `JobConfiguration#disabled` 或 `JobOperateAPI#disable` 设置），或者分配给该实例的分片项全部被禁用（`sharding/<item>/disabled`，通过 `ShardingOperateAPI#disable` 设置）。
1. **等待下一次分片**：实例在上一次分片之后才加入，在下一次分片执行前没有分片项。启用 `staticSharding` 时，新实例上线不会触发重新分片，因此新实例在 `shardingTotalCount` 或 `label` 变更或发生重新分片前一直不会分到分片项。
1. **作业配置了 `label`**：配置了 `label` 的作业只在 `elasticjob.instance.labels`（或环境变量 `ELASTICJOB_INSTANCE_LABELS`）中包含完全相同标签（区分大小写，忽略首尾空白）的可用实例上运行。不带该标签的实例不会分到分片项；如果在执行分片时没有任何可用实例带有该标签，则所有分片项都不会分配给任何实例（`sharding/<item>/instance` 节点会被清空，且主节点会输出警告日志），直到带有该标签的实例上线。
1. **分片项被失效转移接管**：开启 `failover` 后，如果该实例持有的所有分片项都已被其他实例接管（存在 `sharding/<item>/failover` 节点），该实例在本轮会跳过这些分片项。
1. **单分片轮转（`SINGLE_SHARDING_BALANCE`）**：轮转将 `next-job-instance-ip` 设为下一实例所在服务器的 IP，并将 `sharding/0/fence` 更新为该实例的 `fencingToken:jobInstanceId`，不会改写 `sharding/0/instance`，因此未被本次轮转选中的实例（包括最近一次分片分配的实例）在再次轮到自己之前会拿到空分片列表。
1. **开启 `monitorExecution` 时存在另一次执行的 `running` 节点**：单实例上的普通重叠触发会被记为 Quartz misfire，不会打印本消息。本场景适用于该实例持有的所有分片项均已存在来自另一次执行的 `sharding/<item>/running` 节点（此时 `ExecutionContextService` 会在执行前剔除这些分片项），且不包含本实例在超时或关闭后仍保留运行的执行。如果本 JVM 内仍有保留运行的分片项，下一次触发会走 `ElasticJobExecutor` 的 misfire 路径并报告 `Previous job '<name>' - shardingItems '...' is still running, misfired job will start after previous job completed.`。

要区分正常现象与缺陷，可以检查当前分片分配情况（参见[操作 API](/cn/user-manual/usage/operation-api/)）：

- `ShardingStatisticsAPI#getShardingInfo(jobName)` 返回每个分片项的 `serverIp`、`instanceId`、`status`（`DISABLED`、`RUNNING`、`SHARDING_FLAG` 或 `PENDING`）和 `failover`。如果分片项没有对应的在线实例，`serverIp` 和 `instanceId` 为 `null`，`status` 为 `SHARDING_FLAG`（除非处于 `DISABLED` 或 `RUNNING`）。对于 `SINGLE_SHARDING_BALANCE` 作业，轮转不会改写 `sharding/0/instance`，因此它仍显示最近一次分片分配的实例，而不是当前轮转持有者（例如在 A、B、C 三个实例之间从 A 轮转到 B 再到 C 后，它仍显示 A）。
- `JobStatisticsAPI#getJobBriefInfo(jobName)` 返回作业级汇总信息（`status`、`instanceCount` 和 `shardingTotalCount`）。在非 `CRASHED` 且非 `DISABLED` 的情况下，如果没有任何分片项分配给实例，或存在分片项指向不在 `instances` 下的实例，其 `status` 为 `SHARDING_FLAG`。
- 在注册中心中，可查看 `sharding/<item>/instance`（分片项分配的实例 ID；对于 `SINGLE_SHARDING_BALANCE`，轮转不会改写该节点，因此它仍保留最近一次分片分配的实例）、`instances/<instanceId>`（在线实例）、`servers/<ip>`（是否为 `DISABLED`）、`sharding/<item>/disabled`（是否禁用）和 `sharding/<item>/running`（是否运行中）。对于 `SINGLE_SHARDING_BALANCE`，请查看 `sharding/0/fence`（格式为 `fencingToken:jobInstanceId`）确认当前轮转持有者，并查看 `next-job-instance-ip` 确认下一实例所在服务器的 IP。

如果每个分片项都已分配给在线实例，只是作业没有在其他实例上运行，或者满足上述任一正常场景，则该消息符合预期。
如果出现以下任一情况，请按缺陷反馈：

- 下一次触发执行重新分片后，存在可以运行该作业的在线可用实例（服务器和分片项均未禁用、不缺少带有作业 `label` 的实例、未开启 `staticSharding`，且原持有实例并非在执行完 CRON 表达式的最后一次触发后下线），但仍有分片项没有分配给任何在线实例。因为重新分片只在下一次触发时执行，所以重启后在下一次触发前分片项仍会指向旧实例 ID；开启 `staticSharding` 时，实例下线后监听器和 reconcile 都不会重新分片，分片项会一直保留在原实例上；在最后一次触发后下线的实例也会保留其分片项。
- 作业关闭了 `failover`，持有分片项（见 `sharding/<item>/instance`）的实例在服务器（`servers/<ip>`）和分片项（`sharding/<item>/disabled`）均未禁用、依赖作业的该分片项已就绪、不存在 `sharding/<item>/running` 节点（开启 `monitorExecution` 时），且未发生 `SINGLE_SHARDING_BALANCE` 轮转将分片项 `0` 移至其他实例（请查看存储 `fencingToken:jobInstanceId` 的 `sharding/0/fence` 与存储服务器 IP 的 `next-job-instance-ip`）的情况下，仍没有执行该分片项。

在 ElasticJob `3.0.5` 及更早版本中，重启后出现该消息可能是已知的本地缓存过期缺陷；不过应先排查上述正常场景，因为服务器或分片项被禁用以及 `label` 不匹配也会打印同样的消息。
当时实例从异步更新的本地缓存读取分片项归属，因此单实例重启后可能读到旧实例 ID 而跳过执行，多实例场景下的从节点（follower）也可能以同样方式跳过或重复执行分片项（参见 [#2583](https://github.com/apache/shardingsphere-elasticjob/pull/2583)）。
`3.0.6` 已通过直接从注册中心读取 `sharding/<item>/instance` 修复此问题。
