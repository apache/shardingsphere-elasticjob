+++
title = "Use Spring Namespace"
weight = 4
chapter = true
+++

ElasticJob provides a custom Spring namespace, which can be used with the Spring.
Through the way of DI (Dependency Injection), developers can easily use data sources and other objects that managed by the Spring container in their jobs, and use placeholders to get values ​​from property files.

## Job Configuration

```xml
<?xml version="1.0" encoding="UTF-8"?>
<beans xmlns="http://www.springframework.org/schema/beans"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    xmlns:elasticjob="http://shardingsphere.apache.org/schema/elasticjob"
    xsi:schemaLocation="http://www.springframework.org/schema/beans 
                        http://www.springframework.org/schema/beans/spring-beans.xsd 
                        http://shardingsphere.apache.org/schema/elasticjob
                        http://shardingsphere.apache.org/schema/elasticjob/elasticjob.xsd
                        ">
    <!-- Configure registry center for job -->
    <elasticjob:zookeeper id="regCenter" server-lists="yourhost:2181" namespace="my-job" base-sleep-time-milliseconds="1000" max-sleep-time-milliseconds="3000" max-retries="3" />
    
    <!-- Configure job java bean -->
    <bean id="myJob" class="xxx.MyJob">
        <property name="fooService" ref="xxx.FooService" />
    </bean>
    
    <!-- Configure job scheduler base on java bean -->   
    <elasticjob:job id="${myJob.id}" job-ref="myJob" registry-center-ref="regCenter" sharding-total-count="${myJob.shardingTotalCount}" cron="${myJob.cron}" />
    
   <!-- Configure job scheduler base on type --> 
    <elasticjob:job id="${myScriptJob.id}" job-type="SCRIPT" registry-center-ref="regCenter" sharding-total-count="${myScriptJob.shardingTotalCount}" cron="${myScriptJob.cron}">
        <props>
            <prop key="script.command.line">${myScriptJob.scriptCommandLine}</prop>
        </props>
    </elasticjob:job>
</beans>
```

A job can also be triggered at a fixed rate in milliseconds. Configure `fixed-rate-millis` instead of `cron`, they are mutually exclusive.
See [fixedRateMillis](/en/user-manual/configuration) for its behavior.

```xml
<elasticjob:job id="${myFixedRateJob.id}" job-ref="myJob" registry-center-ref="regCenter" sharding-total-count="${myFixedRateJob.shardingTotalCount}" fixed-rate-millis="${myFixedRateJob.fixedRateMillis}" />
```

### Configure jobs with annotation scanning

As an alternative, declare job configuration with `@ElasticJobConfiguration` and scan it with `<elasticjob:job-scanner />`.
`base-package` accepts a single package or multiple comma-separated packages. A non-empty `cron` creates a
`ScheduleJobBootstrap` which is scheduled automatically; an empty `cron` creates a `OneOffJobBootstrap` which must be triggered manually.
A non-zero `fixedRateMillis` creates a `ScheduleJobBootstrap` as well.

```java
@ElasticJobConfiguration(
        jobName = "simpleJob",
        cron = "0/5 * * * * ?",
        shardingTotalCount = 3,
        shardingItemParameters = "0=a,1=b,2=c")
public class AnnotationSimpleJob implements SimpleJob {
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        // do something
    }
}
```

```xml
<elasticjob:zookeeper id="regCenter" server-lists="yourhost:2181" namespace="my-job" />
<elasticjob:job-scanner id="jobScanner" base-package="org.example.job" />
```

Notes:

- Put `@ElasticJobConfiguration` on the job class or one of its superclasses. The scanner ignores a class which only has a custom annotation that is itself annotated with `@ElasticJobConfiguration`.
- The bootstrap bean name defaults to the `jobName` in the annotation, which must differ from the scanned job bean name.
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
- `registryCenter` in the annotation optionally specifies the registry center bean name. When empty, the single
  `CoordinatorRegistryCenter` bean is injected by type.
- Job configuration is resolved at runtime from the annotation (with superclass fallback for CGLIB proxies). Only bean references are registered so bean definitions stay Spring AOT friendly, and the annotation types are covered by GraalVM reachability metadata for native images.

`<elasticjob:job-scanner />` has no attribute such as `tracing-ref` of `<elasticjob:job />`. To add extra configurations that need Spring beans to the scanned jobs,
for example the tracing configuration, declare `JobConfigurationCustomizer` beans in the Spring container.
They are applied to every scanned job in the order of `@Order`.

```java
public final class RdbTracingJobConfigurationCustomizer implements JobConfigurationCustomizer {
    
    private final TracingConfiguration<?> tracingConfig;
    
    public RdbTracingJobConfigurationCustomizer(final TracingConfiguration<?> tracingConfig) {
        this.tracingConfig = tracingConfig;
    }
    
    @Override
    public void customize(final JobConfiguration jobConfig) {
        jobConfig.getExtraConfigurations().add(tracingConfig);
    }
}
```

```xml
<elasticjob:rdb-tracing id="elasticJobTrace" data-source-ref="tracingDataSource" />
<bean class="org.example.RdbTracingJobConfigurationCustomizer">
    <constructor-arg ref="elasticJobTrace" />
</bean>
<elasticjob:job-scanner id="jobScanner" base-package="org.example.job" />
```

The extra configurations are saved in the registry center as part of the job configuration.
When `overwrite` of the annotation is `false`, which is the default, and the registry center already has the configuration of the job,
the job keeps using the saved configuration, so a customizer added later has no effect on it until the job is started once with `overwrite = true`.

## Job Start

### Schedule Job

If the Spring container start, the `XML` that configures the Spring namespace will be loaded, and the job will be automatically started.

### One-off Job

When to execute OneOffJob is up to you. 
Developers can inject the `OneOffJobBootstrap` bean into where they plan to invoke.
Trigger the job by invoking `execute()` method manually.

```xml

<bean id="oneOffJob" class="org.apache.shardingsphere.elasticjob.example.job.simple.SpringSimpleJob"/>
<elasticjob:job id="oneOffJobBean" job-ref="oneOffJob" ...  />
```
```java
public final class SpringMain {
    public static void main(final String[] args) {
        ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext("classpath:META-INF/application-context.xml");
        OneOffJobBootstrap oneOffJobBootstrap = context.getBean("oneOffJobBean", OneOffJobBootstrap.class);
        oneOffJobBootstrap.execute();
    }
}
```

## Job Shutdown

When the Spring application context is closed, Spring shuts down the job bootstraps created by `<elasticjob:job />`, `<elasticjob:job-scanner />` and `@ElasticJobScan`, and then closes the registry center.
Both schedule jobs and one-off jobs are shut down.
The job bootstraps depend on the registry center bean, so Spring always destroys them first. No extra code is needed.

```java
public final class SpringMain {
    public static void main(final String[] args) {
        ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext("classpath:META-INF/application-context.xml");
        // Closing the context shuts down the jobs, and then closes the registry center
        context.close();
    }
}
```

An application context is closed by `close()`. To close it when the JVM exits, call `registerShutdownHook()` on it.

A job bootstrap declared by a `@Bean` method is shut down in the same way, because Spring infers `shutdown()` as the destroy method of the bean.
You can also call `shutdown()` of a job bootstrap yourself at any time. It has no effect when the context shuts down the job again.
Please refer to [Use Java API](/en/user-manual/usage/job-api/java-api/#job-shutdown) for what shutting down a job does.

## Job Dump

Using ElasticJob may meet some distributed problem which is not easy to observe.

Because of developer can not debug in production environment, ElasticJob provide `dump` command to export job runtime information for debugging.

Please refer to [Operation Manual](/en/user-manual/operation/dump) for more details.

The example below is how to configure SnapshotService for open listener port to dump.

```xml
<?xml version="1.0" encoding="UTF-8"?>
<beans xmlns="http://www.springframework.org/schema/beans"
       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
       xmlns:elasticjob="http://shardingsphere.apache.org/schema/elasticjob"
       xsi:schemaLocation="http://www.springframework.org/schema/beans
                           http://www.springframework.org/schema/beans/spring-beans.xsd
                           http://shardingsphere.apache.org/schema/elasticjob
                           http://shardingsphere.apache.org/schema/elasticjob/elasticjob.xsd
                         ">
    <!--Create registry center -->
    <elasticjob:zookeeper id="regCenter" server-lists="yourhost:2181" namespace="dd-job" base-sleep-time-milliseconds="1000" max-sleep-time-milliseconds="3000" max-retries="3" />
    
    <!--Configure the task snapshot export service -->
    <elasticjob:snapshot id="jobSnapshot" registry-center-ref="regCenter" dump-port="9999" />    
</beans>
```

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

Multiple strategies can be configured for one job by separating the types with commas, such as `EMAIL,DINGTALK,THROW`. They are invoked one by one in the declared order, and a strategy that throws an exception does not prevent the following strategies from being invoked. Please refer to [here](/en/user-manual/configuration/built-in-strategy/error-handler/#multiple-error-handler-strategies) for more details.

The following example shows how to configure the error-handling policy through the Spring namespace.


```xml
<?xml version="1.0" encoding="UTF-8"?>
<beans xmlns="http://www.springframework.org/schema/beans"
       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
       xmlns:elasticjob="http://shardingsphere.apache.org/schema/elasticjob"
       xsi:schemaLocation="http://www.springframework.org/schema/beans
                           http://www.springframework.org/schema/beans/spring-beans.xsd
                           http://shardingsphere.apache.org/schema/elasticjob
                           http://shardingsphere.apache.org/schema/elasticjob/elasticjob.xsd
                         ">
    <!-- Log Strategy -->
    <elasticjob:job  ... job-error-handler-type="LOG" />
    
    <!-- Throw Strategy -->
    <elasticjob:job  ... job-error-handler-type="THROW" />
    
    <!-- Ignore Strategy -->
    <elasticjob:job  ... job-error-handler-type="IGNORE" />
    
    <!-- Email Notification Strategy  -->
    <elasticjob:job ... job-error-handler-type="EMAIL">
        <props>
            <prop key="email.host">${host}</prop>
            <prop key="email.port">${port}</prop>
            <prop key="email.username">${username}</prop>
            <prop key="email.password">${password}</prop>
            <prop key="email.useSsl">${useSsl}</prop>
            <prop key="email.subject">${subject}</prop>
            <prop key="email.from">${from}</prop>
            <prop key="email.to">${to}</prop>
            <prop key="email.cc">${cc}</prop>
            <prop key="email.bcc">${bcc}</prop>
            <prop key="email.debug">${debug}</prop>
        </props>
    </elasticjob:job>
    
    <!-- Wechat Enterprise Notification Strategy -->
    <elasticjob:job  ... job-error-handler-type="WECHAT">
        <props>
            <prop key="wechat.webhook">${webhook}</prop>
            <prop key="wechat.connectTimeoutMilliseconds">${connectTimeoutMilliseconds}</prop>
            <prop key="wechat.readTimeoutMilliseconds">${readTimeoutMilliseconds}</prop>
        </props>
    </elasticjob:job>
    
    <!-- Dingtalk Notification Strategy  -->
    <elasticjob:job  ... job-error-handler-type="DINGTALK">
        <props>
            <prop key="dingtalk.webhook">${webhook}</prop>
            <prop key="dingtalk.keyword">${keyword}</prop>
            <prop key="dingtalk.secret">${secret}</prop>
            <prop key="dingtalk.connectTimeoutMilliseconds">${connectTimeoutMilliseconds}</prop>
            <prop key="dingtalk.readTimeoutMilliseconds">${readTimeoutMilliseconds}</prop>
        </props>
    </elasticjob:job>
    
    <!-- Multiple Error Handler Strategies, send the email and dingtalk notifications first, and then throw the exception -->
    <elasticjob:job  ... job-error-handler-type="EMAIL,DINGTALK,THROW">
        <props>
            <prop key="email.host">${host}</prop>
            <prop key="email.port">${port}</prop>
            <prop key="email.username">${username}</prop>
            <prop key="email.password">${password}</prop>
            <prop key="email.from">${from}</prop>
            <prop key="email.to">${to}</prop>
            <prop key="dingtalk.webhook">${webhook}</prop>
        </props>
    </elasticjob:job>
</beans>
```
