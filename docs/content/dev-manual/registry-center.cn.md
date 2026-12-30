+++
pre = "<b>5.5. </b>"
title = "注册中心"
since = "3.0.6"
weight = 5
+++

注册中心，用于注册和协调作业分布式行为的组件。

| *SPI 名称*                 | *详细说明*                       |
|--------------------------|--------------------------------|
| RegistryCenterCreator    | 注册中心创建器，用于根据连接字符串创建注册中心 |
| IgnoredExceptionProvider | 处理异常时可忽略的注册中心异常          |

| *已知实现类*                                   | *详细说明*                          |
|------------------------------------------|---------------------------------|
| ZookeeperRegistryCenterCreator           | 创建 ZooKeeper 注册中心               |
| EtcdRegistryCenterCreator                | 创建 etcd 注册中心                    |
| NacosRegistryCenterCreator               | 创建 Nacos 注册中心                   |
| MemoryRegistryCenterCreator              | 创建内存注册中心                        |
| ZookeeperCuratorIgnoredExceptionProvider | 忽略 ZooKeeper 的异常，例如 `NoNodeException` |
| EtcdIgnoredExceptionProvider             | 不忽略异常，由 `EtcdRegistryCenter` 自行处理连接失败 |
| NacosIgnoredExceptionProvider            | 忽略 Nacos 的异常                    |

## 自定义注册中心

自定义注册中心需要实现 `elasticjob-registry-center-api` 模块中的 `CoordinatorRegistryCenter` 接口。
注册中心实现只需要依赖这一个 ElasticJob 模块，不需要依赖 ZooKeeper 或 Curator，接口中也不会暴露具体注册中心的客户端或缓存对象。

注册中心实例可以直接传给作业启动器。
如果需要通过连接字符串创建注册中心（例如生命周期 API），请实现 `RegistryCenterCreator`，并在 `META-INF/services/org.apache.shardingsphere.elasticjob.reg.spi.RegistryCenterCreator` 中注册。

`CoordinatorRegistryCenter#get` 可能从 `addCacheData` 添加的缓存中读取值，`CoordinatorRegistryCenter#getDirectly` 则始终直接从注册中心读取值。
[导出作业信息](/cn/user-manual/operation/dump)命令会对比这两个值，用于发现与注册中心不同步的缓存。
