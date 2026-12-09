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

## Add SPI implementation

Add the fully qualified class name of the listener implementation to the `META-INF/services/org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener` file on the classpath, for example under `src/main/resources` of your project.
The value returned by `getType()` is the name to use in `jobListenerTypes`.

