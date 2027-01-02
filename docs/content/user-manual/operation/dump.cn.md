+++
title = "导出作业信息"
weight = 2
chapter = true
+++

使用 ElasticJob 过程中可能会碰到一些分布式问题，导致作业运行不稳定。

由于无法在生产环境调试，通过 dump 命令可以把作业内部相关信息导出，方便开发者调试分析；
另外为了不泄露隐私，已将相关信息中的 IPv4 和 IPv6 地址以 ip1, ip2... 的形式过滤，可以在互联网上公开传输环境信息，便于进一步完善 ElasticJob。

## 开启监听端口

使用 Java API 开启导出端口配置请参见[Java API 作业信息导出配置](/cn/user-manual/usage/job-api/java-api/#配置作业导出端口)。
使用 Spring Boot Starter 开启导出端口配置请参见[Spring Boot Starter 作业信息导出配置](/cn/user-manual/configuration/spring-boot-starter/#作业信息导出配置)。
使用 Spring 命名空间 开启导出端口配置请参见[Spring 命名空间 作业信息导出配置](/cn/user-manual/configuration/spring-namespace)。

## 执行导出命令

导出命令完全参照 ZooKeeper 的四字命令理念。

命令及其输出始终使用 UTF-8 编码。如果作业名称包含非 ASCII 字符，请在 UTF-8 编码的终端中执行命令。

**导出至标准输出**

```bash
echo "dump@jobName" | nc <任意一台作业服务器IP> 9888
```

![导出命令](https://shardingsphere.apache.org/elasticjob/current/img/dump/dump.jpg)

**导出至文件**

```bash
echo "dump@jobName" | nc <任意一台作业服务器IP> 9888 > job_debug.txt
```

## 连接限制

监听端口没有身份认证，请只向可信的主机开放。监听端口对每个连接有如下限制：

* 命令须在 5 秒内发送完整，且不超过 1024 个字符；
* 最多同时处理 16 个连接；
* 响应须在 30 秒内发送完毕，客户端读取过慢时会超出此限制。

超出前两项限制的连接会被直接关闭，不返回任何内容。
响应未能按时发送完毕的连接会被重置，监听端口关闭时正在发送响应的连接也会被重置，此时已收到的内容是不完整的。
运维 API 的 `dump` 方法如果 10 秒内无法建立连接，或 60 秒内没有收到任何数据，或连接在返回完整响应前被关闭或重置，则失败。
监听端口不接受的作业名（如包含 `/` 或 `@`）同样会导致失败。

## 导出内容

导出内容的每一行对应作业在注册中心中的一个节点，格式为 `路径 | 值`，其中值是直接从注册中心读取的。

如果通过注册中心缓存读取的值与直接读取的值不一致，则该行的格式为 `路径 | 值 | 路径 | 缓存值`，这可能表示缓存与注册中心尚未同步。
