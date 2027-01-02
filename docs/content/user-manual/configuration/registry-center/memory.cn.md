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

## 不使用 ZooKeeper

保留上面的注册中心依赖。若要移除 Curator 和 ZooKeeper，需在每条引入 `elasticjob-bootstrap` 的依赖路径上排除默认实现，包括通过 `elasticjob-lifecycle` 引入的路径。
请按项目已有的依赖选用下面的示例。

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-bootstrap</artifactId>
    <version>${elasticjob.version}</version>
    <exclusions>
        <exclusion>
            <groupId>org.apache.shardingsphere.elasticjob</groupId>
            <artifactId>elasticjob-registry-center-zookeeper-curator</artifactId>
        </exclusion>
    </exclusions>
</dependency>
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-spring-boot-starter</artifactId>
    <version>${elasticjob.version}</version>
    <exclusions>
        <exclusion>
            <groupId>org.apache.shardingsphere.elasticjob</groupId>
            <artifactId>elasticjob-registry-center-zookeeper-curator</artifactId>
        </exclusion>
    </exclusions>
</dependency>
```

Gradle (Groovy)

```groovy
implementation("org.apache.shardingsphere.elasticjob:elasticjob-bootstrap:${elasticjobVersion}") {
    exclude group: 'org.apache.shardingsphere.elasticjob', module: 'elasticjob-registry-center-zookeeper-curator'
}
implementation("org.apache.shardingsphere.elasticjob:elasticjob-spring-boot-starter:${elasticjobVersion}") {
    exclude group: 'org.apache.shardingsphere.elasticjob', module: 'elasticjob-registry-center-zookeeper-curator'
}
```

Spring Boot 默认使用 `zookeeper`，请显式设置 `elasticjob.reg-center.type=memory`。
生命周期 API 根据连接字符串的前缀选择注册中心。etcd 使用 `http://` 或 `https://`，Nacos 使用 `nacos://`，内存注册中心使用 `memory://`。
不带协议前缀的地址会选择 ZooKeeper，排除该依赖后会报错 `No registry center creator found for connect string`。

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
