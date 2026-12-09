+++
title = "Use Spring Boot Starter"
weight = 2
chapter = true
+++

ElasticJob Spring Boot Starter has already integrated TracingConfiguration configuration.
What developers need to do is register a bean of DataSource into the Spring IoC Container and set the type of data source.
Then the Starter will create an instance of TracingConfiguration and register it into the container.

## Import Maven Dependency

Import spring-boot-starter-jdbc for DataSource register or create a bean of DataSource manually.

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-jdbc</artifactId>
    <version>${springboot.version}</version>
</dependency>
```

## Configuration

```yaml
spring:
  datasource:
    url: jdbc:h2:mem:job_event_storage
    driver-class-name: org.h2.Driver
    username: sa
    password:

elasticjob:
  tracing:
    type: RDB
```

## Annotation Jobs

Jobs defined by `@ElasticJobConfiguration` and registered by `@ElasticJobScan` record trace events in the same way as the jobs configured under `elasticjob.jobs`.
`includeJobNames` and `excludeJobNames` match the `jobName` of the annotation.
If the annotation already specifies a tracing configuration by `extraConfigurations`, the Starter keeps it and does not add the `TracingConfiguration` of the container.

The tracing configuration is saved in the registry center as part of the job configuration.
When `overwrite` of the annotation is `false`, which is the default, and the registry center already has the configuration of the job,
the job keeps using the saved configuration. Enabling tracing, or changing `includeJobNames` and `excludeJobNames`, has no effect on it
until the job is started once with `overwrite = true`.

## Job Start

TracingConfiguration will be registered into the IoC container imperceptibly after setting tracing type to RDB.
If elasticjob-spring-boot-starter was imported, developers need to do nothing else. 
The instances of JobBootstrap will use the TracingConfiguration automatically.

## Choose the Jobs to Trace

By default, all jobs configured under `elasticjob.jobs` record trace events.
To trace only some of them, or to keep jobs that run very often out of the tracing tables, set one of the following properties.
Their values are job names, that is, the keys under `elasticjob.jobs`.

- `includeJobNames`: only the listed jobs record trace events.
- `excludeJobNames`: all jobs except the listed ones record trace events.

Set only one of them. If both are set, the Starter throws an exception when it creates the job bootstraps.

**YAML**
```yaml
elasticjob:
  tracing:
    type: RDB
    excludeJobNames: [ frequentJob, anotherFrequentJob ]
```

**Properties**
```
elasticjob.tracing.type=RDB
elasticjob.tracing.excludeJobNames=frequentJob,anotherFrequentJob
```

In a properties file, separate the job names with commas and do not wrap them in brackets.
`elasticjob.tracing.excludeJobNames=[ frequentJob ]` is read as a single job name `[ frequentJob ]`, so no job is excluded.

Whether a job records trace events is saved in the registry center as part of the job configuration.
When `overwrite` is `false`, which is the default, a job that is already in the registry center keeps using the saved configuration,
so changing `includeJobNames` or `excludeJobNames` has no effect on it.
After changing them, start the affected jobs once with `overwrite` set to `true`, for example `elasticjob.jobs.frequentJob.overwrite=true`.
Note that this saves the whole local job configuration to the registry center, not only the tracing part.
See [Spring Boot Starter Configuration](/en/user-manual/configuration/spring-boot-starter) for `overwrite`.
