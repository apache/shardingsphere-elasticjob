+++
title = "Use Java API"
weight = 2
chapter = true
+++

## Job configuration

ElasticJob uses the builder mode to create job configuration objects.
The code example is as follows:

```java
    JobConfiguration jobConfig = JobConfiguration.newBuilder("myJob", 3).cron("0/5 * * * * ?").shardingItemParameters("0=Beijing,1=Shanghai,2=Guangzhou").build();
```

## Use annotation to simplify job configuration

Declare job configuration with `@ElasticJobConfiguration` on the job class, then build the `JobConfiguration` via `JobAnnotationBuilder`
or let the `JobBootstrap` resolve it from the annotation automatically.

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

Generate `JobConfiguration` explicitly:

```java
JobConfiguration jobConfig = JobAnnotationBuilder.generateJobConfiguration(MyJob.class);
new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), jobConfig).schedule();
```

Or omit the `JobConfiguration` parameter and let the bootstrap resolve it from the annotation.
A job with neither `cron` nor `fixedRateMillis` is a one-off job:

```java
// Schedule job, cron or fixedRateMillis must be set
new ScheduleJobBootstrap(createRegistryCenter(), new MyJob()).schedule();

// One-off job, neither cron nor fixedRateMillis may be set, otherwise the constructor throws IllegalArgumentException
new OneOffJobBootstrap(createRegistryCenter(), new MyOneOffJob()).execute();
```

Common annotation attributes map one-to-one to `JobConfiguration`:
`jobName`, `cron`, `timeZone`, `shardingTotalCount`, `shardingItemParameters`, `jobParameter`,
`monitorExecution`, `failover`, `misfire`, `maxTimeDiffSeconds`, `reconcileIntervalMinutes`,
`jobShardingStrategyType`, `jobExecutorThreadPoolSizeProviderType`, `jobErrorHandlerType`,
`jobListenerTypes`, `extraConfigurations`, `description`, `props`, `disabled`, `overwrite`,
`label`, `staticSharding`, `maxWaitMillis`, `executionTimeoutMillis`, `dependsOn`, `dependencyMode`.
`registryCenter` is only used by Spring scanning to select the registry center bean and is ignored by `JobAnnotationBuilder`.
The attribute `shutdownAfterLastFire` shuts the job down on the local instance after its CRON expression has fired for the last time, see [Job Configuration](/en/user-manual/configuration).

## Job start

ElasticJob scheduler is divided into two types: timed scheduling and one-time scheduling.
Each scheduler needs three parameters: registry configuration, job object (or job type), and job configuration when it starts.

Do not remove and set up a job with the same name at the same time. ElasticJob does not support this.

Creating a scheduler (`ScheduleJobBootstrap` or `OneOffJobBootstrap`) for a job name which another scheduler of the same JVM uses replaces that scheduler.
The new scheduler runs the job. The replaced one is shut down, so its `schedule()` does nothing, and its `shutdown()` leaves the new scheduler running.
An execution which the replaced scheduler has in progress is not stopped by the replacement. Shutting down the new scheduler stops it.

The exception is a new scheduler whose registry center keeps its data apart from the one of the replaced scheduler, such as another namespace or another ensemble.
Then the replaced scheduler is removed from its registry center, so that the instances there can take over:

- The execution in progress is interrupted, and the sharding items of it which have not started yet are dropped.
- A job which ignores the interruption goes on, and may run at the same time as the instance which takes the sharding item over.
- If no other instance uses that registry center, the rest of the execution is not run by anyone.

The removal happens in the background. While the old registry center cannot be reached, the execution goes on, and it is interrupted once the registry center can be reached again.
A registry center object which the application has closed cannot be reached any more, so keep the old one open until the replaced scheduler has been removed from it.

### Timed scheduling

```java
public class JobDemo {
    
    public static void main(String[] args) {
        // Class-based Scheduling Jobs
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createJobConfiguration()).schedule();
        // Type-based Scheduling Jobs
        new ScheduleJobBootstrap(createRegistryCenter(), "MY_TYPE", createJobConfiguration()).schedule();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration("zk_host:2181", "elastic-job-demo"));
        regCenter.init();
        return regCenter;
    }
    
    private static JobConfiguration createJobConfiguration() {
        // Create job configuration
        ...
    }
}
```

### Fixed rate scheduling

Use `fixedRateMillis` instead of `cron` to trigger a job at a fixed rate in milliseconds, for the intervals that a CRON expression cannot express.
The job is triggered at every integer multiple of the fixed rate counted from the epoch, so that all job instances are triggered at the same moments.
`fixedRateMillis` is also an attribute of `@ElasticJobConfiguration`. `ScheduleJobBootstrap` requires either `cron` or `fixedRateMillis`, and `OneOffJobBootstrap` requires neither of them.
Refer to [fixedRateMillis](/en/user-manual/configuration) for the details, such as misfire and the recommendation for short intervals.

```java
public class JobDemo {
    
    public static void main(String[] args) {
        // Trigger the job every 90 seconds
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myJob", 3).fixedRateMillis(90_000L).build();
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), jobConfig).schedule();
        // Trigger the job every 500 milliseconds, with the recommended settings for short intervals
        JobConfiguration shortIntervalJobConfig = JobConfiguration.newBuilder("myShortIntervalJob", 3).fixedRateMillis(500L).monitorExecution(false).misfire(false).build();
        new ScheduleJobBootstrap(createRegistryCenter(), new MyShortIntervalJob(), shortIntervalJobConfig).schedule();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        // create registry center
        ...
    }
}
```

### One-Off scheduling

```java
public class JobDemo {
    
    public static void main(String[] args) {
        OneOffJobBootstrap jobBootstrap = new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createJobConfiguration());
        // One-time scheduling can be called multiple times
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
        // Create job configuration
        ...
    }
}
```

## Job shutdown

Call `shutdown()` of the job bootstrap to stop the job in the current process.
It stops the scheduler, interrupts the executions that are running, and removes the instance of the current process from the registry center, together with the leader node if the instance is the leader.
The job configuration stays in the registry center and the other instances of the job keep running.
Shutting down a job bootstrap that has been shut down has no effect.

Shut down the job bootstraps before closing the registry center, because a job bootstrap uses the registry center while it shuts down.

```java
public class JobDemo {
    
    public static void main(String[] args) {
        CoordinatorRegistryCenter regCenter = createRegistryCenter();
        ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(regCenter, new MyJob(), createJobConfiguration());
        jobBootstrap.schedule();
        // When the application stops, shut down the job first, and then close the registry center
        jobBootstrap.shutdown();
        regCenter.close();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        // create registry center
        ...
    }
    
    private static JobConfiguration createJobConfiguration() {
        // Create job configuration
        ...
    }
}
```

JVM shutdown hooks run concurrently. If the application stops the jobs in its own shutdown hook, shut down the job bootstraps and close the registry center one after the other in that hook.
ElasticJob also registers a JVM shutdown hook for each job, which stops the job when the JVM exits. The hook is removed when the job is shut down.

If the jobs are managed by Spring, the container shuts them down when it is closed, please refer to [Use Spring Namespace](/en/user-manual/usage/job-api/spring-namespace/#job-shutdown).

## Job Dump

Using ElasticJob may meet some distributed problem which is not easy to observe.

Because of developer can not debug in production environment, ElasticJob provide `dump` command to export job runtime information for debugging.

Please refer to [Operation Manual](/en/user-manual/operation/dump) for more details.

Use `SnapshotService` to listen for dump commands on port `9888`. Call `snapshotService.close()` to stop the listener before closing the registry center.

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
        // The threads of SnapshotService are daemon threads, so keep the application running while it listens.
        Thread.currentThread().join();
    }
}
```

## Shutdown and remove a job

A job bootstrap has two methods to stop a job.

- `shutdown()` stops the job in the current process. The configuration of the job in the registry center and the other instances of the job are not affected.
- `remove()` shuts down the job on all its instances, and then removes all the data of the job from the registry center, including its configuration.

```java
public class JobDemo {
    
    public static void main(String[] args) {
        ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createJobConfiguration());
        jobBootstrap.schedule();
        // Stop the job in the current process, and keep the job in the registry center
        jobBootstrap.shutdown();
        // Or stop the job, and remove it from the registry center
        jobBootstrap.remove();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        // create registry center
        ...
    }
    
    private static JobConfiguration createJobConfiguration() {
        // Create job configuration
        ...
    }
}
```

`remove()` does the following.

1. Disables the job on all its servers, so that no instance takes new sharding items of it.
2. Shuts down the job in the current process like `shutdown()`, which interrupts the running sharding items of the process.
3. Waits for the running sharding items to finish, at most `maxWaitMillis` of the job configuration, 60 seconds by default, and then continues anyway.
4. Removes the instances of the job, so that the other instances shut down by themselves. If there are other instances, it waits about 4 seconds for them to do so.
5. Removes all the data of the job.

The sharding items of the other instances are only waited for if `monitorExecution` is `true`, which is the default.
With `monitorExecution` set to `false` the registry center does not know whether they are running, so the other instances may be shut down while their sharding items run.
The sharding items of the current process are always waited for.

A job can call `remove()` itself while it is running, the sharding item which calls it is not waited for.
The registry center has to be open and available. Otherwise `remove()` throws an exception, data of the job may be left, and the job may stay disabled; call the method again once the registry center is available.
Calling `remove()` again after the job is removed does nothing.
Do not remove and set up a job with the same name at the same time. ElasticJob does not support this.

An instance which is slow to shut down may still write data of the job after it has been removed. In rare cases a few nodes of the job are left in the registry center.
Call `removeJobConfiguration` of the [Operation API](/en/user-manual/usage/operation-api/#remove-job-configuration) to clear them.

## Configuration error handler strategy

In the process of using ElasticJob, when the job is abnormal, the following error handling strategies can be used.

| *Error handler strategy name*            | *Description*                                                 |  *Built-in*  | *Default*| *Extra config*   |
| ---------------------------------------- | ------------------------------------------------------------- |  -------     |  --------|  --------------  |
| Log Strategy                             | Log error and do not interrupt job                            |   Yes        |     Yes  |                  |
| Throw Strategy                           | Throw system exception and interrupt job                      |   Yes        |          |                  |
| Ignore Strategy                          | Ignore exception and do not interrupt job                     |   Yes        |          |                  |
| Email Notification Strategy              | Send email message notification and do not interrupt job      |              |          |    Yes           |
| Wechat Enterprise Notification Strategy  | Send wechat message notification and do not interrupt job     |              |          |    Yes           |
| Dingtalk Notification Strategy           | Send dingtalk message notification and do not interrupt job   |              |          |    Yes           |

### Log Strategy
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  Scheduling Jobs
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // One-time Scheduling Jobs
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // Create scheduling job configuration, and the use of log strategy
        return JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("LOG").build();
    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // Create one-time job configuration, and the use of log strategy
        return JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("LOG").build();
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // create registry center
        ...
    }
}
```

### Throw Strategy
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  Scheduling Jobs
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // One-time Scheduling Jobs
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // Create scheduling job configuration, and the use of throw strategy.
        return JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("THROW").build();
    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // Create one-time job configuration, and the use of throw strategy
        return JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("THROW").build();
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // create registry center
        ...
    }
}
```


### Ignore Strategy
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  Scheduling Jobs
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // One-time Scheduling Jobs
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // Create scheduling job configuration, and the use of ignore strategy.
        return JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("IGNORE").build();
    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // Create one-time job configuration, and the use of ignore strategy.
        return JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("IGNORE").build();
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // create registry center.
        ...
    }
}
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
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  Scheduling Jobs
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // One-time Scheduling Jobs
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // Create scheduling job configuration, and the use of email notification strategy.
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("EMAIL").build();
        setEmailProperties(jobConfig);
        return jobConfig;

    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // Create one-time job configuration, and the use of email notification strategy.
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("EMAIL").build();
        setEmailProperties(jobConfig);
        return jobConfig;
    }

    private static void setEmailProperties(final JobConfiguration jobConfig) {
        // Set the mail configuration.
        jobConfig.getProps().setProperty(EmailPropertiesConstants.HOST, "host");
        jobConfig.getProps().setProperty(EmailPropertiesConstants.PORT, "465");
        jobConfig.getProps().setProperty(EmailPropertiesConstants.USERNAME, "username");
        jobConfig.getProps().setProperty(EmailPropertiesConstants.PASSWORD, "password");
        jobConfig.getProps().setProperty(EmailPropertiesConstants.FROM, "from@xxx.xx");
        jobConfig.getProps().setProperty(EmailPropertiesConstants.TO, "to1@xxx.xx,to1@xxx.xx");
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // create registry center.
        ...
    }
}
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
```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  Scheduling Jobs.
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // One-time Scheduling Jobs.
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // Create scheduling job configuration, and the use of wechat enterprise notification strategy.
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("WECHAT").build();
        setWechatProperties(jobConfig);
        return jobConfig;

    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // Create one-time job configuration, and the use of wechat enterprise notification strategy.
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("WECHAT").build();
        setWechatProperties(jobConfig);
        return jobConfig;
    }

    private static void setWechatProperties(final JobConfiguration jobConfig) {
        // Set the configuration for the enterprise wechat.
        jobConfig.getProps().setProperty(WechatPropertiesConstants.WEBHOOK, "you_webhook");
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // create registry center.
        ...
    }
}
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

```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  Scheduling Jobs.
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
        // One-time Scheduling Jobs.
        new OneOffJobBootstrap(createRegistryCenter(), new MyJob(), createOneOffJobConfiguration()).execute();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // Create scheduling job configuration, and the use of dingtalk  notification strategy.
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("DINGTALK").build();
        setDingtalkProperties(jobConfig);
        return jobConfig;

    }

    private static JobConfiguration createOneOffJobConfiguration() {
        // Create one-time job configuration, and the use of dingtalk notification strategy.
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myOneOffJob", 3).jobErrorHandlerType("DINGTALK").build();
        setDingtalkProperties(jobConfig);
        return jobConfig;
    }

    private static void setDingtalkProperties(final JobConfiguration jobConfig) {
        // Set the configuration of the dingtalk.
        jobConfig.getProps().setProperty(DingtalkPropertiesConstants.WEBHOOK, "you_webhook");
        jobConfig.getProps().setProperty(DingtalkPropertiesConstants.KEYWORD, "you_keyword");
        jobConfig.getProps().setProperty(DingtalkPropertiesConstants.SECRET, "you_secret");
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // create registry center.
        ...
    }
}
```

### Multiple Error Handler Strategies

Multiple strategies can be configured for one job by separating the types with commas. They are invoked one by one in the declared order, and a strategy that throws an exception, such as `THROW`, does not prevent the following strategies from being invoked. Please refer to [here](/en/user-manual/configuration/built-in-strategy/error-handler/#multiple-error-handler-strategies) for more details.

```java
public class JobDemo {
    
    public static void main(String[] args) {
        //  Scheduling Jobs
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createScheduleJobConfiguration()).schedule();
    }
    
    private static JobConfiguration createScheduleJobConfiguration() {
        // Create scheduling job configuration, send the email and dingtalk notifications first, and then throw the exception.
        JobConfiguration jobConfig = JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("EMAIL,DINGTALK,THROW").build();
        // The properties of the strategies are configured together, as in the email and dingtalk notification strategies above.
        setEmailProperties(jobConfig);
        setDingtalkProperties(jobConfig);
        return jobConfig;
    }

    private static CoordinatorRegistryCenter createRegistryCenter() {
        // create registry center.
        ...
    }
}
```
