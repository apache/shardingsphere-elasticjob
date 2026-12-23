+++
title = "使用 Spring Boot Starter"
weight = 3
chapter = true
+++

作业监听器可以是 Spring 容器中的 Bean，这样监听器的依赖由 Spring 注入，也无需通过 SPI 注册。

以下内容以 Spring Boot 3 作为演示，同样适用于 Spring Boot 2.7 和 4.0，
参见 [Spring Boot 兼容性](/cn/user-manual/configuration/spring-boot-starter/)。
Spring Boot 2.7 应用需要使用 SLF4J 1.7 和 SnakeYAML 2，参见 [SLF4J 与 Spring Boot 2](/cn/user-manual/configuration/spring-boot-starter/#slf4j-与-spring-boot-2)
和 [SnakeYAML 与 Spring Boot 2](/cn/user-manual/configuration/spring-boot-starter/#snakeyaml-与-spring-boot-2)。

## 监听器 Bean

实现 `ElasticJobListener` 并将其声明为 Bean。
`getType()` 的返回值就是作业监听器类型，无需与 Bean 的名称一致。

```java
@Component
public class MyJobListener implements ElasticJobListener {
    
    @Autowired
    private MyService myService;
    
    @Override
    public void beforeJobExecuted(final ShardingContexts shardingContexts) {
        myService.prepare(shardingContexts.getJobName());
    }
    
    @Override
    public void afterJobExecuted(final ShardingContexts shardingContexts) {
        myService.clean(shardingContexts.getJobName());
    }
    
    @Override
    public String getType() {
        return "myJobListener";
    }
}
```

监听器 Bean 不会自动挂到作业上，需要在使用它的每个作业的 `jobListenerTypes` 中配置其类型：

```yaml
elasticjob:
  regCenter:
    serverLists: localhost:6181
    namespace: elasticjob-springboot
  jobs:
    simpleJob:
      elasticJobClass: org.example.job.MySimpleJob
      cron: 0/5 * * * * ?
      shardingTotalCount: 3
      jobListenerTypes:
        - myJobListener
```

通过 `@ElasticJobConfiguration` 定义并由 `@ElasticJobScan` 注册的作业，使用监听器 Bean 的方式相同：

```java
@ElasticJobConfiguration(jobName = "annotationJob", cron = "0/5 * * * * ?", shardingTotalCount = 3, jobListenerTypes = "myJobListener")
public class MyAnnotationJob implements SimpleJob {
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        // do something
    }
}
```

## 类型解析

`jobListenerTypes` 中的每个类型按以下顺序解析：

1. 容器中 `getType()` 与该类型相等（忽略大小写），或 `getTypeAliases()` 包含该类型（别名区分大小写）的监听器 Bean。
2. 通过 SPI 注册的监听器，即支持监听器 Bean 之前的方式。

作业的类型既没有匹配的 Bean，也没有匹配的 SPI 实现时，作业启动失败；
同一个类型匹配到多个 Bean 时，该类型有歧义，作业同样启动失败。
与自动装配一致，`autowireCandidate = false` 的 Bean 不会被查找；作用域代理查找的是代理本身，而不是它的目标对象。

只有类型会作为作业配置的一部分保存到注册中心，监听器 Bean 不会保存。
如果注册中心已存在该作业的配置，且作业的 `overwrite` 为 `false`（默认值），
作业使用注册中心里保存的类型，而不是本地配置的 `jobListenerTypes`，并按同样的方式解析。
注册中心里保存的类型，如果应用中既没有对应的 Bean，也没有对应的 SPI 实现，作业将启动失败。

监听器 Bean 按 `getType()` 匹配，不会调用 `TypedSPI` 的 `init` 回调，请使用 Spring 的生命周期回调。

## 触发其他作业的监听器

只有配置了作业监听器类型的作业才会查找监听器 Bean，查找时会创建所有监听器 Bean，包括该作业用不到的。
因此，注入另一个作业的 Bootstrap（例如在作业完成后触发它）的监听器应使用 `@Lazy` 注入：

```java
@Component
public class ChainJobListener implements ElasticJobListener {
    
    @Autowired
    @Lazy
    @Qualifier("downstreamJobBootstrap")
    private OneOffJobBootstrap downstreamJob;
    
    @Override
    public void afterJobExecuted(final ShardingContexts shardingContexts) {
        downstreamJob.execute();
    }
    
    // beforeJobExecuted(...) 与 getType() 省略
}
```

不使用 `@Lazy` 时，如果另一个作业也配置了作业监听器类型，应用可能因 `BeanCurrentlyInCreationException` 启动失败；
如果另一个作业是通过 `elasticjob.jobs` 配置的，则可能因 `NoSuchBeanDefinitionException` 启动失败，因为这类 Bootstrap 在其他 Bean 创建完成后才注册。

## 监听器 Bean 的作用域

Bean 默认是单例，所有引用其类型的作业共用同一个实例，因此需要保证线程安全。
将作用域设置为 `prototype` 则每个作业各使用一个新的实例，Starter 为每个作业分别查找一次 Bean。

## 分布式监听器

分布式监听器继承 `AbstractDistributeOnceElasticJobListener`，实例保存了一个作业的状态，因此一个实例只能服务一个作业。
请将它的 Bean 作用域设置为 `prototype`，使每个作业拥有自己的实例：

```java
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class MyDistributeOnceJobListener extends AbstractDistributeOnceElasticJobListener {
    
    public MyDistributeOnceJobListener() {
        super(3000L, 3000L);
    }
    
    @Override
    public void doBeforeJobExecutedAtLastStarted(final ShardingContexts shardingContexts) {
        // do something ...
    }
    
    @Override
    public void doAfterJobExecutedAtLastCompleted(final ShardingContexts shardingContexts) {
        // do something ...
    }
    
    @Override
    public String getType() {
        return "myDistributeOnceJobListener";
    }
}
```

如果分布式监听器的单例 Bean 被多个作业使用，应用将启动失败，错误信息会提示改用 `prototype` 作用域。

## AOP 代理

如果监听器 Bean 被 Spring AOP 代理（例如被某个切面匹配），作业调用的是代理，因此切面的通知会作用于 `beforeJobExecuted` 和 `afterJobExecuted`。

分布式监听器是例外。`beforeJobExecuted` 和 `afterJobExecuted` 是 final 方法并使用实例的状态，
CGLIB 代理对象没有这些状态，JDK 动态代理又不是 `AbstractDistributeOnceElasticJobListener` 的实例。
因此作业使用代理的目标对象，通知不会作用于它的调用。
无法确定代理的目标对象时（例如作用域代理），使用该监听器类型的作业启动失败。
