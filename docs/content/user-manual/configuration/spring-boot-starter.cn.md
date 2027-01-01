+++
title = "Spring Boot Starter"
weight = 2
chapter = true
+++

使用 Spring-boot 需在 pom.xml 文件中添加 elasticjob-spring-boot-starter 模块的依赖。

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-spring-boot-starter</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```

## Spring Boot 兼容性

Starter 以 Spring Boot 2.7 编译。同一套构件在 Spring Boot 2.7、3.5 和 4.0 上测试，应用无论运行在哪一条线上，都使用同一个依赖。

- Spring Boot 2.7 要求 JDK 8 或更高版本。应用需要使用 SnakeYAML 2；如果应用带有 `application.yml`，还需要使用 Spring Boot 2.7.10 或更高版本，参见 [SnakeYAML 与 Spring Boot 2](#snakeyaml-与-spring-boot-2)。
- Spring Boot 3.5 和 4.0 要求 JDK 17 或更高版本，与 Spring Boot 本身的要求一致。

## SLF4J 与 Spring Boot 2

ElasticJob 通过 SLF4J 2.0 输出日志，它的构件已声明对 SLF4J 2.0 的依赖。
Spring Boot 3.5 和 4.0 同样使用 SLF4J 2.0，运行在这两条线上的应用无需额外处理。

Spring Boot 2.7 需要 SLF4J 1.7 搭配 Logback 1.2。它的 `LogbackLoggingSystem` 需要类 `org.slf4j.impl.StaticLoggerBinder`，Logback 1.2 提供这个类，Logback 1.3 及以上版本不提供，
而 SLF4J 2.0 不会使用 Logback 1.2 的绑定：它找不到任何 provider，因此不输出日志。
ElasticJob 自身只调用 SLF4J 1.7 同样提供的日志方法，因此无需任何改动就能运行在 SLF4J 1.7 上。
Spring Boot 2.7 应用在 SLF4J 和 Logback 方面该怎么做，取决于它的构建方式：

- 构建使用了 Spring Boot BOM，即在 Maven 中以 `spring-boot-starter-parent` 为父 POM，或在 `dependencyManagement` 中导入 `spring-boot-dependencies`。
  SLF4J 和 Logback 方面无需任何处理。BOM 会为整个应用统一指定 SLF4J 1.7.36 和 Logback 1.2，其优先级高于 ElasticJob 声明的 SLF4J 2.0。
  SnakeYAML 是另一回事，参见 [SnakeYAML 与 Spring Boot 2](#snakeyaml-与-spring-boot-2)。
- 构建没有使用 Spring Boot BOM。应用会同时得到 ElasticJob 声明的 SLF4J 2.0 和 Spring Boot 自带的 Logback 1.2，不会输出任何日志。
  请按下面的方式，把 SLF4J 和 Logback 的版本指定为 Spring Boot 2.7 需要的 SLF4J 1.7 和 Logback 1.2 系列。
  使用其他构建工具时，请以对应的方式强制指定相同的版本。

在 Maven 中，把这些版本写在应用的 `dependencyManagement` 里：

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.slf4j</groupId>
            <artifactId>slf4j-api</artifactId>
            <version>1.7.36</version>
        </dependency>
        <dependency>
            <groupId>org.slf4j</groupId>
            <artifactId>jcl-over-slf4j</artifactId>
            <version>1.7.36</version>
        </dependency>
        <dependency>
            <groupId>org.slf4j</groupId>
            <artifactId>jul-to-slf4j</artifactId>
            <version>1.7.36</version>
        </dependency>
        <dependency>
            <groupId>ch.qos.logback</groupId>
            <artifactId>logback-classic</artifactId>
            <version>1.2.13</version>
        </dependency>
        <dependency>
            <groupId>ch.qos.logback</groupId>
            <artifactId>logback-core</artifactId>
            <version>1.2.13</version>
        </dependency>
    </dependencies>
</dependencyManagement>
```

SLF4J 和 Logback 的版本不匹配时，应用不会输出日志，或者无法启动：

- SLF4J 2.0 搭配 Logback 1.2，没有使用 BOM 的 Spring Boot 2.7 应用就是这种情况：Spring Boot 可以启动，但不会输出任何日志，也没有报错。
  控制台上只会看到 SLF4J 打印的警告，其中包括 `SLF4J(W): No SLF4J providers were found.`、`SLF4J(W): Defaulting to no-operation (NOP) logger implementation`、
  `SLF4J(W): Class path contains SLF4J bindings targeting slf4j-api versions 1.7.x or earlier.` 和 `SLF4J(W): Ignoring binding found at [jar:file:/.../logback-classic-1.2.12.jar!/org/slf4j/impl/StaticLoggerBinder.class]`。
- Spring Boot 2.7 搭配 Logback 1.3 及以上版本，无论 SLF4J 是 1.7 还是 2.0：应用启动失败，抛出 `java.lang.NoClassDefFoundError: org/slf4j/impl/StaticLoggerBinder`，
  异常位于 `org.springframework.boot.logging.logback.LogbackLoggingSystem`。

Starter 的测试分别运行在：Spring Boot 2.7 搭配 SLF4J 1.7 和 Logback 1.2，Spring Boot 3.5 搭配 SLF4J 2.0 和 Logback 1.5，以及 Spring Boot 4.0 搭配 SLF4J 2.0 和 Logback 1.5。

## SnakeYAML 与 Spring Boot 2

ElasticJob 需要 SnakeYAML 2.0 及其以上版本来读取作业配置：它会调用 `LoaderOptions#setTagInspector`，这个方法是 SnakeYAML 2.0 加入的。
Spring Boot 3.5 和 4.0 管理的是 SnakeYAML 2，运行在这两条线上的应用无需额外处理。

Spring Boot 2.7 管理的是 SnakeYAML 1.30，因此 Spring Boot 2.7 应用必须升级它，无论是否使用 Spring Boot BOM。
否则应用无法启动：Spring Boot 会输出 `Application run failed`，并抛出 `java.lang.NoClassDefFoundError: org/yaml/snakeyaml/inspector/TagInspector`，
异常位于 `org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine`，发生在 ElasticJob 创建第一个作业并读取其配置时。
在 JDK 8 上，这个错误会被包装成 `java.lang.BootstrapMethodError`。

Spring Boot 2.7.10 是第一个能用 SnakeYAML 2 读取 `application.yml` 的版本。
使用 Spring Boot 2.7.9 及更早版本时，带有 `application.yml` 的应用同样无法启动：Spring Boot 会输出 `Application run failed`，
并抛出针对构造方法 `org.yaml.snakeyaml.representer.Representer.<init>()` 的 `java.lang.NoSuchMethodError`，异常位于 `org.springframework.boot.env.OriginTrackedYamlLoader`。
因此这样的应用需要使用 Spring Boot 2.7.10 及其以上版本。

在 Maven 中，怎么处理取决于应用的构建方式。下面的示例使用 SnakeYAML 2.2，即 ElasticJob 构建和测试时使用的版本：

- 构建以 `spring-boot-starter-parent` 为父 POM。设置属性 `snakeyaml.version`：

  ```xml
  <properties>
      <snakeyaml.version>2.2</snakeyaml.version>
  </properties>
  ```

- 构建在 `dependencyManagement` 中导入了 `spring-boot-dependencies`。把 SnakeYAML 加到同一个 `dependencyManagement` 中。应用自己声明的版本优先于导入的 BOM：

  ```xml
  <dependencyManagement>
      <dependencies>
          <dependency>
              <groupId>org.yaml</groupId>
              <artifactId>snakeyaml</artifactId>
              <version>2.2</version>
          </dependency>
          <dependency>
              <groupId>org.springframework.boot</groupId>
              <artifactId>spring-boot-dependencies</artifactId>
              <version>2.7.18</version>
              <type>pom</type>
              <scope>import</scope>
          </dependency>
      </dependencies>
  </dependencyManagement>
  ```

- 构建没有使用 Spring Boot BOM。Maven 会采用 `spring-boot-starter` 声明的 SnakeYAML 1.30，因为它优先选择离应用更近的声明，而不是 ElasticJob 的声明。
  请把下面这一项加到应用的 `dependencyManagement` 中，与上文的 SLF4J 和 Logback 版本放在一起：

  ```xml
  <dependency>
      <groupId>org.yaml</groupId>
      <artifactId>snakeyaml</artifactId>
      <version>2.2</version>
  </dependency>
  ```

使用其他构建工具时，请以对应的方式强制指定相同的版本。

## 启用或停用 Starter

| 属性名                | 缺省值  | 是否必填 |
|--------------------|:-----|:-----|
| elasticjob.enabled | true | 否    |

设为 `false` 时关闭 Starter 的自动配置：不创建注册中心、`elasticjob.jobs` 中的作业、事件追踪配置和作业信息导出服务。
它不会关闭 `@ElasticJobScan`。扫描到的作业仍会注册，并需要 `CoordinatorRegistryCenter` Bean，此时应用需要自行定义该 Bean。

## 注册中心配置

配置前缀：`elasticjob.reg-center`

`type` 指定注册中心类型：`zookeeper`（默认）、`etcd`、`nacos` 或 `memory`。
其余属性因类型而异，各类型的属性与 Spring Boot 配置示例见[注册中心配置](/cn/user-manual/configuration/registry-center)。

可配置属性：

| 属性名        | 是否必填                        |
|-------------|:--------------------------------|
| type        | 否                              |
| server-lists | 是（zookeeper、etcd、nacos）      |
| namespace   | 是                             |

配置格式参考：

**YAML**
```yaml
elasticjob:
  reg-center:
    type: zookeeper
    server-lists: localhost:6181
    namespace: elasticjob-springboot
```

**Properties**
```
elasticjob.reg-center.type=zookeeper
elasticjob.reg-center.server-lists=localhost:6181
elasticjob.reg-center.namespace=elasticjob-springboot
```

## 作业配置

配置前缀：`elasticjob.jobs`

可配置属性：

| 属性名                               | 是否必填 |
|-----------------------------------|:-----|
| elasticJobClass / elasticJobType  | 是    |
| cron                              | 否    |
| timeZone                          | 否    |
| fixed-rate-millis                 | 否    |
| jobBootstrapBeanName              | 否    |
| sharding-total-count              | 是    |
| sharding-item-parameters          | 否    |
| job-parameter                     | 否    |
| monitor-execution                 | 否    |
| failover                          | 否    |
| misfire                           | 否    |
| max-time-diff-seconds             | 否    |
| reconcile-interval-minutes        | 否    |
| job-sharding-strategy-type        | 否    |
| job-executor-thread-pool-size-provider-type | 否 |
| job-error-handler-type            | 否    |
| job-listener-types                | 否    |
| description                       | 否    |
| props                             | 否    |
| disabled                          | 否    |
| overwrite                         | 否    |
| label                             | 否    |
| static-sharding                   | 否    |
| max-wait-millis                   | 否    |
| shutdown-after-last-fire          | 否    |
| execution-timeout-millis          | 否    |
| depends-on                        | 否    |
| dependency-mode                   | 否    |

**elasticJobClass 与 elasticJobType 互斥，每项作业只能有一种类型**

如果配置了 cron 属性则为定时调度作业，Starter 会在应用启动时自动启动；
否则为一次性调度作业，需要通过 jobBootstrapBeanName 指定 OneOffJobBootstrap Bean 的名称，
在触发点注入 OneOffJobBootstrap 的实例并手动调用 execute() 方法。

配置了 fixed-rate-millis 而没有配置 cron 的作业同样会创建为 ScheduleJobBootstrap，不是一次性调度作业。
fixed-rate-millis 与 cron 互斥，其行为详见 [fixedRateMillis](/cn/user-manual/configuration)。

```yaml
elasticjob:
  jobs:
    fixedRateJob:
      elasticJobClass: org.apache.shardingsphere.elasticjob.kernel.example.job.SpringBootSimpleJob
      fixedRateMillis: 90000
      shardingTotalCount: 3
```

**props:**

作业的扩展属性，如数据流作业的 `streaming.process`、脚本作业的 `script.command.line`，
各作业类型支持的属性请参见[作业属性配置](/cn/user-manual/configuration/props)。
这些属性必须配置在 `props` 下，如 `elasticjob.jobs.dataflowJob.props.streaming.process=true`。
`elasticjob.jobs.dataflowJob.streaming-process` 这样的写法不是 Starter 的配置项，会被直接忽略，不会报错。

**overwrite:**

默认为 `false`。
作业启动时，如果注册中心中还没有该作业的配置，会将本地配置保存到注册中心。
此后只要 `overwrite` 为 `false`，作业就使用注册中心中的配置并忽略本地配置，
因此修改 `sharding-total-count`、`sharding-item-parameters`、`cron` 等属性不会生效。
将 `overwrite` 设为 `true` 后，作业每次启动都会将本地配置保存到注册中心，
直接在注册中心中所做的修改（如通过运维平台修改的配置）会在下次启动时被覆盖。

配置格式参考：

**YAML**
```yaml
elasticjob:
  jobs:
    simpleJob:
      elasticJobClass: org.apache.shardingsphere.elasticjob.example.job.SpringBootSimpleJob
      cron: 0/5 * * * * ?
      timeZone: GMT+08:00
      shardingTotalCount: 3
      shardingItemParameters: 0=Beijing,1=Shanghai,2=Guangzhou
    scriptJob:
      elasticJobType: SCRIPT
      cron: 0/10 * * * * ?
      shardingTotalCount: 3
      props:
        script.command.line: "echo SCRIPT Job: "
    manualScriptJob:
      elasticJobType: SCRIPT
      jobBootstrapBeanName: manualScriptJobBean
      shardingTotalCount: 9
      props:
        script.command.line: "echo Manual SCRIPT Job: "
```

**Properties**
```
elasticjob.jobs.simpleJob.elastic-job-class=org.apache.shardingsphere.elasticjob.example.job.SpringBootSimpleJob
elasticjob.jobs.simpleJob.cron=0/5 * * * * ?
elasticjob.jobs.simpleJob.timeZone=GMT+08:00
elasticjob.jobs.simpleJob.sharding-total-count=3
elasticjob.jobs.simpleJob.sharding-item-parameters=0=Beijing,1=Shanghai,2=Guangzhou
elasticjob.jobs.scriptJob.elastic-job-type=SCRIPT
elasticjob.jobs.scriptJob.cron=0/5 * * * * ?
elasticjob.jobs.scriptJob.sharding-total-count=3
elasticjob.jobs.scriptJob.props.script.command.line=echo SCRIPT Job:
elasticjob.jobs.manualScriptJob.elastic-job-type=SCRIPT
elasticjob.jobs.manualScriptJob.job-bootstrap-bean-name=manualScriptJobBean
elasticjob.jobs.manualScriptJob.sharding-total-count=3
elasticjob.jobs.manualScriptJob.props.script.command.line=echo Manual SCRIPT Job:
```

## 事件追踪配置

配置前缀：`elasticjob.tracing`

| 属性名             | 可选值 | 是否必填 | 描述                        |
|-----------------|:----|:-----|:--------------------------|
| type            | RDB | 否    |                           |
| data-source.url |     | 否    | RDB 事件追踪专用数据源的 JDBC URL       |
| data-source.username | | 否   | 该数据源的用户名                   |
| data-source.password | | 否   | 该数据源的密码                    |
| data-source.driver-class-name | | 否 | 驱动类，未配置时根据 URL 推断 |
| includeJobNames |     | 否    | 作业白名单，只有列出的作业记录事件追踪       |
| excludeJobNames |     | 否    | 作业黑名单，除列出的作业外，其他作业都记录事件追踪 |

**includeJobNames 与 excludeJobNames 互斥，事件追踪配置只能有一种属性**

**includeJobNames 与 excludeJobNames 都为空时，默认为所有作业加载事件追踪**

作业名称即 `elasticjob.jobs` 下的 key。

目前仅提供了 RDB 类型的事件追踪数据源实现。
`type` 为 `RDB` 时会自动创建 TracingConfiguration，无须显式创建，数据源按以下顺序取第一个可用的：

1. 应用定义的名为 `tracingDataSource` 的 `DataSource` Bean。
2. 根据 `data-source.*` 创建的数据源，Starter 不会将它注册为 Bean。
3. 名为 `dataSource` 的 `DataSource` Bean。
4. 唯一的 `DataSource` Bean，存在多个时使用 primary 的那一个。

以上都没有时，应用启动失败。

配置格式参考：

**YAML**
```yaml
elasticjob:
  tracing:
    type: RDB
    excludeJobNames: [ job-name-1, job-name-2 ]
```

**Properties**
```
elasticjob.tracing.type=RDB
elasticjob.tracing.excludeJobNames=job-name-1,job-name-2
```

在 properties 文件中，多个作业名称用逗号分隔，不要加方括号。
`elasticjob.tracing.excludeJobNames=[ job-name ]` 会被当作一个名为 `[ job-name ]` 的作业，实际上没有排除任何作业。

作业是否记录事件追踪会随作业配置一起保存到注册中心。
对于已经注册过的作业，修改 `includeJobNames` 或 `excludeJobNames` 后，需要以 `overwrite` 为 `true` 启动一次作业才会生效，
请参见[指定需要追踪的作业](/cn/user-manual/usage/tracing/spring-boot-starter/#指定需要追踪的作业)。

## 作业信息导出配置

配置前缀：`elasticjob.dump`

| 属性名     | 缺省值  | 是否必填 |
|---------|:-----|:-----|
| enabled | true | 否    |
| port    |      | 是    |

Spring Boot 提供了作业信息导出端口快速配置，只需在配置中指定导出所用的端口号即可启用导出功能。
如果没有指定端口号，导出功能不会生效。

配置参考：

**YAML**
```yaml
elasticjob:
  dump:
    port: 9888
```

**Properties**
```
elasticjob.dump.port=9888
```
