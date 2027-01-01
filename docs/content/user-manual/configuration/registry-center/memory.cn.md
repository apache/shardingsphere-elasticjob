+++
title = "Memory 配置"
since = "3.0.6"
weight = 4
+++

Memory 是内置的进程内注册中心实现，所有数据保存在静态 `ConcurrentHashMap` 中，无需任何外部服务。

> 仅适用于单 JVM 下的单元测试与本地开发。
> 数据不持久化、不跨进程共享，选主也只是 JVM 本地锁。

相同 namespace 的实例共享同一份内存数据，不同 namespace 之间相互隔离。
拥有临时节点的实例关闭时，该临时节点会被删除。
临时节点属于最后一次以临时节点方式写入它的实例。
与 etcd（租约会定时过期）不同，创建实例存活期间内存临时节点永不过期。

## Maven 依赖

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-registry-center-memory</artifactId>
    <version>${elasticjob.version}</version>
</dependency>
```

## 配置项

### 可配置属性

| 属性名       | 类型     | 缺省值 | 描述             |
|-----------|:-------|:----|:---------------|
| namespace | String |     | 用于隔离内存数据的命名空间 |

## 注册中心时间

内存注册中心没有服务器，因此注册中心时间即作业服务器的本机时间。
所以使用该注册中心时，作业的 `maxTimeDiffSeconds` 检查总是通过，无法发现错误的时钟。
请通过 NTP 等其他方式同步各作业服务器的时钟。

## 使用示例

### Java API

```java
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

public class MemoryRegistryCenterExample {
    
    public static void main(String[] args) {
        MemoryConfiguration memoryConfig = new MemoryConfiguration("elasticjob");
        
        CoordinatorRegistryCenter registryCenter = new MemoryRegistryCenter(memoryConfig);
        registryCenter.init();
        
        // 使用注册中心...
        
        registryCenter.close();
    }
}
```

### Spring Boot Starter

```yaml
elasticjob:
  reg-center:
    type: memory
    namespace: elasticjob
```

### Spring 命名空间

```xml
<elasticjob:memory id="regCenter" namespace="elasticjob" />
```

### RegistryCenterFactory（SPI）

```java
import org.apache.shardingsphere.elasticjob.lifecycle.internal.reg.RegistryCenterFactory;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

public class MemoryFactoryExample {
    
    public static void main(String[] args) {
        CoordinatorRegistryCenter registryCenter = RegistryCenterFactory.createCoordinatorRegistryCenter("memory://localhost", "elasticjob", null);
        
        // 使用注册中心...
    }
}
```
