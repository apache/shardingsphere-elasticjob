+++
title = "监听器开发"
weight = 1
chapter = true
+++

## 常规监听器

若作业处理作业服务器的文件，处理完成后删除文件，可考虑使用每个节点均执行清理任务。
此类型任务实现简单，且无需考虑全局分布式任务是否完成，应尽量使用此类型监听器。

```java

public class MyJobListener implements ElasticJobListener {
    
    @Override
    public void beforeJobExecuted(ShardingContexts shardingContexts) {
        // do something ...
    }
    
    @Override
    public void afterJobExecuted(ShardingContexts shardingContexts) {
        // do something ...
    }
    
    @Override
    public String getType() {
        return "simpleJobListener";
    }
}
```

## 分布式监听器

若作业处理数据库数据，处理完成后只需一个节点完成数据清理任务即可。
此类型任务处理复杂，需同步分布式环境下作业的状态同步，提供了超时设置来避免作业不同步导致的死锁，应谨慎使用。

```java

public class MyDistributeOnceJobListener extends AbstractDistributeOnceElasticJobListener {
    
    private static final long STARTED_TIMEOUT_MILLISECONDS = 3000L;
    
    private static final long COMPLETED_TIMEOUT_MILLISECONDS = 3000L;
    
    public MyDistributeOnceJobListener() {
        super(STARTED_TIMEOUT_MILLISECONDS, COMPLETED_TIMEOUT_MILLISECONDS);
    }
    
    @Override
    public void doBeforeJobExecutedAtLastStarted(ShardingContexts shardingContexts) {
        // do something ...
    }
    
    @Override
    public void doAfterJobExecutedAtLastCompleted(ShardingContexts shardingContexts) {
        // do something ...
    }
    
    @Override
    public String getType() {
        return "distributeOnceJobListener";
    }
}
```

构造参数分别是等待所有分片开始和等待所有分片完成的超时时间（毫秒），必须为正数；如需不限时等待，请使用 `Long.MAX_VALUE`。
详情请参见[分布式监听器配置项](/cn/user-manual/configuration/#分布式监听器配置项)。

## 监听器异常

作业的监听器按 `order()` 的顺序依次调用。
无论在作业执行前还是执行后，某个监听器抛出异常都不会影响其他监听器被调用。
随后第一个异常交给作业错误处理器，之后的异常作为其 suppressed 异常。
如果错误处理器抛出异常（例如 `THROW`），`beforeJobExecuted` 失败时本次执行会终止，作业不会运行。
无论执行因这类处理器还是其他故障而终止，`beforeJobExecuted` 正常返回的监听器仍会收到 `afterJobExecuted`，失败的监听器不会收到。
因此 `afterJobExecuted` 不代表作业已经运行或执行成功：此时分布式监听器会将本实例的分片项登记为已完成，全部分片项登记完成后执行 `doAfterJobExecutedAtLastCompleted`。

## Spring Bean

监听器不一定要通过 SPI 注册。在 Spring 容器中，`ElasticJobListener` 类型的 Bean 会被作业监听器类型中包含该 Bean 类型的作业使用。
Bean 的依赖由 Spring 注入，既不需要无参构造器，也不需要 SPI 文件。
先匹配容器中的 Bean，再匹配通过 SPI 注册的监听器。
分布式监听器保存了一个作业的状态，因此它的 Bean 需要使用 `prototype` 作用域，才能被多个作业使用。
详见 [使用 Spring Boot Starter](/cn/user-manual/usage/job-listener/spring-boot-starter/) 和 [使用 Spring 命名空间](/cn/user-manual/usage/job-listener/spring-namespace/)。

## 添加SPI实现

将监听器实现类的全限定名添加至类路径下的 `META-INF/services/org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener` 文件中，例如项目的 `src/main/resources` 目录下。
`getType()` 的返回值即为 `jobListenerTypes` 中使用的名称。
