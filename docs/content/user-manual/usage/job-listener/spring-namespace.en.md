+++
title = "Use Spring Namespace"
weight = 3
chapter = true
+++

## Listener configuration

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
    <!-- Configuration job registration center -->
    <elasticjob:zookeeper id="regCenter" server-lists="yourhost:2181" namespace="my-job" base-sleep-time-milliseconds="1000" max-sleep-time-milliseconds="3000" max-retries="3" />
    
    <!-- Configuration Job Bean -->
    <bean id="myJob" class="xxx.MyJob" />
    
    <elasticjob:job id="${myJob.id}" job-ref="myJob" registry-center-ref="regCenter" sharding-total-count="3" cron="0/1 * * * * ?" job-listener-types="simpleJobListener,distributeOnceJobListener">
    </elasticjob:job>
</beans>
```

## Listener beans

A listener can be a bean of the Spring container, so that Spring injects its dependencies and it does not need to be registered by SPI.
Define the bean, and put its type, which is the value returned by `getType()` and not the id of the bean, in `job-listener-types`.
The spaces around the types are ignored.

```xml
<!-- The listener bean, for example a class that implements ElasticJobListener with a constructor that takes the dependency -->
<bean id="myListener" class="xxx.MyJobListener">
    <constructor-arg ref="myService" />
</bean>

<!-- A distributed listener has to be a prototype, so that each job has its own instance -->
<bean id="myDistributeOnceListener" class="xxx.MyDistributeOnceJobListener" scope="prototype" />

<elasticjob:job id="${myJob.id}" job-ref="myJob" registry-center-ref="regCenter" sharding-total-count="3" cron="0/1 * * * * ?" job-listener-types="myJobListener, myDistributeOnceJobListener">
</elasticjob:job>
```

The jobs registered by `<elasticjob:job-scanner />` use the listener beans in the same way, through `jobListenerTypes` of `@ElasticJobConfiguration`.
A listener bean is not attached to a job automatically, only the types of the job are looked up.

Each type is resolved to the listener bean of the container whose `getType()` equals the type ignoring case, or whose `getTypeAliases()` contains the type (the aliases are case-sensitive).
If no bean matches, the listener registered by SPI is used, so the container beans are preferred to SPI.
A job fails to start if no bean or SPI implementation matches one of its types, or if more than one bean matches a type.
As with autowiring, a bean with `autowire-candidate="false"` is not looked up, and a scoped proxy is looked up instead of its target.

The listener beans are looked up only for a job with job listener types, and then all of them are created, including the ones the job does not use.
So a listener which needs the bootstrap of another job, for example to trigger it when the job is done, should not depend on it directly, if that job has job listener types too,
because the application then fails to start with a `BeanCurrentlyInCreationException`. Get it when it is needed instead, for example by `@Autowired` together with `@Lazy`, or an `ObjectProvider`.

- A bean is singleton by default, so the jobs that refer to its type share the instance and it has to be thread-safe.
  A bean of `prototype` scope is a new instance of each job.
- A distributed listener keeps the state of one job, so an instance can only serve one job.
  Set its scope to `prototype`, otherwise the container fails to start if more than one job uses it.
- A listener bean wrapped by a Spring AOP proxy is called through the proxy, so the advices apply to its calls.
  A distributed listener is the exception: the job uses the target of the proxy, because the final methods of the distributed listener use the state of the instance, which a CGLIB proxy does not have,
  and a JDK dynamic proxy is not an instance of its class. So the advices do not apply to its calls.
  If the target cannot be determined, for example for a scoped proxy, the jobs that use the type of the listener fail to start.
- If `overwrite` of the job is `false`, which is the default, and the job configuration already exists in the registry center,
  the job uses the types saved in the registry center instead of `job-listener-types` of the XML. Only the types are saved, listener beans are not.

## Job start

The xml that configures the Spring namespace is started through Spring, and the job will be automatically loaded.

