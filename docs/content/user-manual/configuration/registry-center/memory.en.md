+++
title = "Memory Configuration"
since = "3.0.6"
weight = 4
+++

Memory is a built-in in-process registry center implementation. It stores all data in a static `ConcurrentHashMap` and requires no external server.

> Only for unit tests and local development in a single JVM.
> Data is neither persisted nor shared across processes, and leader election is JVM-local.

Instances sharing the same namespace share the same in-memory data; different namespaces are isolated from each other.
Ephemeral nodes are removed when the registry center instance that owns them is closed.
An ephemeral node belongs to the instance which wrote it as an ephemeral node last.
Unlike etcd (whose leases expire on a timer), memory ephemeral nodes never expire while the creating instance is open.

## Maven Dependency

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-registry-center-memory</artifactId>
    <version>${elasticjob.version}</version>
</dependency>
```

## Without ZooKeeper

Keep the registry center dependency above. To omit Curator and ZooKeeper, exclude the default provider on every dependency path to `elasticjob-bootstrap`, including through `elasticjob-lifecycle` if used.
Apply the matching example to each dependency you already use.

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

Spring Boot defaults to `zookeeper`. Set `elasticjob.reg-center.type=memory` explicitly.
The lifecycle API selects the registry center by the prefix of the connect string. Use `http://` or `https://` for etcd, `nacos://` for Nacos and `memory://` for memory.
A bare address selects ZooKeeper and fails with `No registry center creator found for connect string` after the exclusion.

## Configuration

### Configuration Properties

| Name        | Data Type | Default Value | Description                              |
|-------------|:----------|:--------------|:-----------------------------------------|
| namespace   | String    |               | Namespace used to isolate in-memory data |

## Registry Center Time

The memory registry center has no server, so the registry center time is the local time of the job server.
The `maxTimeDiffSeconds` check of a job therefore always passes with this registry center, and does not detect a wrong clock.
Synchronize the clocks of the job servers by other means, such as NTP.

## Usage Examples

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
        
        // Use registry center...
        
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

### Spring Namespace

```xml
<elasticjob:memory id="regCenter" namespace="elasticjob" />
```

### RegistryCenterFactory (SPI)

```java
import org.apache.shardingsphere.elasticjob.lifecycle.internal.reg.RegistryCenterFactory;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

public class MemoryFactoryExample {
    
    public static void main(String[] args) {
        CoordinatorRegistryCenter registryCenter = RegistryCenterFactory.createCoordinatorRegistryCenter("memory://localhost", "elasticjob", null);
        
        // Use registry center...
    }
}
```
