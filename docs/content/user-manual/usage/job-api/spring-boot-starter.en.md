+++
title = "Use Spring Boot Starter"
weight = 3
chapter = true
+++

ElasticJob provides a customized Spring Boot Starter, which can be used in conjunction with Spring Boot.
Developers are free from configuring CoordinatorRegistryCenter, JobBootstrap by using ElasticJob Spring Boot Starter.
What developers need to solve distributed scheduling problem are job implementations with a little configuration.

The following content is demonstrated through Spring Boot 3. The same content applies to Spring Boot 2.7 and 4.0,
see [Spring Boot Compatibility](/en/user-manual/configuration/spring-boot-starter/#spring-boot-compatibility).
A Spring Boot 2.7 application needs SLF4J 1.7 and SnakeYAML 2, see [SLF4J and Spring Boot 2](/en/user-manual/configuration/spring-boot-starter/#slf4j-and-spring-boot-2)
and [SnakeYAML and Spring Boot 2](/en/user-manual/configuration/spring-boot-starter/#snakeyaml-and-spring-boot-2).

## Job configuration

### Implements ElasticJob

Job implementation is similar to other usage of ElasticJob. 
The difference is that jobs will be registered into the Spring IoC container.

**Thread-Safety Issue**

Bean is singleton by default. 
Consider setting Bean Scope to `prototype` if the instance of ElasticJob would be used by more than a JobBootstrap.

```java
@Component
public class SpringBootDataflowJob implements DataflowJob<Foo> {
    
    @Override
    public List<Foo> fetchData(final ShardingContext shardingContext) {
        // fetch data
    }
    
    @Override
    public void processData(final ShardingContext shardingContext, final List<Foo> data) {
        // process data
    }
}
```

### Configure CoordinateRegistryCenter and Jobs

Configure the Zookeeper which will be used by ElasticJob via configuration files.

`elasticjob.jobs` is a Map. Using key as job name. Specific job type and configuration in value.
The Starter will create instances of `OneOffJobBootstrap` or `ScheduleJobBootstrap` and register them into the Spring IoC container automatically. 

Configuration reference:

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

Properties of a job type, such as `streaming.process` of dataflow jobs and `script.command.line` of script jobs, go under `props`.
See [Job Properties](/en/user-manual/configuration/props) for the properties of each job type.
In a properties file, the streaming setting above is written as:

```
elasticjob.jobs.dataflowJob.props.streaming.process=true
```

Do not write it as `elasticjob.jobs.dataflowJob.streaming-process=true`.
That key is not a property of the Starter, so it is ignored without any error and the job runs without streaming.

To trigger a job at a fixed rate in milliseconds instead of a CRON expression, configure `fixedRateMillis` instead of `cron`.
They are mutually exclusive, see [fixedRateMillis](/en/user-manual/configuration) for its behavior.

```yaml
elasticjob:
  jobs:
    fixedRateJob:
      elasticJobClass: org.apache.shardingsphere.elasticjob.example.job.SpringBootSimpleJob
      fixedRateMillis: 90000
      shardingTotalCount: 3
```

### Configure jobs with annotation

As an alternative to `elasticjob.jobs` properties, declare job configuration with `@ElasticJobConfiguration`
and enable scanning with `@ElasticJobScan`. The scanner creates `ScheduleJobBootstrap` (when `cron` is set)
or `OneOffJobBootstrap` (when `cron` is empty) automatically.

```java
@ElasticJobConfiguration(
        jobName = "annotationSimpleJobSchedule",
        cron = "0/5 * * * * ?",
        shardingTotalCount = 3,
        shardingItemParameters = "0=Beijing,1=Shanghai,2=Guangzhou")
public class AnnotationSimpleJob implements SimpleJob {
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        // do something
    }
}
```

Enable scanning. Both `value` and `basePackages` accept base packages to scan:

```java
@Configuration
@ElasticJobScan(basePackages = "org.example.job")
public class ElasticJobConfig {
}
```

Notes:

- Put `@ElasticJobConfiguration` on the job class or one of its superclasses. The scanner ignores a class which only has a custom annotation that is itself annotated with `@ElasticJobConfiguration`.
- Do not annotate the job class with `@Component`. `@ElasticJobScan` registers the job bean (`annotationSimpleJob` here) automatically.
  If the job bean is already registered via ordinary component scanning, the scanner reuses it and still registers its bootstrap.
- The bootstrap bean name defaults to the `jobName`, which must differ from the scanned job bean name. A non-empty `cron` creates a `ScheduleJobBootstrap`
  which is scheduled automatically on startup; an empty `cron` creates a `OneOffJobBootstrap` which must be triggered manually.
- The `String` attributes of `@ElasticJobConfiguration`, except `jobName` and `registryCenter`, resolve `${...}` placeholders
  from the Spring environment, in the same way as `@Scheduled`.
  These attributes are `cron`, `timeZone`, `shardingItemParameters`, `jobParameter`, `jobShardingStrategyType`,
  `jobExecutorThreadPoolSizeProviderType`, `jobErrorHandlerType`, `jobListenerTypes`, `description`, `label`, `dependsOn`
  and the `value` of each `@ElasticJobProp`.
  A placeholder which cannot be resolved fails the startup of the application.
  `cron = "${job.cron:}"` with no property creates a `OneOffJobBootstrap`, as an empty `cron` does.
  The scanner chooses between `ScheduleJobBootstrap` and `OneOffJobBootstrap` with the `Environment` at scan time,
  before a placeholder configurer adds properties.
  A literal `${...}` in one of these attributes is resolved as well, so escape it if it is meant as text.
- A non-zero `fixedRateMillis` creates a `ScheduleJobBootstrap` as well. `cron` and `fixedRateMillis` are mutually exclusive.
- `registryCenter` optionally specifies the `CoordinatorRegistryCenter` bean name. When empty, the single
  `CoordinatorRegistryCenter` bean in the context is injected by type.
  With several `CoordinatorRegistryCenter` beans, set `registryCenter` on every scanned job. The jobs of `elasticjob.jobs` cannot name a registry center,
  so they need one of the beans to be `@Primary`.
- Job configuration is resolved at runtime from the annotation (with superclass fallback for CGLIB proxies). Only bean references are registered so bean definitions stay Spring AOT friendly, and the annotation types are covered by GraalVM reachability metadata for native images.
- Annotation attributes cover `timeZone`, `jobParameter`, `monitorExecution`, `failover`, `misfire`,
  `maxTimeDiffSeconds`, `reconcileIntervalMinutes`, `jobShardingStrategyType`,
  `jobExecutorThreadPoolSizeProviderType`, `jobErrorHandlerType`, `jobListenerTypes`,
  `extraConfigurations`, `description`, `props`, `disabled`, `overwrite`, `label`, `staticSharding`, `maxWaitMillis`, `executionTimeoutMillis`, `dependsOn`, `dependencyMode`.
- The attribute `shutdownAfterLastFire` shuts the job down on the local instance after its CRON expression has fired for the last time, see [Job Configuration](/en/user-manual/configuration).
- Annotation jobs record trace events too when the container has a `TracingConfiguration` bean, for example after setting `elasticjob.tracing.type` to `RDB`.
  `elasticjob.tracing.includeJobNames` and `elasticjob.tracing.excludeJobNames` match the `jobName` of the annotation.
  See [Tracing](/en/user-manual/usage/tracing/spring-boot-starter/#annotation-jobs).
  Other extra configurations that need Spring beans can be added to annotation jobs by declaring `JobConfigurationCustomizer` beans,
  which are applied to every scanned job in the order of `@Order`.

## Job Start

### Schedule Job

Just start Spring Boot Starter directly. The schedule jobs will startup when the Spring Boot Application is started.

### One-off Job

When to execute OneOffJob is up to you. 
Developers can inject the `OneOffJobBootstrap` bean into where they plan to invoke.
Trigger the job by invoking `execute()` method manually.

Users should not use annotations such as `jakarta.annotation.Resource` which partially violate Spring Boot best practices to inject Spring beans that define one-time tasks.

The bean name of `OneOffJobBootstrap` is specified by property "jobBootstrapBeanName",
Please refer to [Spring Boot Starter Configuration](/en/user-manual/configuration/spring-boot-starter).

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
    // Injection via "@Autowired"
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

## Configuration error handler strategy

In the process of using ElasticJob, when the job is abnormal, the following error handling strategies can be used.

| *Error handler strategy name*           | *Description*                                               | *Built-in* | *Default* | *Extra config* |
|-----------------------------------------|-------------------------------------------------------------|------------|-----------|----------------|
| Log Strategy                            | Log error and do not interrupt job                          | Yes        | Yes       |                |
| Throw Strategy                          | Throw system exception and interrupt job                    | Yes        |           |                |
| Ignore Strategy                         | Ignore exception and do not interrupt job                   | Yes        |           |                |
| Email Notification Strategy             | Send email message notification and do not interrupt job    |            |           | Yes            |
| Wechat Enterprise Notification Strategy | Send wechat message notification and do not interrupt job   |            |           | Yes            |
| Dingtalk Notification Strategy          | Send dingtalk message notification and do not interrupt job |            |           | Yes            |

### Log Strategy
```yaml
elasticjob:
  regCenter:
    ...
  jobs:
    myJob:
      ...
      jobErrorHandlerType: LOG
```

### Throw Strategy
```yaml
elasticjob:
  regCenter:
    ...
  jobs:
    myJob:
      ...
      jobErrorHandlerType: THROW
```

### Ignore Strategy
```yaml
elasticjob:
  regCenter:
    ...
  jobs:
    myJob:
      ...
      jobErrorHandlerType: IGNORE
```

### Email Notification Strategy

Please refer to [here](/en/user-manual/configuration/built-in-strategy/error-handler/#email-notification-strategy) for more details.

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

### Wechat Enterprise Notification Strategy

Please refer to [here](/en/user-manual/configuration/built-in-strategy/error-handler/#wechat-enterprise-notification-strategy) for more details.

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

### Dingtalk Notification Strategy

Please refer to [here](/en/user-manual/configuration/built-in-strategy/error-handler/#dingtalk-notification-strategy) for more details.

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

### Multiple Error Handler Strategies

Multiple strategies can be configured for one job by separating the types with commas. They are invoked one by one in the declared order, and a strategy that throws an exception, such as `THROW`, does not prevent the following strategies from being invoked. Please refer to [here](/en/user-manual/configuration/built-in-strategy/error-handler/#multiple-error-handler-strategies) for more details.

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
