+++
title = "使用 Spring 命名空间"
weight = 4
chapter = true
+++

ElasticJob 提供自定义的 Spring 命名空间，可以与 Spring 容器配合使用。
开发者能够便捷的在作业中通过依赖注入使用 Spring 容器管理的数据源等对象，并使用占位符从属性文件中取值。

## 作业配置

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
    <!--配置作业注册中心 -->
    <elasticjob:zookeeper id="regCenter" server-lists="yourhost:2181" namespace="my-job" base-sleep-time-milliseconds="1000" max-sleep-time-milliseconds="3000" max-retries="3" />
    
    <!-- 配置作业 Bean -->
    <bean id="myJob" class="xxx.MyJob">
        <property name="fooService" ref="xxx.FooService" />
    </bean>
    
    <!-- 配置基于 class 的作业调度 -->   
    <elasticjob:job id="${myJob.id}" job-ref="myJob" registry-center-ref="regCenter" sharding-total-count="${myJob.shardingTotalCount}" cron="${myJob.cron}" />
    
    <!-- 配置基于 type 的作业调度 -->   
    <elasticjob:job id="${myScriptJob.id}" job-type="SCRIPT" registry-center-ref="regCenter" sharding-total-count="${myScriptJob.shardingTotalCount}" cron="${myScriptJob.cron}">
        <props>
            <prop key="script.command.line">${myScriptJob.scriptCommandLine}</prop>
        </props>
    </elasticjob:job>
</beans>
```

也可以按固定的毫秒频率触发作业，请配置 `fixed-rate-millis` 代替 `cron`，两者互斥。
其行为详见 [fixedRateMillis](/cn/user-manual/configuration)。

```xml
<elasticjob:job id="${myFixedRateJob.id}" job-ref="myJob" registry-center-ref="regCenter" sharding-total-count="${myFixedRateJob.shardingTotalCount}" fixed-rate-millis="${myFixedRateJob.fixedRateMillis}" />
```

### 使用注解扫描配置作业

也可以用 `@ElasticJobConfiguration` 声明作业配置，再用 `<elasticjob:job-scanner />` 按包扫描。
`base-package` 支持单个包或逗号分隔的多个包。`cron` 非空时创建 `ScheduleJobBootstrap` 并自动调度，
`cron` 为空时创建 `OneOffJobBootstrap` 需要手动触发。
`fixedRateMillis` 非零时同样创建 `ScheduleJobBootstrap`。

```java
@ElasticJobConfiguration(
        jobName = "simpleJob",
        cron = "0/5 * * * * ?",
        shardingTotalCount = 3,
        shardingItemParameters = "0=a,1=b,2=c")
public class AnnotationSimpleJob implements SimpleJob {
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        // 处理作业
    }
}
```

```xml
<elasticjob:zookeeper id="regCenter" server-lists="yourhost:2181" namespace="my-job" />
<elasticjob:job-scanner id="jobScanner" base-package="org.example.job" />
```

说明：

- `@ElasticJobConfiguration` 需要标注在作业类或其父类上。如果类上只有一个自定义注解，而该自定义注解标注了 `@ElasticJobConfiguration`，扫描器会忽略这个类。
- Bootstrap Bean 名称默认为注解中的 `jobName`，且必须与被扫描的作业 Bean 名称不同。
- `@ElasticJobConfiguration` 中除 `jobName` 和 `registryCenter` 以外的 `String` 属性，会像 `@Scheduled` 一样解析 Spring 环境中的 `${...}` 占位符。
  这些属性包括 `cron`、`timeZone`、`shardingItemParameters`、`jobParameter`、`jobShardingStrategyType`、
  `jobExecutorThreadPoolSizeProviderType`、`jobErrorHandlerType`、`jobListenerTypes`、`description`、`label`、`dependsOn`，
  以及每个 `@ElasticJobProp` 的 `value`。
  无法解析的占位符会导致应用启动失败。
  `cron = "${job.cron:}"` 在没有对应属性时会创建 `OneOffJobBootstrap`，与 `cron` 为空时相同。
  扫描器在扫描时通过 `Environment` 决定创建 `ScheduleJobBootstrap` 还是 `OneOffJobBootstrap`，
  此时占位符配置器尚未添加属性。
  这些属性中如果写了字面量 `${...}`，它也会被解析；如果它本意是普通文本，需要转义。
- 注解中的 `registryCenter` 可指定注册中心 Bean 名称，为空时按类型注入唯一的 `CoordinatorRegistryCenter`。
- 作业配置在运行时从注解解析（CGLIB 代理走超类回退）。Bean 定义中仅注册 Bean 引用以保持 Spring AOT 友好，注解类型由 GraalVM 可达性元数据覆盖，原生镜像下仍可工作。

`<elasticjob:job-scanner />` 没有 `<elasticjob:job />` 的 `tracing-ref` 之类的属性。
如果要为被扫描到的作业添加需要 Spring Bean 的额外配置（例如事件追踪配置），可以在 Spring 容器中声明 `JobConfigurationCustomizer` Bean，
它们会按 `@Order` 的顺序作用于每个被扫描到的作业。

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

额外配置会作为作业配置的一部分保存到注册中心。
注解的 `overwrite` 为 `false`（默认值）且注册中心中已有该作业的配置时，作业会继续使用注册中心中保存的配置，
因此后来添加的 Customizer 对它不起作用，需要将 `overwrite` 设为 `true` 并启动一次作业。

## 作业启动

### 定时调度

将配置 Spring 命名空间的 xml 通过 Spring 启动，作业将自动加载。

### 一次性调度

一次性调度的作业的执行权在开发者手中，开发者可以在需要调用作业的位置注入 `OneOffJobBootstrap`，
通过 `execute()` 方法执行作业。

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

## 作业关闭

Spring 应用上下文关闭时，Spring 会先关闭由 `<elasticjob:job />`、`<elasticjob:job-scanner />` 和 `@ElasticJobScan` 创建的作业启动器，再关闭注册中心。
定时作业和一次性作业都会被关闭。
作业启动器依赖注册中心 Bean，因此 Spring 总是先销毁作业启动器。无需编写额外代码。

```java
public final class SpringMain {
    public static void main(final String[] args) {
        ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext("classpath:META-INF/application-context.xml");
        // 关闭上下文时，先关闭作业，再关闭注册中心
        context.close();
    }
}
```

应用上下文通过 `close()` 关闭。如需在 JVM 退出时关闭上下文，请调用上下文的 `registerShutdownHook()`。

通过 `@Bean` 方法声明的作业启动器也会以同样的方式被关闭，因为 Spring 会把 `shutdown()` 推断为该 Bean 的销毁方法。
也可以随时自行调用作业启动器的 `shutdown()`，上下文再次关闭该作业时不会产生任何效果。
关闭作业的具体行为请参见[使用 Java API](/cn/user-manual/usage/job-api/java-api/#作业关闭)。

## 配置作业导出端口

使用 ElasticJob 过程中可能会碰到一些分布式问题，导致作业运行不稳定。

由于无法在生产环境调试，通过 dump 命令可以把作业内部相关信息导出，方便开发者调试分析；

导出命令的使用请参见[运维指南](/cn/user-manual/operation/dump)。

以下示例用于展示如何通过 Spring 命名空间开启用于导出命令的监听端口。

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
    <!--配置作业注册中心 -->
    <elasticjob:zookeeper id="regCenter" server-lists="yourhost:2181" namespace="dd-job" base-sleep-time-milliseconds="1000" max-sleep-time-milliseconds="3000" max-retries="3" />
    
    <!--配置任务快照导出服务 -->
    <elasticjob:snapshot id="jobSnapshot" registry-center-ref="regCenter" dump-port="9999" />    
</beans>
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

可以通过逗号分隔为同一个作业配置多个策略，例如 `EMAIL,DINGTALK,THROW`，它们按配置的顺序依次执行，某个策略抛出异常不会影响后面的策略继续执行。请参考 [这里](/cn/user-manual/configuration/built-in-strategy/error-handler/#多个错误处理策略) 了解更多。

以下示例用于展示如何通过 Spring 命名空间配置错误处理策略。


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
    <!-- 记录日志策略 -->
    <elasticjob:job  ... job-error-handler-type="LOG" />
    
    <!-- 抛出异常策略 -->
    <elasticjob:job  ... job-error-handler-type="THROW" />
    
    <!-- 忽略异常策略 -->
    <elasticjob:job  ... job-error-handler-type="IGNORE" />
    
    <!-- 邮件通知策略 -->    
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
    
    <!-- 企业微信通知策略 -->
    <elasticjob:job  ... job-error-handler-type="WECHAT">
        <props>
            <prop key="wechat.webhook">${webhook}</prop>
            <prop key="wechat.connectTimeoutMilliseconds">${connectTimeoutMilliseconds}</prop>
            <prop key="wechat.readTimeoutMilliseconds">${readTimeoutMilliseconds}</prop>
        </props>
    </elasticjob:job>
    
    <!-- 钉钉通知策略 -->
    <elasticjob:job  ... job-error-handler-type="DINGTALK">
        <props>
            <prop key="dingtalk.webhook">${webhook}</prop>
            <prop key="dingtalk.keyword">${keyword}</prop>
            <prop key="dingtalk.secret">${secret}</prop>
            <prop key="dingtalk.connectTimeoutMilliseconds">${connectTimeoutMilliseconds}</prop>
            <prop key="dingtalk.readTimeoutMilliseconds">${readTimeoutMilliseconds}</prop>
        </props>
    </elasticjob:job>
    
    <!-- 多个错误处理策略，先发送邮件和钉钉通知，最后抛出异常 -->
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
