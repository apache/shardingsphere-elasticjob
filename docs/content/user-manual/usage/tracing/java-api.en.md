+++
title = "Use Java API"
weight = 1
chapter = true
+++

ElasticJob provides `TracingConfiguration` in the configuration, with relational databases and Micrometer as the two built-in tracing storages. Both can run for the same job at the same time.
Developers can also extend it through SPI.

Add the `elasticjob-tracing-micrometer` dependency:

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-tracing-micrometer</artifactId>
    <version>${elasticjob.latest.version}</version>
</dependency>
```

```java
    // init DataSource
    DataSource dataSource = ...;
    // define tracing configuration based on relation database
    TracingConfiguration tracingConfig = new TracingConfiguration<>("RDB", dataSource);
    // init registry center
    CoordinatorRegistryCenter regCenter = ...;
    // init job
    ElasticJob job = ...;
    // init job configuration
    JobConfiguration jobConfig = ...;
    jobConfig.getExtraConfigurations().add(tracingConfig);

    // Micrometer tracing can run with RDB tracing for the same job.
    MeterRegistry meterRegistry = ...;
    TracingConfiguration<MeterRegistry> micrometerConfig = TracingConfiguration.fromStorageConfiguration(
            "MICROMETER", new MicrometerTracingStorageConfiguration(meterRegistry));
    jobConfig.getExtraConfigurations().add(micrometerConfig);

    new ScheduleJobBootstrap(regCenter, job, jobConfig).schedule();
```

The meters are only written into the supplied `MeterRegistry` and are not sent anywhere by ElasticJob. See [Use Spring Boot Starter](/en/user-manual/usage/tracing/spring-boot-starter/) for how the metrics reach a time-series database through Prometheus.
