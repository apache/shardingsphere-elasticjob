+++
pre = "<b>5.1. </b>"
title = "作业分片策略"
weight = 1
chapter = true
+++

作业分片策略，用于将作业在分布式环境下分解成为任务使用。

| *SPI 名称*                             | *详细说明*                                                     |
| ------------------------------------- | ------------------------------------------------------------- |
| JobShardingStrategy                   | 作业分片策略                                                    |

| *已知实现类*                              | *详细说明*                                                      |
| ---------------------------------------- | -------------------------------------------------------------- |
| AverageAllocationJobShardingStrategy     | 根据分片项平均分片                                               |
| OdevitySortByNameJobShardingStrategy     | 根据作业名称哈希值的奇偶数决定按照作业服务器 IP 升序或是降序的方式分片 |
| RoundRobinByNameJobShardingStrategy      | 根据作业名称轮询分片                                             |
| SingleShardingBalanceJobShardingStrategy | 根据作业名称哈希值和当前时间轮换作业实例顺序后平均分片               |

## 在自定义分片策略中识别作业实例

`JobShardingStrategy#sharding` 的 `jobInstances` 参数是所有参与分片的作业实例。
如果作业配置了 `label`，其中只包含带有该标签的作业实例，因此自定义分片策略不需要再按作业的标签过滤作业实例。详见[部署指南](/cn/user-manual/operation/deploy-guide)中的“让作业只在指定的作业实例上运行”。
自定义分片策略可以通过 `JobInstance` 识别作业实例，从而将分片项分配给指定的作业实例，例如按机房或单元分片：

- `JobInstance#getServerIp()`：作业实例所在作业服务器的 IP 地址，是 IPv4 地址，或规范压缩写法的 IPv6 地址（例如 `2001:db8::1`）。可通过系统属性 `elasticjob.instance.ip` 或环境变量 `ELASTICJOB_INSTANCE_IP` 指定。
- `JobInstance#getLabels()`：作业实例的标签，多个标签以逗号分隔，没有配置标签时为 `null`。可通过系统属性 `elasticjob.instance.labels` 或环境变量 `ELASTICJOB_INSTANCE_LABELS` 配置。
- `JobInstance#hasLabel(String)`：作业实例是否带有该标签，标签必须与作业实例的某一个标签完全相同，忽略标签两端的空白，区分大小写。

这些配置的详细说明请参考[部署指南](/cn/user-manual/operation/deploy-guide)。标签在作业实例启动时读取，修改后需要重启作业实例才能生效。

作业实例主键（`JobInstance#getJobInstanceId()`）仅用于唯一标识作业实例，其格式属于内部实现，请不要通过解析主键来获取 IP 地址等信息。

下面的示例将所有分片项平均分配给带有 `zone-a` 标签的作业实例，如果没有这样的作业实例，则在所有作业实例之间平均分片。
如果作业配置了 `label`（例如 `gray`），分片策略收到的只有带有 `gray` 标签的作业实例，示例再按 `zone-a` 过滤这些作业实例：

```java
public final class ZoneFirstJobShardingStrategy implements JobShardingStrategy {
    
    private static final String ZONE_LABEL = "zone-a";
    
    @Override
    public Map<JobInstance, List<Integer>> sharding(final List<JobInstance> jobInstances, final String jobName, final int shardingTotalCount) {
        List<JobInstance> zoneJobInstances = jobInstances.stream().filter(each -> each.hasLabel(ZONE_LABEL)).collect(Collectors.toList());
        return new AverageAllocationJobShardingStrategy().sharding(zoneJobInstances.isEmpty() ? jobInstances : zoneJobInstances, jobName, shardingTotalCount);
    }
    
    @Override
    public String getType() {
        return "ZONE_FIRST";
    }
}
```

将实现类的全限定类名添加到 `META-INF/services/org.apache.shardingsphere.elasticjob.kernel.internal.sharding.strategy.JobShardingStrategy` 文件中，并将作业配置的 `jobShardingStrategyType` 设置为 `ZONE_FIRST` 即可使用。
