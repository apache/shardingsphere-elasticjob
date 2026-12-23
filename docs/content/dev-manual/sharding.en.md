+++
pre = "<b>5.1. </b>"
title = "Job Sharding Strategy"
weight = 1
chapter = true
+++

Job Sharding Strategy, used to sharding job to distributed tasks.

| *SPI Name*                            | *Description*                                               |
| ------------------------------------- | ----------------------------------------------------------- |
| JobShardingStrategy                   | Job sharding strategy                                       |

| *Implementation Class*                   | *Description*                                                                   |
| ---------------------------------------- | ------------------------------------------------------------------------------- |
| AverageAllocationJobShardingStrategy     | Sharding or average by sharding item                                            |
| OdevitySortByNameJobShardingStrategy     | Sharding for hash with job name to determine IP asc or desc                     |
| RoundRobinByNameJobShardingStrategy      | Sharding for round robin by name job                                            |
| SingleShardingBalanceJobShardingStrategy | Rotate job instances by job name hash and current time, then average allocation |

## Identify job instances in a custom sharding strategy

The `jobInstances` argument of `JobShardingStrategy#sharding` contains all job instances which participate in sharding.
If the job has a `label`, only the job instances which have the label are in it, so a custom sharding strategy does not need to filter the job instances by the label of the job. See "Run a job on specific job instances" in the [Deploy Guide](/en/user-manual/operation/deploy-guide).
A custom sharding strategy can identify job instances via `JobInstance` and assign sharding items to specified job instances, for example, by data center or unit:

- `JobInstance#getServerIp()`: the IP address of the job server where the job instance runs. It is an IPv4 address, or an IPv6 address in the canonical compressed form such as `2001:db8::1`. It can be specified by the system property `elasticjob.instance.ip` or the environment variable `ELASTICJOB_INSTANCE_IP`.
- `JobInstance#getLabels()`: the labels of the job instance, separated by comma, or `null` if no label is configured. They can be configured by the system property `elasticjob.instance.labels` or the environment variable `ELASTICJOB_INSTANCE_LABELS`.
- `JobInstance#hasLabel(String)`: whether the job instance has the label, which has to be equal to one of the labels of the job instance. Blanks around labels are ignored, and upper and lower case are different.

See the [Deploy Guide](/en/user-manual/operation/deploy-guide) for details of these settings. The labels are read when the job instance starts, so the job instance needs to be restarted after the labels are changed.

The job instance ID (`JobInstance#getJobInstanceId()`) is only used to identify a job instance uniquely, and its format is an internal implementation. Please do not parse it to get information such as the IP address.

The following example assigns all sharding items evenly to the job instances with the label `zone-a`, or shards evenly among all job instances if there is no such job instance.
If the job has a `label`, such as `gray`, the strategy only receives the job instances which have the label `gray`, and the example filters them by `zone-a`:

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

Add the fully qualified class name of the implementation to the `META-INF/services/org.apache.shardingsphere.elasticjob.kernel.internal.sharding.strategy.JobShardingStrategy` file, and set `jobShardingStrategyType` of the job configuration to `ZONE_FIRST` to use it.
