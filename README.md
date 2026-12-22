# [ElasticJob - Distributed scheduled job](http://shardingsphere.apache.org/elasticjob/)

**Official website: https://shardingsphere.apache.org/elasticjob/**

[![Stargazers over time](https://api.star-history.com/svg?repos=apache/shardingsphere-elasticjob&type=Date)](https://star-history.com/#apache/shardingsphere-elasticjob&Date)

Through the functions of flexible scheduling, resource management and job management, 
it creates a distributed scheduling solution suitable for Internet scenarios, 
and provides a diversified job ecosystem through open architecture design.
It uses a unified job API for each project.
Developers only need code one time and can deploy at will.

ElasticJob became an [Apache ShardingSphere](https://shardingsphere.apache.org/) Sub-project on May 28 2020.

You are welcome to communicate with the community via the [mailing list](mailto:dev@shardingsphere.apache.org).

[![License](https://img.shields.io/badge/license-Apache%202-4EB1BA.svg)](https://www.apache.org/licenses/LICENSE-2.0.html)

[![GitHub release](https://img.shields.io/github/release/apache/shardingsphere-elasticjob.svg)](https://github.com/apache/shardingsphere-elasticjob/releases)

[![Maven Status](https://img.shields.io/maven-central/v/org.apache.shardingsphere.elasticjob/elasticjob)](https://central.sonatype.com/artifact/org.apache.shardingsphere.elasticjob/elasticjob)
[![GitHub Workflow](https://img.shields.io/github/actions/workflow/status/apache/shardingsphere-elasticjob/maven.yml?branch=master)](https://github.com/apache/shardingsphere-elasticjob/actions/workflows/maven.yml?query=branch%3Amaster)

## Introduction

Using ElasticJob developers can no longer worry about the non functional requirements such as job scale out, so that they can focus more on business coding.
At the same time, it can release operators too, so that they do not have to worry about high availability and management, and can automatically operate by simply adding servers.

It is a lightweight, decentralized solution that provides distributed task sharding services.

![ElasticJob Architecture](https://shardingsphere.apache.org/elasticjob/current/img/architecture/elasticjob_lite.png)

## Features

- Elastic Schedule
  - Support job sharding and high availability in distributed system
  - Scale out for throughput and efficiency improvement
  - Job processing capacity is flexible and scalable with the allocation of resources

- Resource Assign
  - Execute job on suitable time and assigned resources
  - Aggregation same job to same job executor
  - Append resources to newly assigned jobs dynamically

- Job Governance
  - Failover
  - Misfired
  - Self diagnose and recover when distribute environment unstable

- Job Dependency (TODO)
  - DAG based job dependency
  - DAG based job item dependency

- Job Open Ecosystem
  - Unify job api for extension
  - Support rich job type lib, such as dataflow, script, HTTP, file, big data
  - Focus business SDK, can work with Spring IOC

- [Admin Console](https://github.com/apache/shardingsphere-elasticjob-ui)
  - Job administration
  - Job event trace query
  - Registry center management

## Environment Required

### Java

Java 8 or above required.
The Spring Boot Starter is compiled against Spring Boot 2.7 and supports Spring Boot 2.7.10 or above, 3.5 and 4.0. Spring Boot 3 and 4 require Java 17 or above.
The Spring Namespace module is compiled against Spring Framework 5.3 and supports Spring Framework 5.3, 6.2 and 7.0. Spring Framework 6 and 7 require Java 17 or above.

### Logging

ElasticJob logs through SLF4J 2.0, so the application needs a logging implementation for SLF4J 2, such as Logback 1.3 or above.
Spring Boot 2.7 needs SLF4J 1.7 and Logback 1.2, see [SLF4J and Spring Boot 2](docs/content/user-manual/configuration/spring-boot-starter.en.md#slf4j-and-spring-boot-2) for what to do.

### SnakeYAML

ElasticJob needs SnakeYAML 2.0 or above to read the job configuration.
Spring Boot 2.7 manages SnakeYAML 1.30, see [SnakeYAML and Spring Boot 2](docs/content/user-manual/configuration/spring-boot-starter.en.md#snakeyaml-and-spring-boot-2) for what to do.

### Maven

Maven 3.5.0 or above required.
To build and test the Spring Boot Starter against Spring Boot 3.5 or 4.0, use the `spring-boot-3` or `spring-boot-4` Maven profile. Those profiles require Java 17 or above.
The default build is the Spring Boot 2.7 line. It compiles against SLF4J 2, and the tests of the Spring Boot Starter run on SLF4J 1.7 and Logback 1.2. The `spring-boot-2` Maven profile builds the modules on SLF4J 1.7 and Logback 1.2 instead, so that a call to an API which only SLF4J 2 has does not compile. The CI runs the Spring tests with it.

### ZooKeeper

ZooKeeper 3.6.0 or above required. [See details](https://zookeeper.apache.org/)
