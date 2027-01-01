+++
title = "使用 Spring Boot Starter"
weight = 2
chapter = true
+++

ElasticJob 的 Spring Boot Starter 集成了 TracingConfiguration 自动配置，
开发者只需在配置文件指定事件追踪数据源类型，并注册一个 DataSource 到 Spring 容器中或配置 `elasticjob.tracing.data-source.*`，
Starter 就会自动创建一个 TracingConfiguration 实例并注册到 Spring 容器中。
未配置 `elasticjob.tracing.data-source.*` 时，Starter 使用名为 `dataSource` 的 `DataSource` Bean；
没有该名称的 Bean 时，使用唯一的 `DataSource` Bean，存在多个时使用 primary 的那一个。

## 引入 Maven 依赖

引入 spring-boot-starter-jdbc 注册数据源或自行创建一个 DataSource Bean。

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-jdbc</artifactId>
    <version>${springboot.version}</version>
</dependency>
```

## 配置

```yaml
spring:
  datasource:
    url: jdbc:h2:mem:job_event_storage
    driver-class-name: org.h2.Driver
    username: sa
    password:

elasticjob:
  tracing:
    type: RDB
```

配置了 `elasticjob.tracing.data-source.url`、`username` 和 `password` 时，事件追踪数据通过独立的数据源存储。`elasticjob.tracing.data-source.driver-class-name` 为可选配置，未配置时会根据 JDBC URL 推断驱动类。
Starter 不会将它注册为 Bean，因此应用的 `DataSource` Bean 以及依赖它们的 Spring Boot 自动配置不受影响。
该数据源随 Spring 容器一同关闭。
如果应用自行定义了名为 `tracingDataSource` 的 `DataSource` Bean，事件追踪改用该 Bean。

## Micrometer 与 Prometheus

应用提供 Micrometer `MeterRegistry` Bean 时，Starter 会同时为作业添加类型为 `MICROMETER` 的 `TracingConfiguration`。Prometheus 导出由应用提供的 Prometheus registry 完成，ElasticJob 本身不创建 HTTP endpoint。

配置示例：引入 `elasticjob-tracing-micrometer` 与 `micrometer-registry-prometheus`，并配合 `spring-boot-starter-actuator`：

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-tracing-micrometer</artifactId>
    <version>${elasticjob.latest.version}</version>
</dependency>
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
```

容器中存在 `MeterRegistry` Bean 时，Starter 自动为作业添加 `MICROMETER` 类型的 `TracingConfiguration`，无需在 `elasticjob.tracing` 中配置类型；指标随 `/actuator/prometheus` 端点暴露。

Micrometer listener 会导出以下指标：

- `elasticjob.job.executions`：Counter，标签 `job.name`、`source`、`result`、`sharding.item`。
- `elasticjob.job.execution.duration`：Timer，单位秒，标签 `job.name`、`source`、`result`、`sharding.item`。
- `elasticjob.job.status`：Counter，标签 `job.name`、`state`、`execution.type`。
- `elasticjob.job.trigger.delay`：Timer，单位秒，标签 `job.name`。
- `elasticjob.job.executor.active`、`elasticjob.job.executor.pool`、`elasticjob.job.executor.queue`：Gauge，标签 `job.name`。
- `elasticjob.job.executor.rejected`：Counter，标签 `job.name`。被作业线程池拒绝的分片项任务数。
- `elasticjob.job.unexecuted`：Counter，标签 `job.name`、`state`、`execution.type`。当 `state` 为 `TASK_ERROR`、`TASK_DROPPED`、`TASK_FAILED`、`TASK_LOST`、`TASK_KILLED`、`TASK_GONE`、`TASK_GONE_BY_OPERATOR`、`TASK_UNREACHABLE` 或 `TASK_UNKNOWN` 时，除 `elasticjob.job.status` 外也会递增。
- `elasticjob.job.executions.running`：Gauge，标签 `job.name`。已开始但尚未完成的分片项执行数。
- `elasticjob.job.last.execution.timestamp`：Gauge，单位为 epoch 秒，标签 `job.name`、`result`（`success` 或 `failure`）。最近一次执行的完成时间。
- `elasticjob.job.execution.failures`：Counter，标签 `job.name`、`exception`。`exception` 为失败原因的简单类名，不包含异常信息。每个作业最多保留 20 个不同的名称，其余记为 `other`。
- `elasticjob.job.misfire`：Counter，标签 `job.name`。触发时上一次执行的分片项仍在运行的次数。
- `elasticjob.job.failover`：Counter，标签 `job.name`。本实例从失效作业实例接管的分片项数。
- `elasticjob.job.sharding`：Counter，标签 `job.name`。本实例参与的重新分片次数。
- `elasticjob.job.sharding.items`：Gauge，标签 `job.name`。分配给本实例的分片项数，每次构建执行的分片上下文时更新。
- `elasticjob.job.instances`：Gauge，标签 `job.name`。在线的作业实例数。
- `elasticjob.job.paused`：Gauge，标签 `job.name`。本实例的作业服务器被禁用时为 1，否则为 0。
- `elasticjob.job.instances` 和 `elasticjob.job.paused` 在作业每次触发后从注册中心读取并保存在 listener 中，抓取指标时不会读取注册中心。作业不触发时它们不会刷新，读取失败会被忽略。
- 作业的调度器关闭后，该作业的 Gauge 会被移除；以相同名称重新创建的作业会重新注册它们。Counter 和 Timer 保留。

RDB 追踪和 Micrometer 追踪可以同时运行。需要 Prometheus 输出时，在应用中添加 `micrometer-registry-prometheus` 和 `elasticjob-tracing-micrometer`。

### 指标如何到达时序数据库

`elasticjob-tracing-micrometer` 只负责把作业指标写入传入的 `MeterRegistry`，不负责把指标发送到任何地方。指标到达时序数据库的剩余链路由应用和监控基础设施负责：

1. 应用提供 Prometheus 的 `MeterRegistry`（例如 `micrometer-registry-prometheus` 配合 `spring-boot-starter-actuator`），ElasticJob 的 `elasticjob.job.*` 指标随之出现在 `/actuator/prometheus` 端点。
2. Prometheus 按自身配置抓取该端点。
3. 如需持久化，在 Prometheus 配置中开启 remote write 到 VictoriaMetrics、Thanos 或 Mimir 等时序数据库。

Prometheus remote write 是 Prometheus 自身的配置，与 ElasticJob 无关。若不希望经过 Prometheus，Micrometer 也提供 push 型注册表（如 OTLP、InfluxDB、Datadog），在应用中替换 `MeterRegistry` 实现即可，链路同样在 ElasticJob 之外。

## 注解作业

使用 `@ElasticJobConfiguration` 声明并由 `@ElasticJobScan` 注册的作业，与 `elasticjob.jobs` 中配置的作业一样会记录事件追踪。
`includeJobNames` 和 `excludeJobNames` 匹配的是注解中的 `jobName`。
如果注解已经通过 `extraConfigurations` 指定了相同类型的事件追踪配置，Starter 会保留它，不会重复添加容器中的同类型配置。RDB 和 Micrometer 等不同类型的追踪配置可以同时添加。

RDB 事件追踪配置会作为作业配置的一部分保存到注册中心，因此对于保存时带有该配置的作业，
关闭 RDB 事件追踪或排除该作业需要将注解的 `overwrite` 设为 `true`。
修改何时生效请参见[指定需要追踪的作业](#指定需要追踪的作业)。

## 作业启动

指定事件追踪数据源类型为 RDB，TracingConfiguration 会自动注册到容器中，如果与 elasticjob-spring-boot-starter 配合使用，
开发者无需进行其他额外的操作，作业启动器会自动使用创建的 TracingConfiguration。

## 指定需要追踪的作业

默认情况下，`elasticjob.jobs` 中配置的所有作业都会记录事件追踪。
如果只想追踪部分作业，或者不想让执行很频繁的作业写入事件追踪表，可以配置以下任意一个属性。
属性值为作业名称，即 `elasticjob.jobs` 下的 key。

- `includeJobNames`：只有列出的作业记录事件追踪。
- `excludeJobNames`：除列出的作业外，其他作业都记录事件追踪。

两者只能配置一个，同时配置时 Starter 在创建作业启动器时会抛出异常。

**YAML**
```yaml
elasticjob:
  tracing:
    type: RDB
    excludeJobNames: [ frequentJob, anotherFrequentJob ]
```

**Properties**
```
elasticjob.tracing.type=RDB
elasticjob.tracing.excludeJobNames=frequentJob,anotherFrequentJob
```

在 properties 文件中，多个作业名称用逗号分隔，不要加方括号。
`elasticjob.tracing.excludeJobNames=[ frequentJob ]` 会被当作一个名为 `[ frequentJob ]` 的作业，实际上没有排除任何作业。

RDB 事件追踪配置（包括其数据源的设置）会作为作业配置的一部分保存到注册中心。
作业启动时，作业实例使用注册中心中保存的事件追踪配置，并加上本地配置中尚未保存的类型。
因此在 `overwrite` 为 `false`（默认值）时，对于注册中心中已有的作业：

- 如果保存的配置中没有 RDB 事件追踪，开启它或取消对该作业的排除，会在作业实例下次启动时对该实例生效。
  保存的配置不会改变，因此每个作业实例按自己的本地配置决定。
- 如果保存的配置中有 RDB 事件追踪，作业会继续按保存的数据源设置记录事件追踪。
  关闭 RDB 事件追踪、排除该作业或修改数据源设置都不会对它生效。
- Micrometer 事件追踪配置不会保存，对它的任何修改都在下次启动时生效。

如需修改保存的配置，请将 `overwrite` 设为 `true` 并启动一次作业，如 `elasticjob.jobs.frequentJob.overwrite=true`。
注意这样会把完整的本地作业配置保存到注册中心，而不仅仅是事件追踪部分。
`overwrite` 的说明请参见 [Spring Boot Starter 配置](/cn/user-manual/configuration/spring-boot-starter)。
