+++
title = "使用 Spring Boot Starter"
weight = 2
chapter = true
+++

ElasticJob 的 Spring Boot Starter 集成了 TracingConfiguration 自动配置，
开发者只需注册一个 DataSource 到 Spring 容器中并在配置文件指定事件追踪数据源类型，
Starter 就会自动创建一个 TracingConfiguration 实例并注册到 Spring 容器中。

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

## 注解作业

使用 `@ElasticJobConfiguration` 声明并由 `@ElasticJobScan` 注册的作业，与 `elasticjob.jobs` 中配置的作业一样会记录事件追踪。
`includeJobNames` 和 `excludeJobNames` 匹配的是注解中的 `jobName`。
如果注解已经通过 `extraConfigurations` 指定了事件追踪配置，Starter 会保留它，不会再添加容器中的 `TracingConfiguration`。

事件追踪配置会作为作业配置的一部分保存到注册中心。
注解的 `overwrite` 为 `false`（默认值）且注册中心中已有该作业的配置时，作业会继续使用注册中心中保存的配置，
此时开启事件追踪，或修改 `includeJobNames`、`excludeJobNames`，都不会对该作业生效，
需要将 `overwrite` 设为 `true` 并启动一次作业。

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

作业是否记录事件追踪会作为作业配置的一部分保存到注册中心。
`overwrite` 为 `false`（默认值）时，已经注册过的作业会继续使用注册中心中保存的配置，
修改 `includeJobNames` 或 `excludeJobNames` 对它不起作用。
修改之后，需要将相关作业的 `overwrite` 设为 `true` 并启动一次，如 `elasticjob.jobs.frequentJob.overwrite=true`。
注意这样会把完整的本地作业配置保存到注册中心，而不仅仅是事件追踪部分。
`overwrite` 的说明请参见 [Spring Boot Starter 配置](/cn/user-manual/configuration/spring-boot-starter)。
