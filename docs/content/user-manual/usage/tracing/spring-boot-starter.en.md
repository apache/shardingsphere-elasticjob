+++
title = "Use Spring Boot Starter"
weight = 2
chapter = true
+++

ElasticJob Spring Boot Starter has already integrated TracingConfiguration configuration.
What developers need to do is set the type of tracing, and either register a bean of DataSource into the Spring IoC Container or set `elasticjob.tracing.data-source.*`.
Then the Starter will create an instance of TracingConfiguration and register it into the container.
Without `elasticjob.tracing.data-source.*`, the Starter uses the `DataSource` bean named `dataSource`.
If there is no bean of that name, it uses the only `DataSource` bean, or the primary one if there are several.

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

If `elasticjob.tracing.data-source.url`, `username` and `password` are set, the trace events are stored through a data source of their own. `elasticjob.tracing.data-source.driver-class-name` is optional; when it is omitted, the driver is inferred from the JDBC URL.
The Starter does not register it as a bean, so the `DataSource` beans of the application and the Spring Boot auto configurations depending on them are not affected.
It is closed together with the application context.
If the application defines a `DataSource` bean named `tracingDataSource` itself, the tracing uses that one instead.

## Micrometer and Prometheus

If an application provides a Micrometer `MeterRegistry` bean, the Starter also adds `TracingConfiguration` of type `MICROMETER` to jobs. A Prometheus registry can be used through Micrometer; no Prometheus endpoint is created by ElasticJob itself.

Configuration example: add `elasticjob-tracing-micrometer` and `micrometer-registry-prometheus`, together with `spring-boot-starter-actuator`:

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-tracing-micrometer</artifactId>
    <version>${elasticjob.latest.version}</version>
</dependency>
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
```

When a `MeterRegistry` bean exists, the Starter adds `TracingConfiguration` of type `MICROMETER` to the jobs automatically, so no type is set in `elasticjob.tracing`; the meters are exposed on the `/actuator/prometheus` endpoint.

The Micrometer listener exports the following meters:

- `elasticjob.job.executions`: Counter, tags `job.name`, `source`, `result`, `sharding.item`.
- `elasticjob.job.execution.duration`: Timer, seconds, tags `job.name`, `source`, `result`, `sharding.item`.
- `elasticjob.job.status`: Counter, tags `job.name`, `state`, `execution.type`.
- `elasticjob.job.trigger.delay`: Timer, seconds, tag `job.name`.
- `elasticjob.job.executor.active`, `elasticjob.job.executor.pool`, `elasticjob.job.executor.queue`: Gauges, tag `job.name`.
- `elasticjob.job.executor.rejected`: Counter, tag `job.name`. Sharding item tasks rejected by the job executor thread pool.
- `elasticjob.job.unexecuted`: Counter, tags `job.name`, `state`, `execution.type`. Incremented in addition to `elasticjob.job.status` when `state` is `TASK_ERROR`, `TASK_DROPPED`, `TASK_FAILED`, `TASK_LOST`, `TASK_KILLED`, `TASK_GONE`, `TASK_GONE_BY_OPERATOR`, `TASK_UNREACHABLE` or `TASK_UNKNOWN`.
- `elasticjob.job.executions.running`: Gauge, tag `job.name`. Sharding item executions which have started and not completed yet.
- `elasticjob.job.last.execution.timestamp`: Gauge, epoch seconds, tags `job.name`, `result` (`success` or `failure`). Completion time of the latest execution.
- `elasticjob.job.execution.failures`: Counter, tags `job.name`, `exception`. The `exception` tag is the simple class name of the failure cause, never its message. At most 20 distinct names are kept per job, others are tagged `other`.
- `elasticjob.job.misfire`: Counter, tag `job.name`. Triggers which found the previous run of their sharding items still running.
- `elasticjob.job.failover`: Counter, tag `job.name`. Sharding items which this instance took over from a failed job instance.
- `elasticjob.job.sharding`: Counter, tag `job.name`. Resharding rounds which this instance took part in.
- `elasticjob.job.sharding.items`: Gauge, tag `job.name`. Sharding items assigned to this instance, updated whenever the sharding contexts of an execution are built.
- `elasticjob.job.instances`: Gauge, tag `job.name`. Online job instances.
- `elasticjob.job.paused`: Gauge, tag `job.name`. 1 if the job server of this instance is disabled, otherwise 0.
- `elasticjob.job.instances` and `elasticjob.job.paused` are read from the registry center after each trigger of the job and stored in the listener, so a scrape never reads the registry center. They are not refreshed while the job does not fire, and a failure of reading them is ignored.
- The gauges of a job are removed once its scheduler is shut down, and a job which is created again with the same name registers them again. The counters and timers stay.

RDB tracing can run together with Micrometer tracing. Add `elasticjob-tracing-micrometer` and a Prometheus registry such as `micrometer-registry-prometheus` to the application if Prometheus output is required.

### How metrics reach a time-series database

`elasticjob-tracing-micrometer` only writes the job meters into the supplied `MeterRegistry`; it does not send metrics anywhere. The rest of the pipeline to a time-series database belongs to the application and the monitoring infrastructure:

1. The application provides a Prometheus `MeterRegistry` (for example `micrometer-registry-prometheus` with `spring-boot-starter-actuator`), so the `elasticjob.job.*` meters are exposed on `/actuator/prometheus`.
2. Prometheus scrapes that endpoint according to its own configuration.
3. To persist the data, enable Prometheus remote write to a time-series database such as VictoriaMetrics, Thanos or Mimir.

Prometheus remote write is a Prometheus configuration concern, not part of ElasticJob. To skip Prometheus, Micrometer also provides push registries (OTLP, InfluxDB, Datadog); swap the `MeterRegistry` implementation in the application and the pipeline stays outside ElasticJob.

## Annotation Jobs

Jobs defined by `@ElasticJobConfiguration` and registered by `@ElasticJobScan` record trace events in the same way as the jobs configured under `elasticjob.jobs`.
`includeJobNames` and `excludeJobNames` match the `jobName` of the annotation.
If the annotation already specifies a tracing configuration with the same type, the Starter keeps it and does not add a duplicate container bean of that type. Tracing configurations of other types, such as Micrometer alongside RDB, are added too.

The RDB tracing configuration is saved in the registry center as part of the job configuration, so for a job which is saved with it,
disabling RDB tracing or excluding the job needs `overwrite = true` of the annotation.
See [Choose the Jobs to Trace](#choose-the-jobs-to-trace) for when a change takes effect.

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

The RDB tracing configuration, including the settings of its data source, is saved in the registry center as part of the job configuration.
When a job starts, a job instance uses the saved tracing configurations, and adds the local ones of a type which is not saved.
With `overwrite` set to `false`, which is the default, this means for a job which is already in the registry center:

- If the job is saved without RDB tracing, enabling it, or no longer excluding the job, takes effect on a job instance at its next start.
  The saved configuration does not change, so each job instance follows its own local configuration.
- If the job is saved with RDB tracing, it keeps being traced with the saved data source settings.
  Disabling RDB tracing, excluding the job or changing the data source settings has no effect on it.
- The Micrometer tracing configuration is not saved, so every change of it takes effect at the next start.

To change the saved configuration, start the job once with `overwrite` set to `true`, for example `elasticjob.jobs.frequentJob.overwrite=true`.
Note that this saves the whole local job configuration to the registry center, not only the tracing part.
See [Spring Boot Starter Configuration](/en/user-manual/configuration/spring-boot-starter) for `overwrite`.
