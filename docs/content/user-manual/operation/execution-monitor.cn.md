+++
title = "作业运行状态监控"
weight = 3
chapter = true
+++

通过监听 ElasticJob 的 ZooKeeper 注册中心的几个关键节点即可完成作业运行状态监控功能。

## 监听作业服务器存活

监听 job_name\instances\job_instance_id 节点是否存在。该节点为临时节点，如果作业服务器下线，该节点将删除。

## 监听分片项运行状态

监听 job_name\sharding\item\running 节点是否存在。该节点在分片项开始执行时创建，在分片项执行完成后删除。

- 注册中心连接重连时，仍在执行的分片项的 running 节点会被保留，仅清理已不在执行的分片项的节点。
- 作业关闭时，仍在执行的分片项的 running 节点会一直保留，待该分片项返回后再删除。
