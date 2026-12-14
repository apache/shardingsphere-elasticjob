+++
title = "Use Java API"
weight = 2
chapter = true
+++

## Common Listener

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

## Distributed Listener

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

## Listener instances

The listeners are loaded by SPI by default. To use instances that are created by the caller, for example listeners that have dependencies injected through their constructors,
pass them to the constructor of `ScheduleJobBootstrap` or `OneOffJobBootstrap`:

```java
public class JobMain {
    
    public static void main(String[] args) {
        Collection<ElasticJobListener> listeners = Arrays.asList(new MyJobListener(myService), new MyDistributeOnceJobListener());
        new ScheduleJobBootstrap(createRegistryCenter(), new MyJob(), createJobConfiguration(), listeners).schedule();
    }
    
    // createRegistryCenter() and createJobConfiguration() are the same as above, with jobListenerTypes("myJobListener", "myDistributeOnceJobListener")
}
```

The instances are not a part of the job configuration, only the types in `jobListenerTypes` are saved in the registry center.
Each type is resolved to the instance whose `getType()` equals the type ignoring case, or whose `getTypeAliases()` contains the type (the aliases are case-sensitive), and then to the listener loaded by SPI if no instance matches.
A job fails to start if more than one instance matches a type.
If `overwrite` of the job is `false`, which is the default, and the job configuration already exists in the registry center, the types saved in the registry center are resolved instead of the ones of the configuration.

A distributed listener keeps the state of one job, so an instance can only serve one job.
Create an instance for each job. Using an instance in the second job fails, until the first job is shut down.
