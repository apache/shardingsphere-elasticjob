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
`cron` 与 `fixedRateMillis` 都未设置表示一次性作业：

```java
// 定时作业，cron 与 fixedRateMillis 必须设置其一
new ScheduleJobBootstrap(createRegistryCenter(), new MyJob()).schedule();

// 一次性作业，cron 与 fixedRateMillis 都不能设置，否则构造方法抛出 IllegalArgumentException
new OneOffJobBootstrap(createRegistryCenter(), new MyOneOffJob()).execute();
```

常用注解属性与 `JobConfiguration` 一一对应：
`jobName`、`cron`、`timeZone`、`shardingTotalCount`、`shardingItemParameters`、`jobParameter`、
`monitorExecution`、`failover`、`misfire`、`maxTimeDiffSeconds`、`reconcileIntervalMinutes`、
`jobShardingStrategyType`、`jobExecutorThreadPoolSizeProviderType`、`jobErrorHandlerType`、
`jobListenerTypes`、`extraConfigurations`、`description`、`props`、`disabled`、`overwrite`、
`label`、`staticSharding`、`maxWaitMillis`、`executionTimeoutMillis`、`dependsOn`、`dependencyMode`。
其中 `registryCenter` 仅用于 Spring 扫描时选择注册中心 Bean，会被 `JobAnnotationBuilder` 忽略。
注解属性 `shutdownAfterLastFire` 用于在 CRON 表达式最后一次触发后关闭本实例上的作业，详见[作业配置](/cn/user-manual/configuration)。

## 作业启动

ElasticJob 调度器分为定时调度和一次性调度两种类型。
每种调度器启动时均需要注册中心配置、作业对象（或作业类型）以及作业配置这 3 个参数。

不要在删除作业的同时启动同名的作业，ElasticJob 不支持这种操作。

为同一个 JVM 中另一个调度器已在使用的作业名创建调度器（`ScheduleJobBootstrap` 或 `OneOffJobBootstrap`）时，新调度器会取代原来的调度器。
新调度器运行该作业。被取代的调度器随即关闭，它的 `schedule()` 不做任何事，它的 `shutdown()` 也不会影响新调度器。
取代不会停止被取代的调度器正在进行的执行，关闭新调度器时才会停止它。

例外是新调度器的注册中心与被取代的调度器的注册中心数据相互独立，例如另一个命名空间或另一个集群。
此时被取代的调度器会从它的注册中心中移除，以便那里的其他实例接手：

- 正在进行的执行会被中断，其中尚未开始的分片项会被丢弃。
- 忽略中断的作业会继续运行，可能与接手该分片项的实例同时执行。
- 如果没有其他实例使用该注册中心，本轮剩余的部分不会被任何实例执行。

移除在后台进行。旧注册中心无法访问期间，执行会继续，待它可以访问后才被中断。
被应用关闭的注册中心对象无法再被访问，所以在被取代的调度器从中移除之前，请保持旧对象打开。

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

### 固定频率调度

使用 `fixedRateMillis` 代替 `cron`，可按固定的毫秒频率触发作业，适用于 CRON 表达式无法表达的间隔。
作业在自 epoch 起的每个固定频率整数倍时刻触发，因此所有作业实例都在相同的时刻触发。
`fixedRateMillis` 也是 `@ElasticJobConfiguration` 的属性。`ScheduleJobBootstrap` 要求设置 `cron` 或 `fixedRateMillis` 之一，`OneOffJobBootstrap` 要求两者都不设置。
错过触发（misfire）以及短间隔的建议等细节，请参见 [fixedRateMillis](/cn/user-manual/configuration)。

```java
public class JobDemo {
    
    public static void main(String[] args) {
        // 每 90 秒触发一次作业
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myJob", 3).fixedRateMillis(90_000L).build();
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), jobConfig).schedule();
        // 每 500 毫秒触发一次作业，并使用短间隔的建议配置
        JobConfiguration shortIntervalJobConfig = JobConfiguration.newBuilder("myShortIntervalJob", 3).fixedRateMillis(500L).monitorExecution(false).misfire(false).build();
        new ScheduleJobBootstrap(createRegistryCenter(), new MyShortIntervalJob(), shortIntervalJobConfig).schedule();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 创建注册中心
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

使用 `SnapshotService` 在 `9888` 端口监听导出命令。关闭注册中心前，调用 `snapshotService.close()` 停止监听。

```java
import org.apache.shardingsphere.elasticjob.kernel.internal.snapshot.SnapshotService;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;

public class JobMain {

    public static void main(final String[] args) throws InterruptedException {
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration("localhost:2181", "elastic-job-demo"));
        regCenter.init();
        SnapshotService snapshotService = new SnapshotService(regCenter, 9888);
        snapshotService.listen();
        // SnapshotService 的线程是守护线程，监听期间需保持应用运行。
        Thread.currentThread().join();
    }
}
```


## 关闭和删除作业

作业启动器提供两个方法来停止作业。

- `shutdown()` 停止当前进程中的作业。注册中心中的作业配置以及作业的其他实例不受影响。
- `remove()` 关闭该作业的所有实例，然后从注册中心删除该作业的全部数据，包括作业配置。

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

`remove()` 依次执行以下步骤。

1. 在作业的所有服务器上禁用作业，使各个实例不再获取新的分片项。
2. 像 `shutdown()` 一样关闭当前进程中的作业，当前进程中正在运行的分片项会被中断。
3. 等待正在运行的分片项结束，最长等待作业配置中的 `maxWaitMillis`，默认 60 秒，超时后继续执行下一步。
4. 删除作业的实例，使其他实例自行关闭。如果存在其他实例，会再等待约 4 秒让它们完成关闭。
5. 删除作业的全部数据。

只有当 `monitorExecution` 为 `true`（默认值）时，才会等待其他实例的分片项。
`monitorExecution` 为 `false` 时，注册中心无法得知它们是否在运行，因此其他实例可能在分片项仍在运行时就被关闭。
当前进程中的分片项总是会被等待。

作业运行时可以由作业自身调用 `remove()`，调用方所在的分片项不会被等待。
调用时注册中心必须处于打开且可用的状态，否则 `remove()` 会抛出异常，注册中心中可能残留作业数据，作业也可能保持禁用状态；请在注册中心可用后再次调用。
作业删除后，再次调用 `remove()` 不做任何事。
不要同时删除并启动同名的作业，ElasticJob 不支持这种操作。

关闭较慢的实例可能在作业数据被删除后又写入作业数据。极少数情况下，注册中心里会留下少量该作业的节点。
可以调用[运维 API](/cn/user-manual/usage/operation-api/#删除作业设置) 的 `removeJobConfiguration` 清理它们。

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

### 多个错误处理策略

可以通过逗号分隔同时配置多个策略，它们按配置的顺序依次执行；某个策略抛出异常（例如 `THROW`）不会影响后面的策略继续执行。请参考 [这里](/cn/user-manual/configuration/built-in-strategy/error-handler/#多个错误处理策略) 了解更多。

```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  定时调度作业
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // 创建定时作业配置， 先发送邮件和钉钉通知，最后抛出异常
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("EMAIL,DINGTALK,THROW").build();
        // 多个策略的属性配置在一起，与上文的邮件通知策略和钉钉通知策略相同
        setEmailProperties(jobConfig);
        setDingtalkProperties(jobConfig);
        return jobConfig;
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // 配置注册中心
        ...
    }
}
```
