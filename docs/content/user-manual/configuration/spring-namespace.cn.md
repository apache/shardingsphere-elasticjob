+++
title = "Spring 命名空间"
weight = 3
chapter = true
+++

使用 Spring 命名空间需在 pom.xml 文件中添加 elasticjob-spring 模块的依赖。

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-spring-namespace</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```

命名空间：[http://shardingsphere.apache.org/schema/elasticjob/elasticjob.xsd](http://shardingsphere.apache.org/schema/elasticjob/elasticjob.xsd)

## Spring Framework 兼容性

命名空间模块以 Spring Framework 5.3 编译，并使用 Spring Boot 3.5 和 4.0 对应的 Spring Framework 6.2 和 7.0 进行测试。Spring Framework 6 和 7 要求 JDK 17 或更高版本。

## 注册中心配置

\<elasticjob:zookeeper />

可配置属性：

| 属性名                             | 是否必填 |
|---------------------------------|:-----|
| id                              | 是    |
| server-lists                    | 是    |
| namespace                       | 是    |
| base-sleep-time-milliseconds    | 否    |
| max-sleep-time-milliseconds     | 否    |
| max-retries                     | 否    |
| session-timeout-milliseconds    | 否    |
| connection-timeout-milliseconds | 否    |
| digest                          | 否    |
| ensemble-tracker                | 否    |

`<elasticjob:etcd />`、`<elasticjob:nacos />` 和 `<elasticjob:memory />` 也已支持，
各类型的属性与配置示例见[注册中心配置](/cn/user-manual/configuration/registry-center)章节。

## 作业配置

\<elasticjob:job />

可配置属性：

| 属性名                               | 是否必填 |
|-----------------------------------|:-----|
| id                                | 是    |
| job-type                          | 否    |
| job-ref                           | 否    |
| registry-center-ref               | 是    |
| tracing-ref                       | 否    |
| cron                              | 否    |
| time-zone                         | 否    |
| fixed-rate-millis                 | 否    |
| sharding-total-count              | 是    |
| sharding-item-parameters          | 否    |
| job-parameter                     | 否    |
| monitor-execution                 | 否    |
| failover                          | 否    |
| misfire                           | 否    |
| max-time-diff-seconds             | 否    |
| reconcile-interval-minutes        | 否    |
| job-sharding-strategy-type        | 否    |
| job-executor-service-handler-type | 否    |
| job-error-handler-type            | 否    |
| job-listener-types                | 否    |
| description                       | 否    |
| disabled                          | 否    |
| overwrite                         | 否    |
| label                             | 否    |
| static-sharding                   | 否    |
| max-wait-millis                   | 否    |
| shutdown-after-last-fire          | 否    |
| execution-timeout-millis          | 否    |
| depends-on                        | 否    |
| dependency-mode                   | 否    |

使用 `job-ref` 引用作业 Bean，或使用 `job-type` 指定作业类型（例如 `SCRIPT`）。
如需配置作业属性，请在 `<elasticjob:job>` 中添加 Spring 的 `<props>` 子元素。

`fixed-rate-millis` 的单位为毫秒，可替代 `cron`，缺省值为 `0`，表示未设置。
它与 `cron` 互斥。配置了 `fixed-rate-millis` 而没有配置 `cron` 的作业会自动调度，其行为详见 [fixedRateMillis](/cn/user-manual/configuration)。

## 作业扫描配置

\<elasticjob:job-scanner />

通过 `@ElasticJobConfiguration` 声明作业配置后，可用作业扫描按包自动注册定时或一次性作业。
`cron` 非空创建 `ScheduleJobBootstrap` 并自动调度，`cron` 为空创建 `OneOffJobBootstrap` 需手动触发。
`fixedRateMillis` 非零时同样创建 `ScheduleJobBootstrap`。同时设置 `cron` 与 `fixedRateMillis` 的注解会被拒绝。

可配置属性：

| 属性名        | 是否必填 | 说明                              |
|------------|:-----|:--------------------------------|
| id         | 是    | 扫描配置 Bean 主键                    |
| base-package | 是    | 待扫描的包，支持单个包或逗号分隔的多个包        |

配置参考：

```xml
<elasticjob:job-scanner id="jobScanner" base-package="org.example.job" />
```

## 事件追踪配置

\<elasticjob:rdb-tracing />

可配置属性：

| 属性名             | 类型         | 是否必填 | 缺省值 | 描述              |
|-----------------|:-----------|:-----|:----|:----------------|
| id              | String     | 是    |     | 事件追踪 Bean 主键    |
| data-source-ref | DataSource | 是    |     | 事件追踪数据源 Bean 名称 |

## 快照导出配置

\<elasticjob:snapshot />

可配置属性：

| 属性名                 | 类型     | 是否必填 | 缺省值 | 描述                                                             |
|---------------------|:-------|:-----|:----|:---------------------------------------------------------------|
| id                  | String | 是    |     | 监控服务在 Spring 容器中的主键                                            |
| registry-center-ref | String | 是    |     | 注册中心 Bean 的引用，需引用 reg:zookeeper 的声明                            |
| dump-port           | String | 是    |     | 导出作业信息数据端口<br />使用方法: echo "dump@jobName" \| nc 127.0.0.1 9888 |
