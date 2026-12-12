+++
title = "使用 Spring 命名空间"
weight = 3
chapter = true
+++

## 监听器配置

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
    <bean id="myJob" class="xxx.MyJob" />
    
    <elasticjob:job id="${myJob.id}" job-ref="myJob" registry-center-ref="regCenter" sharding-total-count="3" cron="0/1 * * * * ?" job-listener-types="simpleJobListener,distributeOnceJobListener">
    </elasticjob:job>
</beans>
```

## 监听器 Bean

监听器可以是 Spring 容器中的 Bean，这样监听器的依赖由 Spring 注入，也无需通过 SPI 注册。
定义 Bean，并将它的类型（即 `getType()` 的返回值，而不是 Bean 的 id）配置到 `job-listener-types`。
类型两侧的空格会被忽略。

```xml
<!-- 监听器 Bean，例如实现 ElasticJobListener 并通过构造器接收依赖的类 -->
<bean id="myListener" class="xxx.MyJobListener">
    <constructor-arg ref="myService" />
</bean>

<!-- 分布式监听器需要是 prototype，使每个作业拥有自己的实例 -->
<bean id="myDistributeOnceListener" class="xxx.MyDistributeOnceJobListener" scope="prototype" />

<elasticjob:job id="${myJob.id}" job-ref="myJob" registry-center-ref="regCenter" sharding-total-count="3" cron="0/1 * * * * ?" job-listener-types="myJobListener, myDistributeOnceJobListener">
</elasticjob:job>
```

通过 `<elasticjob:job-scanner />` 注册的作业，通过 `@ElasticJobConfiguration` 的 `jobListenerTypes` 以相同的方式使用监听器 Bean。
监听器 Bean 不会自动挂到作业上，只会查找作业配置的类型。

每个类型先解析为容器中 `getType()` 与该类型相等（忽略大小写），或 `getTypeAliases()` 包含该类型（别名区分大小写）的监听器 Bean。
没有匹配的 Bean 时，使用通过 SPI 注册的监听器，因此容器中的 Bean 优先于 SPI。
作业的类型既没有匹配的 Bean，也没有匹配的 SPI 实现，或者同一个类型匹配到多个 Bean 时，作业启动失败。
与自动装配一致，`autowire-candidate="false"` 的 Bean 不会被查找；作用域代理查找的是代理本身，而不是它的目标对象。

只有配置了作业监听器类型的作业才会查找监听器 Bean，查找时会创建所有监听器 Bean，包括该作业用不到的。
因此，需要另一个作业的 Bootstrap（例如在作业完成后触发它）的监听器，在那个作业也配置了作业监听器类型时不应直接依赖它，
否则应用会因 `BeanCurrentlyInCreationException` 启动失败。请在用到时再获取，例如 `@Autowired` 搭配 `@Lazy`，或使用 `ObjectProvider`。

- Bean 默认是单例，引用其类型的作业共用同一个实例，因此需要保证线程安全。`prototype` 作用域的 Bean 则每个作业各使用一个新的实例。
- 分布式监听器保存了一个作业的状态，因此一个实例只能服务一个作业。
  请将它的作用域设置为 `prototype`，否则多个作业使用它时，容器启动失败。
- 被 Spring AOP 代理的监听器 Bean 通过代理调用，因此通知会作用于它的调用。
  分布式监听器是例外：作业使用代理的目标对象，因为分布式监听器的 final 方法使用实例的状态，CGLIB 代理对象没有这些状态，
  JDK 动态代理又不是它的类的实例。因此通知不会作用于它的调用。
  无法确定目标对象时（例如作用域代理），使用该监听器类型的作业启动失败。
- 如果作业的 `overwrite` 为 `false`（默认值），且注册中心已存在该作业的配置，
  作业使用注册中心里保存的类型，而不是 XML 中的 `job-listener-types`。只有类型会被保存，监听器 Bean 不会保存。

## 作业启动

将配置 Spring 命名空间的 xml 通过 Spring 启动，作业将自动加载。
