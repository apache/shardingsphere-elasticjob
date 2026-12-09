+++
title = "使用 Java API"
weight = 2
chapter = true
+++

## 作业配置

ElasticJob 采用构建器模式创建作业配置对象。
代码示例如下：

```java
    JobConfiguration jobConfig = JobConfiguration.newBuilder("myJob", 3).cron("0/5 * * * * ?").shardingItemParameters("0=Beijing,1=Shanghai,2=Guangzhou").build();
```

## 使用注解简化作业配置

在作业类上使用 `@ElasticJobConfiguration` 声明作业配置，再通过 `JobAnnotationBuilder` 生成 `JobConfiguration`，
或让 `JobBootstrap` 自动从注解解析配置。

```java
@ElasticJobConfiguration(
        jobName = "myJob",
        cron = "0/5 * * * * ?",
        shardingTotalCount = 3,
        shardingItemParameters = "0=Beijing,1=Shanghai,2=Guangzhou",
        description = "my job")
public class MyJob implements SimpleJob {
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        // do something
    }
}
```

显式生成 `JobConfiguration`：

```java
JobConfiguration jobConfig = JobAnnotationBuilder.generateJobConfiguration(MyJob.class);
new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), jobConfig).schedule();
```

也可以省略 `JobConfiguration` 参数，让 Bootstrap 自动从注解解析。
`cron` 为空表示一次性作业：

```java
// 定时作业，cron 不能为空
new ScheduleJobBootstrap(createRegistryCenter(), new MyJob()).schedule();

// 一次性作业，cron 必须为空
new OneOffJobBootstrap(createRegistryCenter(), new MyOneOffJob()).execute();
```

常用注解属性与 `JobConfiguration` 一一对应：
`jobName`、`cron`、`timeZone`、`shardingTotalCount`、`shardingItemParameters`、`jobParameter`、
`monitorExecution`、`failover`、`misfire`、`maxTimeDiffSeconds`、`reconcileIntervalMinutes`、
`jobShardingStrategyType`、`jobExecutorThreadPoolSizeProviderType`、`jobErrorHandlerType`、
`jobListenerTypes`、`extraConfigurations`、`description`、`props`、`disabled`、`overwrite`、
`label`、`staticSharding`、`maxWaitMillis`。
其中 `registryCenter` 仅用于 Spring 扫描时选择注册中心 Bean，会被 `JobAnnotationBuilder` 忽略。
注解属性 `shutdownAfterLastFire` 用于在 CRON 表达式最后一次触发后关闭本实例上的作业，详见[作业配置](/cn/user-manual/configuration)。

## 作业启动

ElasticJob 调度器分为定时调度和一次性调度两种类型。
每种调度器启动时均需要注册中心配置、作业对象（或作业类型）以及作业配置这 3 个参数。

### 定时调度

```java
public class JobDemo {
    
    public static void main(String[] args) {
        // 调度基于 class 类型的作业
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createJobConfiguration()).schedule();
        // 调度基于 type 类型的作业
        new ScheduleJobBootstrap(createRegistryCenter(), "MY_TYPE", createJobConfiguration()).schedule();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration("zk_host:2181", "elastic-job-demo"));
        regCenter.init();
        return regCenter;
    }
    
    private static JobConfiguration createJobConfiguration() {
        // 创建作业配置
        ...
    }
}
```

### 一次性调度

```java
public class JobDemo {
    
    public static void main(String[] args) {
        OneOffJobBootstrap jobBootstrap = new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createJobConfiguration());
        // 可多次调用一次性调度
        jobBootstrap.execute();
        jobBootstrap.execute();
        jobBootstrap.execute();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration("zk_host:2181", "elastic-job-demo"));
        regCenter.init();
        return regCenter;
    }
    
    private static JobConfiguration createJobConfiguration() {
        // 创建作业配置
        ...
    }
}
```

## 作业关闭

调用作业启动器的 `shutdown()` 可以关闭当前进程中的作业。
它会停止调度器，中断正在执行的作业，并从注册中心移除当前进程的作业实例，如果该实例是主节点，同时移除主节点。
作业配置仍保留在注册中心，作业的其他实例不受影响。
对已经关闭的作业启动器再次调用 `shutdown()` 不会产生任何效果。

请先关闭作业启动器，再关闭注册中心，因为作业启动器在关闭过程中需要使用注册中心。

```java
public class JobDemo {
    
    public static void main(String[] args) {
        CoordinatorRegistryCenter regCenter = createRegistryCenter();
        ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(regCenter, new MyJob(), createJobConfiguration());
        jobBootstrap.schedule();
        // 应用停止时，先关闭作业，再关闭注册中心
        jobBootstrap.shutdown();
        regCenter.close();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 创建注册中心
        ...
    }
    
    private static JobConfiguration createJobConfiguration() {
        // 创建作业配置
        ...
    }
}
```

JVM 的关闭钩子是并发执行的。如果由应用自己的关闭钩子来停止作业，请在同一个钩子中依次关闭作业启动器和注册中心。
ElasticJob 还会为每个作业注册一个 JVM 关闭钩子，在 JVM 退出时停止该作业。作业被关闭后，这个钩子会被移除。

如果作业由 Spring 管理，Spring 容器关闭时会自动关闭作业，请参见[使用 Spring 命名空间](/cn/user-manual/usage/job-api/spring-namespace/#作业关闭)。

## 配置作业导出端口

使用 ElasticJob 过程中可能会碰到一些分布式问题，导致作业运行不稳定。

由于无法在生产环境调试，通过 dump 命令可以把作业内部相关信息导出，方便开发者调试分析；

导出命令的使用请参见[运维指南](/cn/user-manual/operation/dump)。

以下示例用于展示如何通过 SnapshotService 开启用于导出命令的监听端口。

```java
public class JobMain {
    
    public static void main(final String[] args) {
        SnapshotService snapshotService = new SnapshotService(regCenter, 9888).listen();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 创建注册中心
    }
}
```


## 关闭和删除作业

作业启动器提供两个方法来停止作业。

- `shutdown()` 停止当前进程中的作业。注册中心中的作业配置以及作业的其他实例不受影响。
- `remove()` 先关闭当前进程中的作业，再从注册中心删除该作业的全部数据，包括作业配置。作业的其他实例会因为自己的作业实例被删除而自行关闭。

```java
public class JobDemo {
    
    public static void main(String[] args) {
        ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createJobConfiguration());
        jobBootstrap.schedule();
        // 停止当前进程中的作业，作业仍保留在注册中心
        jobBootstrap.shutdown();
        // 或者停止作业，并将它从注册中心删除
        jobBootstrap.remove();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 创建注册中心
        ...
    }
    
    private static JobConfiguration createJobConfiguration() {
        // 创建作业配置
        ...
    }
}
```

`remove()` 相当于先关闭作业，再通过[运维 API](/cn/user-manual/usage/operation-api/#删除作业设置) 的 `removeJobConfiguration` 删除作业数据，区别是它会先删除作业的实例，并等待正在运行的分片项结束。
最长等待作业配置中的 `maxWaitMillis`，默认 60 秒，超时后仍会删除数据。

作业的其他实例会延迟关闭，因此关闭较慢的实例可能在作业数据被删除后又写入作业数据。极端情况下，注册中心里会留下少量该作业的节点。
可以再次调用运维 API 的 `removeJobConfiguration` 清理它们。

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
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  定时调度作业
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // 一次性调度作业
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // 创建定时作业配置， 并且使用记录日志策略
        return JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("LOG").build();
    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // 创建一次性作业配置， 并且使用记录日志策略
        return JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("LOG").build();
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 配置注册中心
        ...
    }
}
```

### 抛出异常策略
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  定时调度作业
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // 一次性调度作业
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // 创建定时作业配置， 并且使用抛出异常策略
        return JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("THROW").build();
    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // 创建一次性作业配置， 并且使用抛出异常策略
        return JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("THROW").build();
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 配置注册中心
        ...
    }
}
```


### 忽略异常策略
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  定时调度作业
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // 一次性调度作业
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // 创建定时作业配置， 并且使用忽略异常策略
        return JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("IGNORE").build();
    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // 创建一次性作业配置， 并且使用忽略异常策略
        return JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("IGNORE").build();
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 配置注册中心
        ...
    }
}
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
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  定时调度作业
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // 一次性调度作业
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // 创建定时作业配置， 并且使用邮件通知策略
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("EMAIL").build();
        setEmailProperties(jobConfig);
        return jobConfig;

    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // 创建一次性作业配置， 并且使用邮件通知策略
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("EMAIL").build();
        setEmailProperties(jobConfig);
        return jobConfig;
    }

    private static void setEmailProperties(final JobConfiguration jobConfig) {
        // 设置邮件的配置
        jobConfig.getProps().setProperty(EmailPropertiesConstants.HOST, "host");
        jobConfig.getProps().setProperty(EmailPropertiesConstants.PORT, "465");
        jobConfig.getProps().setProperty(EmailPropertiesConstants.USERNAME, "username");
        jobConfig.getProps().setProperty(EmailPropertiesConstants.PASSWORD, "password");
        jobConfig.getProps().setProperty(EmailPropertiesConstants.FROM, "from@xxx.xx");
        jobConfig.getProps().setProperty(EmailPropertiesConstants.TO, "to1@xxx.xx,to1@xxx.xx");
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 配置注册中心
        ...
    }
}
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
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  定时调度作业
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // 一次性调度作业
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // 创建定时作业配置， 并且使用企业微信通知策略
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("WECHAT").build();
        setWechatProperties(jobConfig);
        return jobConfig;

    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // 创建一次性作业配置， 并且使用企业微信通知策略
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("WECHAT").build();
        setWechatProperties(jobConfig);
        return jobConfig;
    }

    private static void setWechatProperties(final JobConfiguration jobConfig) {
        // 设置企业微信的配置
        jobConfig.getProps().setProperty(WechatPropertiesConstants.WEBHOOK, "you_webhook");
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 配置注册中心
        ...
    }
}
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
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  定时调度作业
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // 一次性调度作业
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // 创建定时作业配置， 并且使用企业微信通知策略
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("DINGTALK").build();
        setDingtalkProperties(jobConfig);
        return jobConfig;

    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // 创建一次性作业配置， 并且使用钉钉通知策略
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("DINGTALK").build();
        setDingtalkProperties(jobConfig);
        return jobConfig;
    }

    private static void setDingtalkProperties(final JobConfiguration jobConfig) {
        // 设置钉钉的配置
        jobConfig.getProps().setProperty(DingtalkPropertiesConstants.WEBHOOK, "you_webhook");
        jobConfig.getProps().setProperty(DingtalkPropertiesConstants.KEYWORD, "you_keyword");
        jobConfig.getProps().setProperty(DingtalkPropertiesConstants.SECRET, "you_secret");
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 配置注册中心
        ...
    }
}
```