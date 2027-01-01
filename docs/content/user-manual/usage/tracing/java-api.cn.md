+++
title = "使用 Java API"
weight = 1
chapter = true
+++

ElasticJob 在配置中提供了 TracingConfiguration，内置关系型数据库和 Micrometer 两种事件追踪方式，同一个作业可以同时启用两者。
开发者也可以通过 SPI 自行扩展。

引入 `elasticjob-tracing-micrometer` 依赖：

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-tracing-micrometer</artifactId>
    <version>${elasticjob.latest.version}</version>
</dependency>
```

```java
    // 初始化数据源
    DataSource dataSource = ...;
    // 定义关系型数据库事件追踪配置
    TracingConfiguration tracingConfig = new TracingConfiguration<>("RDB", dataSource);
    // 初始化注册中心
    CoordinatorRegistryCenter regCenter = ...;
    // 初始化作业
    ElasticJob job = ...;
    // 初始化作业配置
    JobConfiguration jobConfig = ...;
    jobConfig.getExtraConfigurations().add(tracingConfig);

    // Micrometer 追踪可以与 RDB 追踪用于同一个作业。
    MeterRegistry meterRegistry = ...;
    TracingConfiguration<MeterRegistry> micrometerConfig = TracingConfiguration.fromStorageConfiguration(
            "MICROMETER", new MicrometerTracingStorageConfiguration(meterRegistry));
    jobConfig.getExtraConfigurations().add(micrometerConfig);

    new ScheduleJobBootstrap(regCenter, job, jobConfig).schedule();
```

指标只写入传入的 `MeterRegistry`，不会由 ElasticJob 发送到任何地方。指标如何经 Prometheus 到达时序数据库，参见 [Spring Boot Starter](/cn/user-manual/usage/tracing/spring-boot-starter/)。
