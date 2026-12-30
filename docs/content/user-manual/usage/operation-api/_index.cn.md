+++
title = "操作 API"
weight = 4
chapter = true
+++

ElasticJob 提供了 Java API，可以通过直接对注册中心进行操作的方式控制作业在分布式环境下的生命周期。

该模块目前仍处于孵化状态。可能的依赖配置如下，

```xml
<dependency>
  <groupId>org.apache.shardingsphere.elasticjob</groupId>
  <artifactId>elasticjob-lifecycle</artifactId>
  <version>${elasticjob.version}</version>
</dependency>
```

## 配置类 API

类名称：`org.apache.shardingsphere.elasticjob.lifecycle.api.JobConfigurationAPI`

### 获取作业配置

方法签名：`JobConfigurationPOJO getJobConfiguration(String jobName)`

* **Parameters:** 
  * jobName — 作业名称

* **Returns:** 作业配置对象

### 更新作业配置

方法签名：`void updateJobConfiguration(JobConfigurationPOJO jobConfig)`

* **Parameters:** 
  * jobConfig — 作业配置对象

### 删除作业设置 

方法签名：`void removeJobConfiguration(String jobName)`

* **Parameters:** 
  * jobName — 作业名称

从注册中心删除该作业的全部数据，包括作业配置。作业的所有在线实例都会关闭，因为它们的作业实例被删除了。
作业实例会延迟关闭，因此关闭较慢的实例可能在作业数据被删除后又写入作业数据。此时再次调用该方法即可清理。
删除作业时，不要同时启动同名的作业，ElasticJob 不支持这种操作。
空或空白的作业名称会以 `IllegalArgumentException` 拒绝；包含 `/` 的名称也会被拒绝，除非该名称下存有作业配置。

## 操作类 API

类名称：`org.apache.shardingsphere.elasticjob.lifecycle.api.JobOperateAPI`

`serverIp` 是作业服务器的 IP 地址，即 `servers` 节点的子节点名称。IPv6 地址可以用任意写法，会被转换为规范压缩写法，例如 `2001:db8::1`。

### 触发作业执行

作业在不与当前运行中作业冲突的情况下才会触发执行，并在启动后自动清理此标记。

方法签名：`void trigger(String jobName)`

* **Parameters:**
  * jobName — 作业名称

### 禁用作业

禁用作业将会导致分布式的其他作业触发重新分片。

方法签名：`void disable(String jobName, String serverIp)`

* **Parameters:**
  * jobName — 作业名称
  * serverIp — 作业服务器 IP 地址

如果指定了作业名称而该作业不存在，将抛出 `IllegalArgumentException`，且不会写入任何数据。

### 启用作业

方法签名：`void enable(String jobName, String serverIp)`

* **Parameters:**
  * jobName — 作业名称
  * serverIp — 作业服务器 IP 地址

如果指定了作业名称而该作业不存在，将抛出 `IllegalArgumentException`，且不会写入任何数据。

### 停止调度作业

方法签名：`void shutdown(String jobName, String serverIp)`

* **Parameters:**
  * jobName — 作业名称
  * serverIp — 作业服务器IP地址

作业实例不会立即停止。该 API 会删除注册中心中该作业的运行实例节点，作业实例在约 3 秒后确认删除结果，才会停止调度。
作业实例的会话过期时（例如网络长时间中断），注册中心也会删除运行实例节点，而此时作业实例必须继续运行。
因此，只有在确认时运行实例节点仍然不存在，并且期间与注册中心的连接没有发生中断，作业实例才会停止。
否则作业实例会在连接恢复后重新注册，需要再次执行停止操作。

### 删除作业

方法签名：`void remove(String jobName, String serverIp)`

* **Parameters:**
  * jobName — 作业名称
  * serverIp — 作业服务器IP地址

### Dump 作业

方法签名：`String dump(String jobName, String instanceIp, int dumpPort) throws IOException`

* **Parameters:**
  * jobName — 作业名称
  * serverIp — 作业服务器IP地址
  * dumpPort — Dump port 

## 操作分片的 API

类名称：`org.apache.shardingsphere.elasticjob.lifecycle.api.ShardingOperateAPI`

### 禁用作业分片

方法签名：`void disable(String jobName, String item)`

* **Parameters:**
  * jobName — 作业名称
  * item — 作业分片项

`item` 必须是 `0` 到 `shardingTotalCount - 1` 之间的数字，且作业配置已存在，否则抛出 `IllegalArgumentException`。

### 启用作业分片

方法签名：`void enable(String jobName, String item)`

* **Parameters:**
  * jobName — 作业名称
  * item — 作业分片项

早期版本会接受非数字的 `item`，这会使开启了 `failover` 的作业停止执行。对该 `item` 调用启用方法即可将其删除。

## 作业统计 API

类名称：`org.apache.shardingsphere.elasticjob.lifecycle.api.JobStatisticsAPI`

### 获取作业总数

方法签名：`int getJobsTotalCount()`

* **Returns:** 作业总数

### 获取作业简明信息

方法签名：`JobBriefInfo getJobBriefInfo(String jobName)`

* **Parameters:**
  * jobName — 作业名称
 
* **Returns:** 作业简明信息

### 获取所有作业简明信息

方法签名：`Collection<JobBriefInfo> getAllJobsBriefInfo()`

* **Returns:** 作业简明信息集合

### 获取该 IP 下所有作业简明信息

IPv6 地址可以用任意写法，会被转换为规范压缩写法，例如 `2001:db8::1`。

方法签名：`Collection<JobBriefInfo> getJobsBriefInfo(String ip)`

* **Parameters:**
  * ip — 服务器 IP
 
* **Returns:** 作业简明信息集合

## 作业服务器状态展示 API

类名称：`org.apache.shardingsphere.elasticjob.lifecycle.api.ServerStatisticsAPI`

### 获取作业服务器总数

方法签名：`int getServersTotalCount()`

* **Returns:** 作业服务器总数

### 获取所有作业服务器简明信息

方法签名：`Collection<ServerBriefInfo> getAllServersBriefInfo()`

* **Returns:** 作业服务器简明信息集合

## 作业分片状态展示 API

类名称：`org.apache.shardingsphere.elasticjob.lifecycle.api.ShardingStatisticsAPI`

### 获取作业分片信息集合

方法签名：`Collection<ShardingInfo> getShardingInfo(String jobName)`

* **Parameters:**
  * jobName — 作业名称
 
* **Returns:** 作业分片信息集合
