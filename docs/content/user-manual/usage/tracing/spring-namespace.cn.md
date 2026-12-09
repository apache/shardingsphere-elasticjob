+++
title = "使用 Spring 命名空间"
weight = 3
chapter = true
+++

## 引入 Maven 依赖

引入 elasticjob-spring

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-spring-namespace</artifactId>
    <version>${elasticjob.latest.version}</version>
</dependency>
```

## 配置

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
    
    <!-- 配置数据源 -->
    <bean id="tracingDataSource" class="com.zaxxer.hikari.HikariDataSource" destroy-method="close">
        <property name="driverClassName" value="${driver.class.name}" />
        <property name="jdbcUrl" value="${url}" />
        <property name="username" value="${username}" />
        <property name="password" value="${password}" />
    </bean>
    <!-- 配置事件追踪 -->
    <elasticjob:rdb-tracing id="elasticJobTrace" data-source-ref="elasticJobTracingDataSource" />
    
    <!-- 配置作业 -->
    <elasticjob:job id="${myJob.id}" job-ref="myJob" registry-center-ref="regCenter" tracing-ref="elasticJobTrace" sharding-total-count="3" cron="0/1 * * * * ?" />
</beans>
```

## 注解作业

`<elasticjob:job-scanner />` 没有 `tracing-ref` 属性。
如果要让使用 `@ElasticJobConfiguration` 声明的作业记录事件追踪，需要声明一个为它们添加事件追踪配置的 `JobConfigurationCustomizer` Bean，
详见[使用 Spring 命名空间](/cn/user-manual/usage/job-api/spring-namespace/#使用注解扫描配置作业)。

## 作业启动

将配置 Spring 命名空间的 xml 通过 Spring 启动，作业将自动加载。
