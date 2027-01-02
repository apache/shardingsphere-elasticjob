+++
title = "Nacos Configuration"
since = "3.0.6"
weight = 3
+++

Nacos is a dynamic service discovery, configuration and service management platform. ElasticJob supports using Nacos 3.x as a registry center.

The nodes of each job are stored together in one Nacos config, whose `dataId` is `elasticjob.job.` followed by the job name in Base64URL, and `elasticjob.jobs` holds the job names. As all nodes of one job live in one Nacos config, its size is bounded by the `maxContent` limit of Nacos.
The ElasticJob namespace is mapped to the Nacos config group.
Every change publishes the whole config with compare-and-set, so several changes of one job are made at once.
As each change writes the config again, the config history of Nacos grows while jobs run, turn off `monitorExecution` for jobs which run at short intervals.

> Requires `com.alibaba.nacos:nacos-client:3.2.4` (pulled in automatically by the artifact below).

## Maven Dependency

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-registry-center-nacos</artifactId>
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

Spring Boot defaults to `zookeeper`. Set `elasticjob.reg-center.type=nacos` explicitly.
The lifecycle API selects the registry center by the prefix of the connect string. Use `http://` or `https://` for etcd, `nacos://` for Nacos and `memory://` for memory.
A bare address selects ZooKeeper and fails with `No registry center creator found for connect string` after the exclusion.

## Configuration

### Configuration Properties

| Name            | Data Type | Default Value  | Description                                              |
|-----------------|:----------|:---------------|:---------------------------------------------------------|
| serverLists     | String    |                | Nacos server address list                                |
| namespace       | String    |                | ElasticJob namespace, mapped to the Nacos config group   |
| tenant          | String    |                | Nacos tenant (namespace id), empty means `public`        |
| username        | String    |                | Authentication username                                  |
| password        | String    |                | Authentication password                                  |
| timeoutMs       | long      | 3000           | Timeout of config operations in milliseconds             |
| sessionTimeoutMilliseconds | long | 30000 | Milliseconds a session may be missing before its ephemeral nodes are removed |

### Core Configuration Description

**serverLists:**

Include IP and port, multiple addresses are separated by commas, such as: `127.0.0.1:8848,127.0.0.2:8848`.
The `nacos://` prefix is optional and will be stripped automatically, so both `nacos://127.0.0.1:8848` and `127.0.0.1:8848` work.
When using `RegistryCenterFactory` (SPI), the `nacos://` prefix is required so the Nacos creator can be selected:
`RegistryCenterFactory.createCoordinatorRegistryCenter("nacos://127.0.0.1:8848", "elasticjob", null)`.

**namespace:**

ElasticJob namespace, mapped to the Nacos config group for isolating different job clusters. It is recommended to use meaningful names, such as: `elasticjob`.
Nacos restricts the characters of a config group: the client accepts letters, digits, `_`, `-`, `.` and `:`,
and the parameter check of the server, which is on by default, accepts the same characters, but only ASCII letters and digits, and at most 128 characters.
`init()` fails at once if Nacos reports an invalid parameter, such as the namespace or the `tenant`, and the message contains the reason given by Nacos.

**tenant:**

The Nacos tenant (namespace id), used to isolate different environments such as development, test and production. Empty means `public`.
Note that this is distinct from the ElasticJob `namespace`, which is mapped to the Nacos config group.

**username and password:**

Nacos authentication information. They can also be passed as the `digest` argument (`username:password`) of `RegistryCenterFactory`, where the user name ends at the first colon. A digest without a password is ignored.
Earlier 3.0.6 snapshots ignored a password containing a colon, except trailing colons, which were silently dropped and are now part of the password.
Remove trailing colons which do not belong to the password, for example `user:pw:` authenticated with `pw` before and sends `pw:` now.

**Notes and limitations:**

- Nacos has no ephemeral configs, so each registry center registers an ephemeral instance of the service `elasticjob-session` as its session.
  An ephemeral node belongs to the session which wrote it, and is removed when the registry center is closed.
  Once a session has been missing for `sessionTimeoutMilliseconds`, the other instances of a job remove its ephemeral nodes, or the next one which starts when none is left.
  An instance whose client has found the server unreachable, or has got no answer to its status query, for three quarters of that time treats its own session as lost. This is before the others remove its ephemeral nodes unless the client finds the server unreachable more than a quarter of that time, less the delay of its own checks, after the server has lost the client. The instance checks once a second and waits up to a second for the status in a check, and a check which is calling the registry center when the connection is lost also waits for that request to time out, so this delay can be several seconds.
  The naming service of Nacos must therefore be enabled, with permission for the account to register instances.
- Leader election is JVM-local. In a multi-node deployment only one thread per JVM is guaranteed to execute the callback.

## Registry Center Time

Nacos has no API which returns its time, so the registry center time is taken from the `Date` header of an HTTP response of the server,
with an accuracy of about one second. The request is only made for a job whose `maxTimeDiffSeconds` check is on, and needs no authentication.
The addresses of `serverLists` are asked in turn, each within `timeoutMs`, and the job fails to start if none of them tells the time.
A proxy in front of Nacos may set the header itself, and then the time of the proxy is compared.
Earlier 3.0.6 snapshots returned the local time of the job server, so that the check always passed.

## Usage Examples

### Java API

```java
import org.apache.shardingsphere.elasticjob.reg.nacos.NacosConfiguration;
import org.apache.shardingsphere.elasticjob.reg.nacos.NacosRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

public class NacosRegistryCenterExample {
    
    public static void main(String[] args) {
        NacosConfiguration nacosConfig = new NacosConfiguration("nacos://127.0.0.1:8848", "elasticjob");
        nacosConfig.setUsername("nacos");
        nacosConfig.setPassword("nacos");
        nacosConfig.setTimeoutMs(3000L);
        nacosConfig.setSessionTimeoutMilliseconds(30000L);
        
        CoordinatorRegistryCenter registryCenter = new NacosRegistryCenter(nacosConfig);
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
    type: nacos
    server-lists: nacos://127.0.0.1:8848,127.0.0.2:8848
    namespace: elasticjob
    tenant: ""
    username: nacos
    password: nacos
    timeout-ms: 3000
    session-timeout-milliseconds: 30000
```

### Spring Namespace

```xml
<elasticjob:nacos id="regCenter" 
    server-lists="nacos://127.0.0.1:8848,127.0.0.2:8848" 
    namespace="elasticjob"
    tenant=""
    username="nacos"
    password="nacos"
    timeout-ms="3000"
    session-timeout-milliseconds="30000" />
```

### RegistryCenterFactory (SPI)

```java
import org.apache.shardingsphere.elasticjob.lifecycle.internal.reg.RegistryCenterFactory;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

public class NacosFactoryExample {
    
    public static void main(String[] args) {
        CoordinatorRegistryCenter registryCenter = RegistryCenterFactory.createCoordinatorRegistryCenter("nacos://127.0.0.1:8848", "elasticjob", null);
        
        // Use registry center...
    }
}
```
