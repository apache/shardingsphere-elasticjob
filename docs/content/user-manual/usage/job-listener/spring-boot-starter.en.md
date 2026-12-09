+++
title = "Use Spring Boot Starter"
weight = 3
chapter = true
+++

A job listener can be a bean of the Spring container, so that Spring injects its dependencies and it does not need to be registered by SPI.

The following content is demonstrated through Spring Boot 3. The same content applies to Spring Boot 2.7 and 4.0,
see [Spring Boot Compatibility](/en/user-manual/configuration/spring-boot-starter/#spring-boot-compatibility).

## Listener Bean

Implement `ElasticJobListener` and declare it as a bean.
The value returned by `getType()` is the job listener type. It does not have to be the name of the bean.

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

A listener bean is not attached to the jobs automatically. Put its type in `jobListenerTypes` of each job that uses it:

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

The jobs defined by `@ElasticJobConfiguration` and registered by `@ElasticJobScan` use the listener beans in the same way:

```java
@ElasticJobConfiguration(jobName = "annotationJob", cron = "0/5 * * * * ?", shardingTotalCount = 3, jobListenerTypes = "myJobListener")
public class MyAnnotationJob implements SimpleJob {
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        // do something
    }
}
```

## Type Resolution

Each type of `jobListenerTypes` is resolved in the following order:

1. The listener bean whose `getType()` equals the type ignoring case, or whose `getTypeAliases()` contains the type (the aliases are case-sensitive).
2. The listener registered by SPI, which is the way before listener beans were supported.

A job fails to start if no bean or SPI implementation matches one of its types,
or if more than one bean matches a type, because the type is ambiguous.

Only the types are saved in the registry center as a part of the job configuration, listener beans are not.
If the job configuration already exists in the registry center and `overwrite` of the job is `false`, which is the default,
the job uses the types saved in the registry center instead of `jobListenerTypes` of the local configuration, and resolves them in the same way.
A type that is saved in the registry center but has neither a bean nor an SPI implementation in the application makes the job fail to start.

Beans are looked up by `getType()`, so the callback `init` of `TypedSPI` is not called for a bean.
Use the lifecycle callbacks of Spring instead.

## Scope of the Listener Bean

A bean is singleton by default, so all the jobs that refer to its type share the instance and it has to be thread-safe.
Set the scope to `prototype` to create an instance for each job, the Starter looks the beans up once for each job.

## Distributed Listener

A distributed listener extends `AbstractDistributeOnceElasticJobListener`. It keeps the state of one job, so an instance can only serve one job.
Set the scope of its bean to `prototype`, so that each job has its own instance:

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

If a singleton bean of a distributed listener is used by more than one job, the application fails to start with an error that asks for the `prototype` scope.

## AOP Proxy

If a listener bean is wrapped by a Spring AOP proxy, for example by an aspect, the jobs call the proxy, so the advices apply to `beforeJobExecuted` and `afterJobExecuted`.

A distributed listener is different. `beforeJobExecuted` and `afterJobExecuted` are final and use the state of the instance,
which a CGLIB proxy does not have, and a JDK dynamic proxy is not an instance of `AbstractDistributeOnceElasticJobListener`.
So the jobs use the target of the proxy and the advices do not apply to its calls.
The application fails to start if the target of the proxy cannot be determined, for example for a scoped proxy.
