+++
title = "Listener Development"
weight = 1
chapter = true
+++

## Common Listener

If the job processes the files of the job server and deletes the files after the processing is completed, consider using each node to perform the cleaning task.
This type of task is simple to implement, and there is no need to consider whether the global distributed task is completed. You should try to use this type of listener.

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

## Distributed Listener

If the job processes database data, only one node needs to complete the data cleaning task after the processing is completed.
This type of task is complicated to process and needs to synchronize the status of the job in a distributed environment. Timeout settings are provided to avoid deadlocks caused by job out of sync. It should be used with caution.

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

The constructor arguments are the timeouts in milliseconds for waiting for all sharding items to start and to complete.
They must be positive; use `Long.MAX_VALUE` to wait without a time limit.
For details, see [Distributed Listener Configuration](/en/user-manual/configuration/#distributed-listener-configuration).

## Listener Failures

The listeners of a job are called one by one in the order of `order()`.
A listener which throws an exception does not keep the other listeners from being called, both before and after the job.
The first exception is then passed to the job error handler, with the later ones as its suppressed exceptions.
An error handler which throws, such as `THROW`, stops the execution when `beforeJobExecuted` has failed, so the job does not run.
Whenever an execution is aborted, by such a handler or by any other failure, `afterJobExecuted` is still called on each listener whose `beforeJobExecuted` returned normally, and not on the listener which failed.
So `afterJobExecuted` does not tell that the job has run or succeeded: a distributed listener registers the sharding items of the instance as completed then,
and `doAfterJobExecutedAtLastCompleted` runs once all the sharding items are registered.

## Spring Bean

A listener does not have to be registered by SPI. In a Spring container, a bean of `ElasticJobListener` is used by the jobs whose job listener types contain the type of the bean.
Spring injects the dependencies of the bean, so it needs neither a no-argument constructor nor an SPI file.
The beans of the container are matched first, and then the listeners registered by SPI.
A distributed listener keeps the state of one job, so its bean has to be of `prototype` scope to be used by more than one job.
See [Use Spring Boot Starter](/en/user-manual/usage/job-listener/spring-boot-starter/) and [Use Spring Namespace](/en/user-manual/usage/job-listener/spring-namespace/) for details.

## Add SPI implementation

Add the fully qualified class name of the listener implementation to the `META-INF/services/org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener` file on the classpath, for example under `src/main/resources` of your project.
The value returned by `getType()` is the name to use in `jobListenerTypes`.

