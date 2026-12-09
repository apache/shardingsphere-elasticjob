+++
title = "使用 Java API"
weight = 2
chapter = true
+++

## 常规监听器

```java
public class JobMain {
    
    public static void main(String[] args) {
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createJobConfiguration()).schedule();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration("zk_host:2181", "elastic-job-demo"));
        regCenter.init();
        return regCenter;
    }
    
    private static JobConfiguration createJobConfiguration() {
        return JobConfiguration.newBuilder("test", 2).cron("0/5 * * * * ?").jobListenerTypes("simpleJobListener").build();
    }
}
```

## 分布式监听器

```java
public class JobMain {
    
    public static void main(String[] args) {
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createJobConfiguration()).schedule();
    }
    
    private static CoordinatorRegistryCenter createRegistryCenter() {
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration("zk_host:2181", "elastic-job-demo"));
        regCenter.init();
        return regCenter;
    }
    
    private static JobConfiguration createJobConfiguration() {
        return JobConfiguration.newBuilder("test", 2).cron("0/5 * * * * ?").jobListenerTypes("distributeOnceJobListener").build();
    }
}
```

## 监听器实例

默认通过 SPI 加载监听器。如果要使用调用方创建的实例，例如通过构造器注入依赖的监听器，
可以将它们传给 `ScheduleJobBootstrap` 或 `OneOffJobBootstrap` 的构造器：

```java
public class JobMain {
    
    public static void main(String[] args) {
        Collection<ElasticJobListener> listeners = Arrays.asList(new MyJobListener(myService), new MyDistributeOnceJobListener());
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createJobConfiguration(), listeners).schedule();
    }
    
    // createRegistryCenter() 和 createJobConfiguration() 与上文相同，配置 jobListenerTypes("myJobListener", "myDistributeOnceJobListener")
}
```

实例不是作业配置的一部分，只有 `jobListenerTypes` 中的类型会保存到注册中心。
每个类型先解析为 `getType()` 与该类型相等（忽略大小写），或 `getTypeAliases()` 包含该类型（别名区分大小写）的实例，没有匹配的实例时，使用通过 SPI 加载的监听器。
同一个类型匹配到多个实例时，作业启动失败。
如果作业的 `overwrite` 为 `false`（默认值），且注册中心已存在该作业的配置，则解析的是注册中心里保存的类型，而不是配置中的类型。

分布式监听器保存了一个作业的状态，因此一个实例只能服务一个作业。
请为每个作业创建一个实例。在第一个作业关闭之前，将实例用于第二个作业会失败。
