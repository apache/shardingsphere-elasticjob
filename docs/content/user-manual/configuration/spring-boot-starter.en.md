+++
title = "Spring Boot Starter"
weight = 2
chapter = true
+++

To use the Spring boot, user need to add the dependency of the `elasticjob-spring-boot-starter` module in the `pom.xml` file.

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-spring-boot-starter</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```

## Spring Boot Compatibility

The starter is compiled against Spring Boot 2.7. The same artifacts are tested on Spring Boot 2.7, 3.5 and 4.0,
so applications on any of these lines use the same dependency.

- Spring Boot 2.7 requires JDK 8 or above. The application has to use SnakeYAML 2, and Spring Boot 2.7.10 or above if it has an `application.yml`, see [SnakeYAML and Spring Boot 2](#snakeyaml-and-spring-boot-2).
- Spring Boot 3.5 and 4.0 require JDK 17 or above, as Spring Boot itself does.

## SLF4J and Spring Boot 2

ElasticJob logs through SLF4J 2.0, and its artifacts declare it as a dependency.
Spring Boot 3.5 and 4.0 use SLF4J 2.0 as well, so applications on these lines need nothing special.

Spring Boot 2.7 needs SLF4J 1.7 together with Logback 1.2. Its `LogbackLoggingSystem` needs the class `org.slf4j.impl.StaticLoggerBinder`, which Logback 1.2 provides and Logback 1.3 and above do not,
and SLF4J 2.0 does not use the binding of Logback 1.2: it finds no provider, so nothing is logged.
ElasticJob only calls logging methods that SLF4J 1.7 has too, so it runs on SLF4J 1.7 without any change.
What a Spring Boot 2.7 application has to do about SLF4J and Logback depends on its build:

- The build uses the Spring Boot BOM, that is `spring-boot-starter-parent` as the parent in Maven, or `spring-boot-dependencies` imported in `dependencyManagement`.
  Nothing needs to be done for SLF4J and Logback. The BOM sets SLF4J 1.7.36 and Logback 1.2 for the whole application, and that wins over the SLF4J 2.0 declared by ElasticJob.
  SnakeYAML is a different matter, see [SnakeYAML and Spring Boot 2](#snakeyaml-and-spring-boot-2).
- The build does not use the Spring Boot BOM. The application then gets the SLF4J 2.0 of ElasticJob together with the Logback 1.2 of Spring Boot, and nothing is logged.
  Set the versions of SLF4J and Logback to the SLF4J 1.7 and Logback 1.2 line that Spring Boot 2.7 needs, as shown below.
  Other build tools can force the same versions.

In Maven, put the versions into the `dependencyManagement` of the application:

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.slf4j</groupId>
            <artifactId>slf4j-api</artifactId>
            <version>1.7.36</version>
        </dependency>
        <dependency>
            <groupId>org.slf4j</groupId>
            <artifactId>jcl-over-slf4j</artifactId>
            <version>1.7.36</version>
        </dependency>
        <dependency>
            <groupId>org.slf4j</groupId>
            <artifactId>jul-to-slf4j</artifactId>
            <version>1.7.36</version>
        </dependency>
        <dependency>
            <groupId>ch.qos.logback</groupId>
            <artifactId>logback-classic</artifactId>
            <version>1.2.13</version>
        </dependency>
        <dependency>
            <groupId>ch.qos.logback</groupId>
            <artifactId>logback-core</artifactId>
            <version>1.2.13</version>
        </dependency>
    </dependencies>
</dependencyManagement>
```

If SLF4J and Logback do not fit together, the application does not log, or it does not start:

- SLF4J 2.0 with Logback 1.2, which is what an application on Spring Boot 2.7 gets without the BOM: Spring Boot starts, nothing is logged and no error is reported.
  SLF4J only prints warnings to the console, among them `SLF4J(W): No SLF4J providers were found.`, `SLF4J(W): Defaulting to no-operation (NOP) logger implementation`,
  `SLF4J(W): Class path contains SLF4J bindings targeting slf4j-api versions 1.7.x or earlier.` and `SLF4J(W): Ignoring binding found at [jar:file:/.../logback-classic-1.2.12.jar!/org/slf4j/impl/StaticLoggerBinder.class]`.
- Spring Boot 2.7 with Logback 1.3 or above, whether SLF4J is 1.7 or 2.0: the application fails to start with `java.lang.NoClassDefFoundError: org/slf4j/impl/StaticLoggerBinder`,
  thrown in `org.springframework.boot.logging.logback.LogbackLoggingSystem`.

The tests of the starter run on Spring Boot 2.7 with SLF4J 1.7 and Logback 1.2, on Spring Boot 3.5 with SLF4J 2.0 and Logback 1.5, and on Spring Boot 4.0 with SLF4J 2.0 and Logback 1.5.

## SnakeYAML and Spring Boot 2

ElasticJob needs SnakeYAML 2.0 or above to read the job configuration: it calls `LoaderOptions#setTagInspector`, which SnakeYAML 2.0 added.
Spring Boot 3.5 and 4.0 manage SnakeYAML 2, so applications on these lines need nothing special.

Spring Boot 2.7 manages SnakeYAML 1.30, so a Spring Boot 2.7 application has to raise it, with or without the Spring Boot BOM.
Otherwise the application does not start. Spring Boot logs `Application run failed` with `java.lang.NoClassDefFoundError: org/yaml/snakeyaml/inspector/TagInspector`,
thrown in `org.apache.shardingsphere.elasticjob.kernel.infra.yaml.YamlEngine` when ElasticJob creates the first job and reads its configuration.
On JDK 8 the error is wrapped in a `java.lang.BootstrapMethodError`.

Spring Boot 2.7.10 is the first release which reads an `application.yml` with SnakeYAML 2.
With Spring Boot 2.7.9 or older, an application which has an `application.yml` does not start either: Spring Boot logs `Application run failed` with a `java.lang.NoSuchMethodError`
for the constructor `org.yaml.snakeyaml.representer.Representer.<init>()`, thrown in `org.springframework.boot.env.OriginTrackedYamlLoader`.
So such an application has to use Spring Boot 2.7.10 or above.

In Maven, what to do depends on the build. The examples use SnakeYAML 2.2, the version ElasticJob is built and tested with:

- The build uses `spring-boot-starter-parent` as the parent. Set the property `snakeyaml.version`:

  ```xml
  <properties>
      <snakeyaml.version>2.2</snakeyaml.version>
  </properties>
  ```

- The build imports `spring-boot-dependencies` in `dependencyManagement`. Add SnakeYAML to the same `dependencyManagement`. An entry of the application wins over the imported BOM:

  ```xml
  <dependencyManagement>
      <dependencies>
          <dependency>
              <groupId>org.yaml</groupId>
              <artifactId>snakeyaml</artifactId>
              <version>2.2</version>
          </dependency>
          <dependency>
              <groupId>org.springframework.boot</groupId>
              <artifactId>spring-boot-dependencies</artifactId>
              <version>2.7.18</version>
              <type>pom</type>
              <scope>import</scope>
          </dependency>
      </dependencies>
  </dependencyManagement>
  ```

- The build does not use the Spring Boot BOM. Maven then resolves the SnakeYAML 1.30 of `spring-boot-starter`, because it prefers the declaration closest to the application over the one of ElasticJob.
  Add this entry to the `dependencyManagement` of the application, together with the SLF4J and Logback versions above:

  ```xml
  <dependency>
      <groupId>org.yaml</groupId>
      <artifactId>snakeyaml</artifactId>
      <version>2.2</version>
  </dependency>
  ```

Other build tools can force the same version.

## Enable or Disable the Starter

| Property name      | Default value | Required |
|--------------------|:--------------|:---------|
| elasticjob.enabled | true          | No       |

Set it to `false` to switch off the auto configuration of the Starter: it creates no registry center, no job of `elasticjob.jobs`, no tracing configuration and no dump service.
It does not switch off `@ElasticJobScan`. The jobs found by the scan are still registered and need a `CoordinatorRegistryCenter` bean, which the application then has to define itself.

## Registry Center Configuration

Prefix: `elasticjob.reg-center`

`type` selects the registry center: `zookeeper` (default), `etcd`, `nacos` or `memory`.
The remaining properties depend on the type, see [Registry Center Configuration](/en/user-manual/configuration/registry-center)
for the properties and the Spring Boot example of each type.

Configuration:

| Property name | Required                        |
|---------------|:--------------------------------|
| type          | No                              |
| server-lists  | Yes (for zookeeper, etcd, nacos)|
| namespace     | Yes                             |

Reference:

**YAML**
```yaml
elasticjob:
  reg-center:
    type: zookeeper
    server-lists: localhost:6181
    namespace: elasticjob-springboot
```

**Properties**
```
elasticjob.reg-center.type=zookeeper
elasticjob.reg-center.server-lists=localhost:6181
elasticjob.reg-center.namespace=elasticjob-springboot
```

## Job Configuration

Prefix: `elasticjob.jobs`

Configuration:

| Property name                     | Required |
|-----------------------------------|:---------|
| elasticJobClass / elasticJobType  | Yes      |
| cron                              | No       |
| timeZone                          | No       |
| fixed-rate-millis                 | No       |
| jobBootstrapBeanName              | No       |
| sharding-total-count              | Yes      |
| sharding-item-parameters          | No       |
| job-parameter                     | No       |
| monitor-execution                 | No       |
| failover                          | No       |
| misfire                           | No       |
| max-time-diff-seconds             | No       |
| reconcile-interval-minutes        | No       |
| job-sharding-strategy-type        | No       |
| job-executor-thread-pool-size-provider-type | No |
| job-error-handler-type            | No       |
| job-listener-types                | No       |
| description                       | No       |
| props                             | No       |
| disabled                          | No       |
| overwrite                         | No       |
| label                             | No       |
| static-sharding                   | No       |
| max-wait-millis                   | No       |
| shutdown-after-last-fire          | No       |
| execution-timeout-millis          | No       |
| depends-on                        | No       |
| dependency-mode                   | No       |

**"elasticJobClass" and "elasticJobType" are mutually exclusive.**

If cron was configured, the job will be created as a ScheduleJobBootstrap.
The Starter will start scheduling when application is ready.
Otherwise, the job will be created as a OneOffJobBootstrap with a name specified by "jobBootstrapBeanName".
It requires manual injection and execution.

A job configured with `fixed-rate-millis` instead of `cron` is also created as a ScheduleJobBootstrap, it is not a one-off job.
`fixed-rate-millis` and `cron` are mutually exclusive, see [fixedRateMillis](/en/user-manual/configuration) for its behavior.

```yaml
elasticjob:
  jobs:
    fixedRateJob:
      elasticJobClass: org.apache.shardingsphere.elasticjob.example.job.SpringBootSimpleJob
      fixedRateMillis: 90000
      shardingTotalCount: 3
```

**props:**

Extra properties of the job, such as `streaming.process` for dataflow jobs and `script.command.line` for script jobs.
See [Job Properties](/en/user-manual/configuration/props) for the properties of each job type.
These keys must be set under `props`, for example `elasticjob.jobs.dataflowJob.props.streaming.process=true`.
A key such as `elasticjob.jobs.dataflowJob.streaming-process` is not a Starter property and is ignored without any error.

**overwrite:**

Defaults to `false`.
When a job starts and the registry center has no configuration for it, the local configuration is saved to the registry center.
After that, as long as `overwrite` is `false`, the job uses the configuration in the registry center and ignores the local one,
so changing properties such as `sharding-total-count`, `sharding-item-parameters` or `cron` has no effect.
Set `overwrite` to `true` to save the local configuration to the registry center every time the job starts.
Changes made directly in the registry center, for example from the web console, are then replaced at the next start.

Reference: 

**YAML**
```yaml
elasticjob:
  jobs:
    simpleJob:
      elasticJobClass: org.apache.shardingsphere.elasticjob.example.job.SpringBootSimpleJob
      cron: 0/5 * * * * ?
      timeZone: GMT+08:00
      shardingTotalCount: 3
      shardingItemParameters: 0=Beijing,1=Shanghai,2=Guangzhou
    scriptJob:
      elasticJobType: SCRIPT
      cron: 0/10 * * * * ?
      shardingTotalCount: 3
      props:
        script.command.line: "echo SCRIPT Job: "
    manualScriptJob:
      elasticJobType: SCRIPT
      jobBootstrapBeanName: manualScriptJobBean
      shardingTotalCount: 9
      props:
        script.command.line: "echo Manual SCRIPT Job: "
```

**Properties**
```
elasticjob.jobs.simpleJob.elastic-job-class=org.apache.shardingsphere.elasticjob.example.job.SpringBootSimpleJob
elasticjob.jobs.simpleJob.cron=0/5 * * * * ?
elasticjob.jobs.simpleJob.timeZone=GMT+08:00
elasticjob.jobs.simpleJob.sharding-total-count=3
elasticjob.jobs.simpleJob.sharding-item-parameters=0=Beijing,1=Shanghai,2=Guangzhou
elasticjob.jobs.scriptJob.elastic-job-type=SCRIPT
elasticjob.jobs.scriptJob.cron=0/5 * * * * ?
elasticjob.jobs.scriptJob.sharding-total-count=3
elasticjob.jobs.scriptJob.props.script.command.line=echo SCRIPT Job:
elasticjob.jobs.manualScriptJob.elastic-job-type=SCRIPT
elasticjob.jobs.manualScriptJob.job-bootstrap-bean-name=manualScriptJobBean
elasticjob.jobs.manualScriptJob.sharding-total-count=3
elasticjob.jobs.manualScriptJob.props.script.command.line=echo Manual SCRIPT Job:
```

## Event Trace Configuration

Prefix: `elasticjob.tracing`

| Property name   | Options | Required | Description                                          |
|-----------------|:--------|:---------|:-----------------------------------------------------|
| type            | RDB     | No       |                                                      |
| data-source.url |         | No       | JDBC URL of a data source used by RDB tracing only   |
| data-source.username |    | No       | Username of that data source                         |
| data-source.password |    | No       | Password of that data source                         |
| data-source.driver-class-name | | No | Driver class, inferred from the URL if not set      |
| includeJobNames |         | No       | Only the listed jobs record trace events             |
| excludeJobNames |         | No       | All jobs except the listed ones record trace events  |

**"includeJobNames" and "excludeJobNames" are mutually exclusive.**

**When neither "includeJobNames" nor "excludeJobNames" is set, all jobs record trace events.**

The job names are the keys under `elasticjob.jobs`.

RDB is the only supported type at present.
If `type` is `RDB`, an instance of TracingConfiguration is created automatically, with the first of these data sources:

1. The `DataSource` bean named `tracingDataSource`, if the application defines one.
2. A data source built from `data-source.*`. The Starter does not register it as a bean.
3. The `DataSource` bean named `dataSource`.
4. The only `DataSource` bean, or the primary one if there are several.

If there is none of them, the application fails to start.

Reference: 

**YAML**
```yaml
elasticjob:
  tracing:
    type: RDB
    excludeJobNames: [ job-name-1, job-name-2 ]
```

**Properties**
```
elasticjob.tracing.type=RDB
elasticjob.tracing.excludeJobNames=job-name-1,job-name-2
```

In a properties file, separate the job names with commas and do not wrap them in brackets.
`elasticjob.tracing.excludeJobNames=[ job-name ]` is read as a single job name `[ job-name ]`, so no job is excluded.

The RDB tracing configuration is saved with the job configuration in the registry center.
For a job which is saved with it, excluding the job only takes effect after the job starts with `overwrite` set to `true`,
while enabling tracing for a job which is saved without it takes effect at the next start,
see [Choose the Jobs to Trace](/en/user-manual/usage/tracing/spring-boot-starter/#choose-the-jobs-to-trace).

### Dump Job Info Configuration

Prefix: `elasticjob.dump`

| Property name | Default value | Required |
|---------------|:--------------|:---------|
| enabled       | true          | No       |
| port          |               | Yes      |

Designate a port as dump port in configurations. The Spring Boot Starter will enable dumping automatically.
If the port for job dump was missing, dump won't be enabled.

Reference: 

**YAML**
```yaml
elasticjob:
  dump:
    port: 9888
```

**Properties**
```
elasticjob.dump.port=9888
```
