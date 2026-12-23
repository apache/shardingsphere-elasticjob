# [ElasticJob - 分布式作业调度解决方案](http://shardingsphere.apache.org/elasticjob/)

**官方网站: https://shardingsphere.apache.org/elasticjob/**

[![Stargazers over time](https://api.star-history.com/svg?repos=apache/shardingsphere-elasticjob&type=Date)](https://star-history.com/#apache/shardingsphere-elasticjob&Date)

ElasticJob 是面向互联网生态和海量任务的分布式调度解决方案。
它通过弹性调度、资源管控、以及作业治理的功能，打造一个适用于互联网场景的分布式调度解决方案，并通过开放的架构设计，提供多元化的作业生态。
它的各个产品使用统一的作业 API，开发者仅需一次开发，即可随意部署。

ElasticJob 已于 2020 年 5 月 28 日成为 [Apache ShardingSphere](https://shardingsphere.apache.org/) 的子项目。
欢迎通过[邮件列表](mailto:dev@shardingsphere.apache.org)参与讨论。

[![License](https://img.shields.io/badge/license-Apache%202-4EB1BA.svg)](https://www.apache.org/licenses/LICENSE-2.0.html)

[![GitHub release](https://img.shields.io/github/release/apache/shardingsphere-elasticjob.svg)](https://github.com/apache/shardingsphere-elasticjob/releases)

[![Maven Status](https://img.shields.io/maven-central/v/org.apache.shardingsphere.elasticjob/elasticjob)](https://central.sonatype.com/artifact/org.apache.shardingsphere.elasticjob/elasticjob)
[![GitHub Workflow](https://img.shields.io/github/actions/workflow/status/apache/shardingsphere-elasticjob/maven.yml?branch=master)](https://github.com/apache/shardingsphere-elasticjob/actions/workflows/maven.yml?query=branch%3Amaster)

## 简介

使用 ElasticJob 能够让开发工程师不再担心任务的线性吞吐量提升等非功能需求，使他们能够更加专注于面向业务编码设计；
同时，它也能够解放运维工程师，使他们不必再担心任务的可用性和相关管理需求，只通过轻松的增加服务节点即可达到自动化运维的目的。
它定位为轻量级无中心化解决方案，使用 jar 的形式提供分布式任务的协调服务。

![ElasticJob Architecture](https://shardingsphere.apache.org/elasticjob/current/img/architecture/elasticjob_lite.png)

## 功能列表

- 弹性调度
  - 支持任务在分布式场景下的分片和高可用
  - 能够水平扩展任务的吞吐量和执行效率
  - 任务处理能力随资源配备弹性伸缩

- 资源分配
  - 在适合的时间将适合的资源分配给任务并使其生效
  - 相同任务聚合至相同的执行器统一处理
  - 动态调配追加资源至新分配的任务

- 作业治理
  - 失效转移
  - 错过作业重新执行
  - 自诊断修复

- 作业依赖(TODO)
  - 基于有向无环图（DAG）的作业间依赖
  - 基于有向无环图（DAG）的作业分片间依赖

- 作业开放生态
  - 可扩展的作业类型统一接口
  - 丰富的作业类型库，如数据流、脚本、HTTP、文件、大数据等
  - 易于对接业务作业，能够与 Spring 依赖注入无缝整合

- [可视化管控端](https://github.com/apache/shardingsphere-elasticjob-ui)
  - 作业管控端
  - 作业执行历史数据追踪
  - 注册中心管理

## 环境要求

### Java

请使用 Java 8 及其以上版本。
Spring Boot Starter 以 Spring Boot 2.7 编译，支持 Spring Boot 2.7.10 及其以上版本、3.5 和 4.0。Spring Boot 3 和 4 要求 Java 17 及其以上版本。
Spring 命名空间模块以 Spring Framework 5.3 编译，支持 Spring Framework 5.3、6.2 和 7.0。Spring Framework 6 和 7 要求 Java 17 及其以上版本。

### 日志

ElasticJob 通过 SLF4J 2.0 输出日志，因此应用需要使用适配 SLF4J 2 的日志实现，例如 Logback 1.3 及其以上版本。
Spring Boot 2.7 需要 SLF4J 1.7 和 Logback 1.2，处理方法参见 [SLF4J 与 Spring Boot 2](docs/content/user-manual/configuration/spring-boot-starter.cn.md#slf4j-与-spring-boot-2)。

### SnakeYAML

ElasticJob 需要 SnakeYAML 2.0 及其以上版本来读取作业配置。
Spring Boot 2.7 管理的是 SnakeYAML 1.30，处理方法参见 [SnakeYAML 与 Spring Boot 2](docs/content/user-manual/configuration/spring-boot-starter.cn.md#snakeyaml-与-spring-boot-2)。

### Maven

请使用 Maven 3.5.0 及其以上版本。
如需针对 Spring Boot 3.5 或 4.0 构建和测试 Spring Boot Starter，请使用 `spring-boot-3` 或 `spring-boot-4` Maven profile。这两个 profile 要求 Java 17 及其以上版本。
默认构建对应 Spring Boot 2.7 这条线，基于 SLF4J 2 编译，Spring Boot Starter 的测试运行在 SLF4J 1.7 和 Logback 1.2 上。`spring-boot-2` Maven profile 则会让各模块改为基于 SLF4J 1.7 和 Logback 1.2 构建，这样调用只有 SLF4J 2 才有的 API 时无法通过编译。CI 会用这个 profile 运行 Spring 相关的测试。

### ZooKeeper

请使用 ZooKeeper 3.6.0 及其以上版本。[详情参见](https://zookeeper.apache.org/)
