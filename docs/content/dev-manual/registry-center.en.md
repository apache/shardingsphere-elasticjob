+++
pre = "<b>5.5. </b>"
title = "Registry Center"
since = "3.0.6"
weight = 5
+++

Registry center, used to register and coordinate the distributed behavior of jobs.

| *SPI Name*               | *Description*                                                                   |
|--------------------------|---------------------------------------------------------------------------------|
| RegistryCenterCreator    | Registry center creator, used to create a registry center by connection string  |
| IgnoredExceptionProvider | Exceptions of the registry center which are ignored while handling exceptions   |

| *Implementation Class*                   | *Description*                                                      |
|------------------------------------------|--------------------------------------------------------------------|
| ZookeeperRegistryCenterCreator           | Create ZooKeeper registry center                                   |
| EtcdRegistryCenterCreator                | Create etcd registry center                                        |
| NacosRegistryCenterCreator               | Create Nacos registry center                                       |
| MemoryRegistryCenterCreator              | Create in-memory registry center                                   |
| ZookeeperCuratorIgnoredExceptionProvider | Ignore the exceptions of ZooKeeper, such as `NoNodeException`      |
| EtcdIgnoredExceptionProvider             | Ignore none, `EtcdRegistryCenter` handles connection failures itself |
| NacosIgnoredExceptionProvider            | Ignore the exceptions of Nacos                                     |

## Custom Registry Center

A custom registry center implements `CoordinatorRegistryCenter` of the `elasticjob-registry-center-api` module.
It is the only ElasticJob module that a registry center implementation depends on.
It does not depend on ZooKeeper or Curator, and its interfaces do not expose the client or the cache object of a specific registry center.

The registry center instance can be passed to the job bootstrap directly.
To create it from a connection string, for example by the lifecycle API, implement `RegistryCenterCreator` and register it in `META-INF/services/org.apache.shardingsphere.elasticjob.reg.spi.RegistryCenterCreator`.

`CoordinatorRegistryCenter#get` may read the value from the cache added by `addCacheData`, while `CoordinatorRegistryCenter#getDirectly` always reads the value from the registry center directly.
The [dump](/en/user-manual/operation/dump) command compares the two values to find out the cache which is out of sync with the registry center.
