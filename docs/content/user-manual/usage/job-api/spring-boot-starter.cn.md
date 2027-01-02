+++
title = "使用 Spring Boot Starter"
weight = 3
chapter = true
+++

ElasticJob 提供自定义的 Spring Boot Starter，可以与 Spring Boot 配合使用。
基于 ElasticJob Spring Boot Starter 使用 ElasticJob ，用户无需手动创建 CoordinatorRegistryCenter、JobBootstrap 等实例，
只需实现核心作业逻辑并辅以少量配置，即可利用轻量、无中心化的 ElasticJob 解决分布式调度问题。

以下内容以 Spring Boot 3 作为演示，同样适用于 Spring Boot 2.7 和 4.0，
参见 [Spring Boot 兼容性](/cn/user-manual/configuration/spring-boot-starter/)。
Spring Boot 2.7 应用需要使用 SLF4J 1.7 和 SnakeYAML 2，参见 [SLF4J 与 Spring Boot 2](/cn/user-manual/configuration/spring-boot-starter/#slf4j-与-spring-boot-2)
和 [SnakeYAML 与 Spring Boot 2](/cn/user-manual/configuration/spring-boot-starter/#snakeyaml-与-spring-boot-2)。

## 作业配置

### 实现作业逻辑

作业逻辑实现与 ElasticJob 的其他使用方式并没有较大的区别，只需将当前作业注册为 Spring 容器中的 bean。

**线程安全问题**

Bean 默认是单例的，如果该作业实现会在同一个进程内被创建出多个 `JobBootstrap` 的实例，
可以考虑设置 Scope 为 `prototype`。

```java
@Component
public class SpringBootDataflowJob implements DataflowJob<Foo> {
    
    @Override
    public List<Foo> fetchData(final ShardingContext shardingContext) {
        // 获取数据
    }
    
    @Override
    public void processData(final ShardingContext shardingContext, final List<Foo> data) {
        // 处理数据
    }
}
```

### 配置协调服务与作业

在配置文件中指定 ElasticJob 所使用的 Zookeeper。配置前缀为 `elasticjob.reg-center`。

`elasticjob.jobs` 是一个 Map，key 为作业名称，value 为作业类型与配置。
Starter 会根据该配置自动创建 `OneOffJobBootstrap` 或 `ScheduleJobBootstrap` 的实例并注册到 Spring 容器中。

配置参考：

```yaml
elasticjob:
  regCenter:
    serverLists: localhost:6181
    namespace: elasticjob-springboot
  jobs:
    dataflowJob:
      elasticJobClass: org.apache.shardingsphere.elasticjob.example.job.SpringBootDataflowJob
      cron: 0/5 * * * * ?
      shardingTotalCount: 3
      shardingItemParameters: 0=Beijing,1=Shanghai,2=Guangzhou
      props:
        streaming.process: true
    scriptJob:
      elasticJobType: SCRIPT
      cron: 0/10 * * * * ?
      shardingTotalCount: 3
      props:
        script.command.line: "echo SCRIPT Job: "
```

数据流作业的 `streaming.process`、脚本作业的 `script.command.line` 等作业类型相关的属性需要配置在 `props` 下，
各作业类型支持的属性请参见[作业属性配置](/cn/user-manual/configuration/props)。
上面的流式处理配置在 properties 文件中的写法为：

```
elasticjob.jobs.dataflowJob.props.streaming.process=true
```

不要写成 `elasticjob.jobs.dataflowJob.streaming-process=true`。
这不是 Starter 的配置项，会被直接忽略且不会报错，作业仍以非流式方式执行。

如果需要按固定的毫秒频率而不是 CRON 表达式触发作业，请配置 `fixedRateMillis` 代替 `cron`。
两者互斥，其行为详见 [fixedRateMillis](/cn/user-manual/configuration)。

```yaml
elasticjob:
  jobs:
    fixedRateJob:
      elasticJobClass: org.apache.shardingsphere.elasticjob.example.job.SpringBootSimpleJob
      fixedRateMillis: 90000
      shardingTotalCount: 3
```

### 使用注解配置作业

除了 `elasticjob.jobs` 配置，还可以用 `@ElasticJobConfiguration` 声明作业配置，
并用 `@ElasticJobScan` 开启扫描。扫描器会根据 `cron` 是否为空自动创建
`ScheduleJobBootstrap`（`cron` 非空）或 `OneOffJobBootstrap`（`cron` 为空）。

```java
@ElasticJobConfiguration(
        jobName = "annotationSimpleJobSchedule",
        cron = "0/5 * * * * ?",
        shardingTotalCount = 3,
        shardingItemParameters = "0=Beijing,1=Shanghai,2=Guangzhou")
public class AnnotationSimpleJob implements SimpleJob {
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        // 处理作业
    }
}
```

开启扫描，`value` 与 `basePackages` 均可指定待扫描的包：

```java
@Configuration
@ElasticJobScan(basePackages = "org.example.job")
public class ElasticJobConfig {
}
```

说明：

- `@ElasticJobConfiguration` 需要标注在作业类或其父类上。如果类上只有一个自定义注解，而该自定义注解标注了 `@ElasticJobConfiguration`，扫描器会忽略这个类。
- 不要在作业类上再加 `@Component`，`@ElasticJobScan` 会自动注册作业 Bean（本例为 `annotationSimpleJob`）。
  即使作业 Bean 已经通过普通组件扫描提前注册，扫描器也会复用它并注册对应的 Bootstrap。
- Bootstrap Bean 名称默认为 `jobName`，且必须与被扫描的作业 Bean 名称不同。`cron` 非空时创建 `ScheduleJobBootstrap`，
  应用启动后自动调度；`cron` 为空时创建 `OneOffJobBootstrap`，需要手动触发。
- `@ElasticJobConfiguration` 中除 `jobName` 和 `registryCenter` 以外的 `String` 属性，会像 `@Scheduled` 一样解析 Spring 环境中的 `${...}` 占位符。
  这些属性包括 `cron`、`timeZone`、`shardingItemParameters`、`jobParameter`、`jobShardingStrategyType`、
  `jobExecutorThreadPoolSizeProviderType`、`jobErrorHandlerType`、`jobListenerTypes`、`description`、`label`、`dependsOn`，
  以及每个 `@ElasticJobProp` 的 `value`。
  无法解析的占位符会导致应用启动失败。
  `cron = "${job.cron:}"` 在没有对应属性时会创建 `OneOffJobBootstrap`，与 `cron` 为空时相同。
  扫描器在扫描时通过 `Environment` 决定创建 `ScheduleJobBootstrap` 还是 `OneOffJobBootstrap`，
  此时占位符配置器尚未添加属性。
  这些属性中如果写了字面量 `${...}`，它也会被解析；如果它本意是普通文本，需要转义。
- `fixedRateMillis` 非零时同样创建 `ScheduleJobBootstrap`。`cron` 与 `fixedRateMillis` 互斥。
- `registryCenter` 可选，用于指定 `CoordinatorRegistryCenter` Bean 名称。
  为空时按类型注入容器中唯一的 `CoordinatorRegistryCenter`。
  存在多个 `CoordinatorRegistryCenter` Bean 时，需要为每个扫描到的作业设置 `registryCenter`。`elasticjob.jobs` 中的作业无法指定注册中心，
  需要将其中一个 Bean 标记为 `@Primary`。
- 作业配置在运行时从注解解析（CGLIB 代理走超类回退）。Bean 定义中仅注册 Bean 引用以保持 Spring AOT 友好，注解类型由 GraalVM 可达性元数据覆盖，原生镜像下仍可工作。
- 注解属性覆盖 `timeZone`、`jobParameter`、`monitorExecution`、`failover`、`misfire`、
  `maxTimeDiffSeconds`、`reconcileIntervalMinutes`、`jobShardingStrategyType`、
  `jobExecutorThreadPoolSizeProviderType`、`jobErrorHandlerType`、`jobListenerTypes`、
  `extraConfigurations`、`description`、`props`、`disabled`、`overwrite`、`label`、`staticSharding`、`maxWaitMillis`、`executionTimeoutMillis`、`dependsOn`、`dependencyMode`。
- 注解属性 `shutdownAfterLastFire` 用于在 CRON 表达式最后一次触发后关闭本实例上的作业，详见[作业配置](/cn/user-manual/configuration)。
- 容器中存在 `TracingConfiguration` Bean 时（例如将 `elasticjob.tracing.type` 设为 `RDB`），注解作业同样会记录事件追踪，
  `elasticjob.tracing.includeJobNames` 和 `elasticjob.tracing.excludeJobNames` 匹配的是注解中的 `jobName`，
  详见[事件追踪](/cn/user-manual/usage/tracing/spring-boot-starter/#注解作业)。
  其他需要 Spring Bean 的额外配置，可以通过声明 `JobConfigurationCustomizer` Bean 添加到注解作业，
  它们会按 `@Order` 的顺序作用于每个被扫描到的作业。

## 作业启动

### 定时调度

定时调度作业在 Spring Boot 应用程序启动完成后会自动启动，无需其他额外操作。

### 一次性调度

一次性调度的作业的执行权在开发者手中，开发者可以在需要调用作业的位置注入 `OneOffJobBootstrap`，
通过 `execute()` 方法执行作业。

用户不应该使用 `jakarta.annotation.Resource` 等部分违反 Spring Boot 最佳实践的注解来注入定义的一次性任务的 Spring Bean。

`OneOffJobBootstrap` bean 的名称通过属性 jobBootstrapBeanName 配置，注入时需要指定依赖的 bean 名称。
具体配置请参考[配置文档](/cn/user-manual/configuration/spring-boot-starter)。

```yaml
elasticjob:
  jobs:
    myOneOffJob:
      elasticJobType: SCRIPT
      jobBootstrapBeanName: myOneOffJobBean
      shardingTotalCount: 9
      props:
        script.command.line: "echo Manual SCRIPT Job: "
```

```java
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

@RestController
public class OneOffJobController {
    // 通过 "@Autowired" 注入
    @Autowired
    @Qualifier("myOneOffJobBean")
    private ObjectProvider<OneOffJobBootstrap> myOneOffJobProvider;

    @GetMapping("/execute2")
    public String executeOneOffJob2() {
        OneOffJobBootstrap myOneOffJob = myOneOffJobProvider.getIfAvailable();
        Objects.requireNonNull(myOneOffJob);
        myOneOffJob.execute();
        return "{\"msg\":\"OK\"}";
    }
}
```


## 配置错误处理策略

使用 ElasticJob 过程中当作业发生异常后，可采用以下错误处理策略。

| *错误处理策略名称* | *说明*                | *是否内置* | *是否默认* | *是否需要额外配置* |
|------------|---------------------|--------|--------|------------|
| 记录日志策略     | 记录作业异常日志，但不中断作业执行   | 是      | 是      |            |
| 抛出异常策略     | 抛出系统异常并中断作业执行       | 是      |        |            |
| 忽略异常策略     | 忽略系统异常且不中断作业执行      | 是      |        |            |
| 邮件通知策略     | 发送邮件消息通知，但不中断作业执行   |        |        | 是          |
| 企业微信通知策略   | 发送企业微信消息通知，但不中断作业执行 |        |        | 是          |
| 钉钉通知策略     | 发送钉钉消息通知，但不中断作业执行   |        |        | 是          |

### 记录日志策略
```yaml
elasticjob:
  regCenter:
    ...
  jobs:
    myJob:
      ...
      jobErrorHandlerType: LOG
```

### 抛出异常策略
```yaml
elasticjob:
  regCenter:
    ...
  jobs:
    myJob:
      ...
      jobErrorHandlerType: THROW
```


### 忽略异常策略
```yaml
elasticjob:
  regCenter:
    ...
  jobs:
    myJob:
      ...
      jobErrorHandlerType: IGNORE
```

### 邮件通知策略

请参考 [这里](/cn/user-manual/configuration/built-in-strategy/error-handler/#邮件通知策略) 了解更多。

Maven POM:
```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-error-handler-email</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```
```yaml
elasticjob:
  regCenter:
    ...
  jobs:
    myJob:
      ...
      jobErrorHandlerType: EMAIL
      props:
        email:
          host: host
          port: 465
          username: username
          password: password
          useSsl: true
          subject: ElasticJob error message
          from: from@xxx.xx
          to: to1@xxx.xx,to2@xxx.xx
          cc: cc@xxx.xx
          bcc: bcc@xxx.xx
          debug: false
```

### 企业微信通知策略

请参考 [这里](/cn/user-manual/configuration/built-in-strategy/error-handler/#企业微信通知策略) 了解更多。

Maven POM:
```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-error-handler-wechat</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```
```yaml
elasticjob:
  regCenter:
    ...
  jobs:
    myJob:
      ...
      jobErrorHandlerType: WECHAT
      props:
        wechat:
          webhook: you_webhook
          connectTimeoutMilliseconds: 3000
          readTimeoutMilliseconds: 5000
```


### 钉钉通知策略

请参考 [这里](/cn/user-manual/configuration/built-in-strategy/error-handler/#钉钉通知策略) 了解更多。

Maven POM:
```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-error-handler-dingtalk</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```
```yaml
elasticjob:
  regCenter:
    ...
  jobs:
    myJob:
      ...
      jobErrorHandlerType: DINGTALK
      props:
        dingtalk:
          webhook: you_webhook
          keyword: you_keyword
          secret: you_secret
          connectTimeoutMilliseconds: 3000
          readTimeoutMilliseconds: 5000
```

### 多个错误处理策略

可以通过逗号分隔同时配置多个策略，它们按配置的顺序依次执行；某个策略抛出异常（例如 `THROW`）不会影响后面的策略继续执行。请参考 [这里](/cn/user-manual/configuration/built-in-strategy/error-handler/#多个错误处理策略) 了解更多。

```yaml
elasticjob:
  regCenter:
    # ...
  jobs:
    myJob:
      # ...
      jobErrorHandlerType: EMAIL,DINGTALK,THROW
      props:
        email:
          host: host
          port: 465
          username: username
          password: password
          from: from@xxx.xx
          to: to1@xxx.xx,to2@xxx.xx
        dingtalk:
          webhook: you_webhook
```
